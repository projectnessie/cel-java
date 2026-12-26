/*
 * Copyright (C) 2021 The Authors of CEL-Java
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.projectnessie.cel.internal;

import java.util.Objects;
import java.util.function.BiFunction;
import org.projectnessie.cel.OperationAbortedException;
import org.projectnessie.cel.OperationAbortedException.Phase;
import org.projectnessie.cel.OperationAbortedException.Reason;
import org.projectnessie.cel.OperationAbortedException.Resource;
import org.projectnessie.cel.ResourceLimits;

/**
 * Internal state for one controlled operation.
 *
 * <p>This type is public only for communication between CEL-Java packages. It is not a supported
 * application API.
 */
public final class OperationController {
  private static final int POLL_INTERVAL = 64;
  // The thread CPU counter costs far more than the clock and the allocation counter, so it is read
  // at most this often.
  private static final long CPU_INTERVAL_NANOS = 1_000_000L;
  private static final OperationController NONE = new OperationController();

  private final ResourceLimits limits;
  private final long elapsedTimeLimit;
  private final long cpuTimeLimit;
  private final long allocatedBytesLimit;
  private final MonotonicClock clock;
  private final BiFunction<ResourceLimits, Phase, ThreadResourceMeter> meterFactory;
  private final boolean controlled;
  private final OperationController parent;
  // The earliest deadline of all enclosing operations
  private final MonotonicClock enclosingClock;
  private final long enclosingElapsedStart;
  private final long enclosingElapsedTimeLimit;

  private volatile boolean cancelled;
  private long threadId = -1;
  private long elapsedStart;
  private long cpuStart;
  private long allocatedStart;
  private long lastCpuRead;
  private long lastCpuUsage;
  private ThreadResourceMeter meter;
  private int countdown = POLL_INTERVAL;
  private Phase phase;
  private Phase phaseOverride;

  private OperationController() {
    limits = ResourceLimits.unlimited();
    elapsedTimeLimit = -1;
    cpuTimeLimit = -1;
    allocatedBytesLimit = -1;
    clock = System::nanoTime;
    meterFactory = ManagementThreadResourceMeter::create;
    controlled = false;
    parent = null;
    enclosingClock = null;
    enclosingElapsedStart = 0L;
    enclosingElapsedTimeLimit = -1L;
  }

  /** Creates an operation controller using production measurement sources. */
  public OperationController(ResourceLimits limits) {
    this(limits, System::nanoTime, ManagementThreadResourceMeter::create, null);
  }

  /** Creates an operation controller with injectable sources for repository tests. */
  public OperationController(
      ResourceLimits limits,
      MonotonicClock clock,
      BiFunction<ResourceLimits, Phase, ThreadResourceMeter> meterFactory) {
    this(limits, clock, meterFactory, null);
  }

  /**
   * Creates a child of a running operation, using production measurement sources.
   *
   * <p>The child has its own limits, measurement, and thread. It also aborts when {@code parent},
   * or an operation that encloses it, is cancelled or exceeds its elapsed-time limit, but
   * cancelling the child does not affect the parent. Must be called on the parent's thread while
   * the parent is running.
   */
  public static OperationController childOf(OperationController parent, ResourceLimits limits) {
    return new OperationController(
        limits, System::nanoTime, ManagementThreadResourceMeter::create, parent);
  }

  /** Creates a child operation controller with injectable sources for repository tests. */
  public OperationController(
      ResourceLimits limits,
      MonotonicClock clock,
      BiFunction<ResourceLimits, Phase, ThreadResourceMeter> meterFactory,
      OperationController parent) {
    this.limits = Objects.requireNonNull(limits, "limits");
    elapsedTimeLimit = limits.getElapsedTimeLimit().map(java.time.Duration::toNanos).orElse(-1L);
    cpuTimeLimit = limits.getCpuTimeLimit().map(java.time.Duration::toNanos).orElse(-1L);
    allocatedBytesLimit = limits.getAllocatedBytesLimit().orElse(-1);
    this.clock = Objects.requireNonNull(clock, "clock");
    this.meterFactory = Objects.requireNonNull(meterFactory, "meterFactory");
    controlled = true;
    if (parent != null && parent.controlled) {
      // Captured on the parent's thread, so the child can check the deadline from any thread.
      this.parent = parent;
      if (parent.ownDeadlineIsFirst()) {
        enclosingClock = parent.clock;
        enclosingElapsedStart = parent.elapsedStart;
        enclosingElapsedTimeLimit = parent.elapsedTimeLimit;
      } else {
        enclosingClock = parent.enclosingClock;
        enclosingElapsedStart = parent.enclosingElapsedStart;
        enclosingElapsedTimeLimit = parent.enclosingElapsedTimeLimit;
      }
    } else {
      this.parent = null;
      enclosingClock = null;
      enclosingElapsedStart = 0L;
      enclosingElapsedTimeLimit = -1L;
    }
  }

  /** Whether this operation ends before the deadline that it inherited, if any. */
  private boolean ownDeadlineIsFirst() {
    if (enclosingElapsedTimeLimit < 0 || elapsedTimeLimit < 0) {
      return enclosingElapsedTimeLimit < 0;
    }
    long remaining = elapsedTimeLimit - (clock.nanoTime() - elapsedStart);
    long enclosingRemaining =
        enclosingElapsedTimeLimit - (enclosingClock.nanoTime() - enclosingElapsedStart);
    return remaining <= enclosingRemaining;
  }

  /** Returns the shared unrestricted controller. */
  public static OperationController none() {
    return NONE;
  }

  /** Reports whether this controller represents a controlled operation. */
  public boolean isControlled() {
    return controlled;
  }

  /** Starts measurement on the current thread. */
  public void begin(Phase initialPhase) {
    begin(initialPhase, OperationUsage.NONE);
  }

  /** Starts measurement on the current thread, continuing from earlier consumption. */
  public void begin(Phase initialPhase, OperationUsage earlier) {
    if (!controlled) {
      return;
    }
    phase = Objects.requireNonNull(initialPhase, "initialPhase");
    threadId = Thread.currentThread().getId();
    checkCancellation();
    if (elapsedTimeLimit >= 0) {
      elapsedStart = clock.nanoTime() - earlier.elapsedNanos();
    }
    if (cpuTimeLimit >= 0 || allocatedBytesLimit >= 0) {
      meter = meterFactory.apply(limits, phase);
      if (cpuTimeLimit >= 0) {
        cpuStart =
            reading(meter.cpuTimeNanos(threadId), Resource.THREAD_CPU_TIME) - earlier.cpuNanos();
        lastCpuRead = clock.nanoTime();
        lastCpuUsage = earlier.cpuNanos();
      }
      if (allocatedBytesLimit >= 0) {
        allocatedStart =
            reading(meter.allocatedBytes(threadId), Resource.THREAD_ALLOCATED_BYTES)
                - earlier.allocatedBytes();
      }
    }
  }

  /** Requests cooperative cancellation. */
  public void cancel() {
    if (controlled) {
      cancelled = true;
    }
  }

  /** Performs a cheap checkpoint and periodically polls finite limits. */
  public void checkpoint(Phase currentPhase) {
    if (!controlled) {
      return;
    }
    assertThread();
    phase = effectivePhase(currentPhase);
    checkCancellation();
    if (--countdown <= 0) {
      poll();
    }
  }

  /** Performs a cheap checkpoint without changing the current phase. */
  public void checkpoint() {
    if (!controlled) {
      return;
    }
    checkpoint(phase);
  }

  /**
   * Performs an immediate cancellation and finite-limit poll. The thread CPU counter is read at
   * most once per millisecond of elapsed time.
   */
  public void checkpointNow(Phase currentPhase) {
    if (!controlled) {
      return;
    }
    assertThread();
    phase = effectivePhase(currentPhase);
    checkCancellation();
    poll();
  }

  /** Performs an immediate checkpoint without changing the current phase. */
  public void checkpointNow() {
    if (!controlled) {
      return;
    }
    checkpointNow(phase);
  }

  /**
   * Performs the final checkpoint of an operation. In contrast to {@link #checkpointNow()}, it also
   * reads the thread CPU counter if the time since the last reading could exceed the CPU limit,
   * because no other checkpoint follows.
   */
  public void checkpointCompleted() {
    if (!controlled) {
      return;
    }
    checkpointNow();
    if (cpuTimeLimit >= 0) {
      long now = clock.nanoTime();
      // A thread cannot use more CPU time than the time that elapses.
      if (lastCpuUsage + now - lastCpuRead > cpuTimeLimit) {
        pollCpuTime(now);
      }
    }
  }

  /**
   * Performs an immediate poll before an allocation, and aborts if the allocation would exceed the
   * allocated-byte limit. The abort then reports the total including the prevented allocation.
   *
   * @param bytes lower bound of the bytes about to be allocated, so that work within the limit is
   *     never aborted
   */
  public void beforeAllocation(long bytes) {
    if (!controlled) {
      return;
    }
    assertThread();
    checkCancellation();
    poll(bytes);
  }

  /** Reads the consumption so far, including the earlier consumption it continued from. */
  public OperationUsage usage() {
    assertThread();
    return new OperationUsage(
        elapsedTimeLimit >= 0 ? clock.nanoTime() - elapsedStart : 0L,
        cpuTimeLimit >= 0 ? cpuUsage() : 0L,
        allocatedBytesLimit >= 0 ? allocationUsage() : 0L);
  }

  /** Checks cancellation and all limits against the final consumption of this operation. */
  public void checkCompleted(OperationUsage usage) {
    checkCancellation();
    checkElapsedTime(usage.elapsedNanos());
    checkCpuTime(usage.cpuNanos());
    checkAllocatedBytes(usage.allocatedBytes());
  }

  /** Returns the immutable limits associated with this operation. */
  public ResourceLimits limits() {
    return limits;
  }

  /** Temporarily attributes all checkpoints to one construction phase. */
  public PhaseScope overridePhase(Phase forcedPhase) {
    if (!controlled) {
      return PhaseScope.NONE;
    }
    assertThread();
    var previous = phaseOverride;
    var previousPhase = phase;
    phaseOverride = Objects.requireNonNull(forcedPhase, "forcedPhase");
    phase = forcedPhase;
    return () -> {
      phaseOverride = previous;
      phase = previousPhase;
    };
  }

  private Phase effectivePhase(Phase requested) {
    Objects.requireNonNull(requested, "currentPhase");
    return phaseOverride != null ? phaseOverride : requested;
  }

  private void poll() {
    poll(0L);
  }

  private void poll(long upcomingBytes) {
    countdown = POLL_INTERVAL;
    if (enclosingElapsedTimeLimit >= 0) {
      var observed = enclosingClock.nanoTime() - enclosingElapsedStart;
      if (observed > enclosingElapsedTimeLimit) {
        throw limit(
            Reason.ELAPSED_TIME_LIMIT, Resource.ELAPSED_TIME, enclosingElapsedTimeLimit, observed);
      }
    }
    if (elapsedTimeLimit >= 0 || cpuTimeLimit >= 0) {
      pollTime(clock.nanoTime());
    }
    if (allocatedBytesLimit >= 0) {
      checkAllocatedBytes(allocationUsage() + upcomingBytes);
    }
  }

  private void pollTime(long now) {
    checkElapsedTime(now - elapsedStart);
    if (cpuTimeLimit >= 0 && now - lastCpuRead >= CPU_INTERVAL_NANOS) {
      pollCpuTime(now);
    }
  }

  private void pollCpuTime(long now) {
    lastCpuRead = now;
    lastCpuUsage = cpuUsage();
    checkCpuTime(lastCpuUsage);
  }

  private long cpuUsage() {
    var current = reading(meter.cpuTimeNanos(threadId), Resource.THREAD_CPU_TIME);
    return delta(current, cpuStart, Resource.THREAD_CPU_TIME);
  }

  private long allocationUsage() {
    var current = reading(meter.allocatedBytes(threadId), Resource.THREAD_ALLOCATED_BYTES);
    return delta(current, allocatedStart, Resource.THREAD_ALLOCATED_BYTES);
  }

  private void checkElapsedTime(long observed) {
    if (elapsedTimeLimit >= 0 && observed > elapsedTimeLimit) {
      throw limit(Reason.ELAPSED_TIME_LIMIT, Resource.ELAPSED_TIME, elapsedTimeLimit, observed);
    }
  }

  private void checkCpuTime(long observed) {
    if (cpuTimeLimit >= 0 && observed > cpuTimeLimit) {
      throw limit(Reason.CPU_TIME_LIMIT, Resource.THREAD_CPU_TIME, cpuTimeLimit, observed);
    }
  }

  private void checkAllocatedBytes(long observed) {
    if (allocatedBytesLimit >= 0 && observed > allocatedBytesLimit) {
      throw limit(
          Reason.ALLOCATED_BYTES_LIMIT,
          Resource.THREAD_ALLOCATED_BYTES,
          allocatedBytesLimit,
          observed);
    }
  }

  private boolean cancellationRequested() {
    return cancelled || (parent != null && parent.cancellationRequested());
  }

  private void checkCancellation() {
    if (cancellationRequested()) {
      throw new OperationAbortedException(Reason.EXPLICIT_CANCELLATION, phase);
    }
    if (Thread.currentThread().isInterrupted()) {
      throw new OperationAbortedException(Reason.THREAD_INTERRUPTED, phase);
    }
  }

  void assertThread() {
    if (Thread.currentThread().getId() != threadId) {
      throw new IllegalStateException("controlled CEL operation checkpoint changed threads");
    }
  }

  private long reading(long value, Resource resource) {
    if (value < 0) {
      throw unavailable(resource);
    }
    return value;
  }

  private long delta(long current, long baseline, Resource resource) {
    if (current < baseline) {
      throw unavailable(resource);
    }
    return current - baseline;
  }

  private OperationAbortedException unavailable(Resource resource) {
    return new OperationAbortedException(Reason.MEASUREMENT_UNAVAILABLE, phase, resource, -1, -1);
  }

  private OperationAbortedException limit(
      Reason reason, Resource resource, long limit, long observed) {
    return new OperationAbortedException(reason, phase, resource, limit, observed);
  }

  /** Internal non-throwing scope for a temporary phase override. */
  @FunctionalInterface
  public interface PhaseScope extends AutoCloseable {
    PhaseScope NONE = () -> {};

    @Override
    void close();
  }
}
