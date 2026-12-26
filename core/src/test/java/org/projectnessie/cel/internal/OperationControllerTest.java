/*
 * Copyright (C) 2026 The Authors of CEL-Java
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.projectnessie.cel.OperationAbortedException.Phase.EVALUATE;
import static org.projectnessie.cel.OperationAbortedException.Phase.OPTIMIZE;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.projectnessie.cel.OperationAbortedException;
import org.projectnessie.cel.OperationAbortedException.Phase;
import org.projectnessie.cel.OperationAbortedException.Reason;
import org.projectnessie.cel.ResourceLimits;

class OperationControllerTest {
  private static final long CPU_INTERVAL = Duration.ofMillis(1).toNanos();

  @Test
  void elapsedTimeUsesMonotonicDelta() {
    var now = new AtomicLong(100);
    var controller =
        new OperationController(
            ResourceLimits.newBuilder().elapsedTimeLimit(Duration.ofNanos(10)).build(),
            now::get,
            (limits, phase) -> new FixedMeter(0, 0));

    controller.begin(EVALUATE);
    now.set(111);

    assertThatThrownBy(() -> controller.checkpointNow(EVALUATE))
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e -> {
              assertThat(e.getReason()).isEqualTo(Reason.ELAPSED_TIME_LIMIT);
              assertThat(e.getLimit()).hasValue(10);
              assertThat(e.getObserved()).hasValue(11);
            });
  }

  @Test
  void elapsedLimitIsInclusiveAndNanoTimeWrapUsesSignedSubtraction() {
    var now = new AtomicLong(Long.MAX_VALUE - 5);
    var controller =
        new OperationController(
            ResourceLimits.newBuilder().elapsedTimeLimit(Duration.ofNanos(11)).build(),
            now::get,
            (limits, phase) -> new FixedMeter(0, 0));

    controller.begin(EVALUATE);
    now.set(Long.MIN_VALUE + 5);
    controller.checkpointNow(EVALUATE);
    now.incrementAndGet();

    assertThatThrownBy(() -> controller.checkpointNow(EVALUATE))
        .isInstanceOfSatisfying(
            OperationAbortedException.class, e -> assertThat(e.getObserved()).hasValue(12));
  }

  @Test
  void childControllersCancelInwardOnlyAndObserveTheParentDeadline() {
    var now = new AtomicLong(100);
    var parent =
        new OperationController(
            ResourceLimits.newBuilder().elapsedTimeLimit(Duration.ofNanos(10)).build(),
            now::get,
            (limits, phase) -> new FixedMeter(0, 0));
    parent.begin(EVALUATE);

    var child =
        new OperationController(
            ResourceLimits.unlimited(), now::get, (limits, phase) -> new FixedMeter(0, 0), parent);
    child.cancel();
    parent.checkpointNow(EVALUATE);

    var deadlineChild =
        new OperationController(
            ResourceLimits.unlimited(), now::get, (limits, phase) -> new FixedMeter(0, 0), parent);
    deadlineChild.begin(EVALUATE);
    now.set(111);
    assertThatThrownBy(() -> deadlineChild.checkpointNow(EVALUATE))
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e -> {
              assertThat(e.getReason()).isEqualTo(Reason.ELAPSED_TIME_LIMIT);
              assertThat(e.getLimit()).hasValue(10);
              assertThat(e.getObserved()).hasValue(11);
            });

    now.set(100);
    var cancelledChild =
        new OperationController(
            ResourceLimits.unlimited(), now::get, (limits, phase) -> new FixedMeter(0, 0), parent);
    cancelledChild.begin(EVALUATE);
    parent.cancel();
    assertThatThrownBy(() -> cancelledChild.checkpoint(EVALUATE))
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e -> assertThat(e.getReason()).isEqualTo(Reason.EXPLICIT_CANCELLATION));
  }

  /** The earliest deadline applies, also if it belongs to an operation further outside. */
  @ParameterizedTest
  @ValueSource(longs = {-1, 5, 1_000})
  void nestedControllersObserveTheEarliestDeadline(long middleLimit) {
    var now = new AtomicLong(100);
    BiFunction<ResourceLimits, Phase, ThreadResourceMeter> meter =
        (limits, phase) -> new FixedMeter(0, 0);
    var outer =
        new OperationController(
            ResourceLimits.newBuilder().elapsedTimeLimit(Duration.ofNanos(10)).build(),
            now::get,
            meter);
    outer.begin(EVALUATE);
    now.set(102);
    var middle =
        new OperationController(
            middleLimit < 0
                ? ResourceLimits.unlimited()
                : ResourceLimits.newBuilder()
                    .elapsedTimeLimit(Duration.ofNanos(middleLimit))
                    .build(),
            now::get,
            meter,
            outer);
    middle.begin(EVALUATE);
    var inner =
        new OperationController(
            ResourceLimits.newBuilder().elapsedTimeLimit(Duration.ofNanos(1_000)).build(),
            now::get,
            meter,
            middle);
    inner.begin(EVALUATE);

    // The outer operation started at 100 and ends at 110; with a limit of 5, the middle one ends at
    // 107.
    boolean middleEndsFirst = middleLimit == 5;
    long deadline = middleEndsFirst ? 107 : 110;
    now.set(deadline);
    inner.checkpointNow(EVALUATE);
    now.set(deadline + 1);
    assertThatThrownBy(() -> inner.checkpointNow(EVALUATE))
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e -> {
              assertThat(e.getReason()).isEqualTo(Reason.ELAPSED_TIME_LIMIT);
              assertThat(e.getLimit()).hasValue(middleEndsFirst ? 5 : 10);
              assertThat(e.getObserved()).hasValue(middleEndsFirst ? 6 : 11);
            });
  }

  @Test
  void cheapCheckpointsPollEverySixtyFourInvocations() {
    var clockReads = new AtomicInteger();
    var controller =
        new OperationController(
            ResourceLimits.newBuilder().elapsedTimeLimit(Duration.ofSeconds(1)).build(),
            clockReads::getAndIncrement,
            (limits, phase) -> new FixedMeter(0, 0));

    controller.begin(EVALUATE);
    assertThat(clockReads).hasValue(1);
    for (int i = 0; i < 63; i++) {
      controller.checkpoint(EVALUATE);
    }
    assertThat(clockReads).hasValue(1);
    controller.checkpoint(EVALUATE);
    assertThat(clockReads).hasValue(2);
  }

  @Test
  void onlyTheCpuCounterIsReadAtMostOncePerMillisecond() {
    var cpuReads = new AtomicInteger();
    var allocationReads = new AtomicInteger();
    var now = new AtomicLong();
    var controller =
        new OperationController(
            ResourceLimits.newBuilder()
                .cpuTimeLimit(Duration.ofSeconds(1))
                .allocatedBytesLimit(1_000_000)
                .build(),
            now::get,
            (limits, phase) ->
                new ThreadResourceMeter() {
                  @Override
                  public long cpuTimeNanos(long threadId) {
                    cpuReads.incrementAndGet();
                    return 0;
                  }

                  @Override
                  public long allocatedBytes(long threadId) {
                    allocationReads.incrementAndGet();
                    return 0;
                  }
                });

    controller.begin(EVALUATE);
    assertThat(cpuReads).hasValue(1);
    assertThat(allocationReads).hasValue(1);
    for (int i = 0; i < 100; i++) {
      controller.checkpointNow(EVALUATE);
    }
    assertThat(cpuReads).hasValue(1);
    assertThat(allocationReads).hasValue(101);
    now.set(CPU_INTERVAL - 1);
    controller.checkpointNow(EVALUATE);
    assertThat(cpuReads).hasValue(1);
    now.set(CPU_INTERVAL);
    controller.checkpointNow(EVALUATE);
    assertThat(cpuReads).hasValue(2);
    controller.checkpointNow(EVALUATE);
    assertThat(cpuReads).hasValue(2);
  }

  @Test
  void completionReadsTheCpuCounterIfTheLimitCouldBeExceeded() throws Exception {
    // Limit in microseconds, used CPU time and elapsed time of the operation, expected readings
    long[][] cases = {
      {100, 200, 400, 2},
      {200, 200, 400, 2},
      {400, 200, 400, 1},
      {1_000_000, 200, 400, 1},
      {1_000_000, 2_000, 3_000, 2}
    };
    for (long[] c : cases) {
      for (boolean checked : new boolean[] {false, true}) {
        var now = new AtomicLong(-50_000);
        var cpu = new AtomicLong(7_000);
        var cpuReads = new AtomicInteger();
        var controller =
            new OperationController(
                ResourceLimits.newBuilder().cpuTimeLimit(Duration.ofNanos(c[0] * 1_000)).build(),
                now::get,
                (limits, phase) ->
                    new ThreadResourceMeter() {
                      @Override
                      public long cpuTimeNanos(long threadId) {
                        cpuReads.incrementAndGet();
                        return cpu.get();
                      }

                      @Override
                      public long allocatedBytes(long threadId) {
                        throw new UnsupportedOperationException();
                      }
                    });
        Supplier<Integer> action =
            () -> {
              cpu.addAndGet(c[1] * 1_000);
              now.addAndGet(c[2] * 1_000);
              return 1;
            };
        Callable<Integer> operation =
            checked
                ? new CheckedControlledOperation<Integer, Exception>(
                        controller, EVALUATE, action::get)
                    ::execute
                : new ControlledOperation<>(controller, EVALUATE, action)::execute;
        if (c[1] > c[0]) {
          assertThatThrownBy(operation::call)
              .isInstanceOfSatisfying(
                  OperationAbortedException.class,
                  e -> {
                    assertThat(e.getReason()).isEqualTo(Reason.CPU_TIME_LIMIT);
                    assertThat(e.getObserved()).hasValue(c[1] * 1_000);
                  });
        } else {
          assertThat(operation.call()).isEqualTo(1);
        }
        assertThat(cpuReads).as("%s", c).hasValue((int) c[3]);
      }
    }
  }

  @Test
  void upcomingAllocationsCountAgainstTheLimitOnlyWhileTheyArePending() {
    var allocated = new AtomicLong(1_000);
    var controller =
        new OperationController(
            ResourceLimits.newBuilder().allocatedBytesLimit(100).build(),
            () -> {
              throw new AssertionError("an allocation limit does not need the clock");
            },
            (limits, phase) -> new FixedMeter(new AtomicLong(), allocated));
    controller.begin(EVALUATE);

    controller.beforeAllocation(100);
    controller.beforeAllocation(100);
    allocated.set(1_040);
    controller.beforeAllocation(60);
    assertThatThrownBy(() -> controller.beforeAllocation(61))
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e -> {
              assertThat(e.getReason()).isEqualTo(Reason.ALLOCATED_BYTES_LIMIT);
              assertThat(e.getLimit()).hasValue(100);
              assertThat(e.getObserved()).hasValue(101);
            });

    controller.cancel();
    assertThatThrownBy(() -> controller.beforeAllocation(1))
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e -> assertThat(e.getReason()).isEqualTo(Reason.EXPLICIT_CANCELLATION));
  }

  @Test
  void phaseOverrideAttributesInternalEvaluationToOptimizer() {
    var now = new AtomicLong();
    var controller =
        new OperationController(
            ResourceLimits.newBuilder().elapsedTimeLimit(Duration.ofNanos(1)).build(),
            now::get,
            (limits, phase) -> new FixedMeter(0, 0));
    controller.begin(OPTIMIZE);
    now.set(2);

    try (var ignored = controller.overridePhase(OPTIMIZE)) {
      assertThatThrownBy(() -> controller.checkpointNow(EVALUATE))
          .isInstanceOfSatisfying(
              OperationAbortedException.class, e -> assertThat(e.getPhase()).isEqualTo(OPTIMIZE));
    }

    controller.begin(EVALUATE);
    controller.overridePhase(OPTIMIZE).close();
    now.addAndGet(2);
    assertThatThrownBy(controller::checkpointNow)
        .isInstanceOfSatisfying(
            OperationAbortedException.class, e -> assertThat(e.getPhase()).isEqualTo(EVALUATE));
  }

  @Test
  void immediateCheckpointsObserveCancellation() {
    var controller = new OperationController(ResourceLimits.unlimited());
    controller.begin(EVALUATE);
    controller.checkpointNow(EVALUATE);
    controller.cancel();

    assertThatThrownBy(() -> controller.checkpointNow(EVALUATE))
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e -> assertThat(e.getReason()).isEqualTo(Reason.EXPLICIT_CANCELLATION));
  }

  @Test
  void anInheritedDeadlineIsInclusive() {
    var now = new AtomicLong(100);
    var parent =
        new OperationController(
            ResourceLimits.newBuilder().elapsedTimeLimit(Duration.ofNanos(10)).build(),
            now::get,
            (limits, phase) -> new FixedMeter(0, 0));
    parent.begin(EVALUATE);
    var child =
        new OperationController(
            ResourceLimits.unlimited(), now::get, (limits, phase) -> new FixedMeter(0, 0), parent);
    child.begin(EVALUATE);

    now.set(110);
    child.checkpointNow(EVALUATE);
    now.set(111);
    assertThatThrownBy(() -> child.checkpointNow(EVALUATE))
        .isInstanceOf(OperationAbortedException.class);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void anOperationIsCheckedAfterItsAction(boolean joined) {
    var now = new AtomicLong();
    var controller =
        new OperationController(
            ResourceLimits.newBuilder().elapsedTimeLimit(Duration.ofNanos(10)).build(),
            now::get,
            (limits, phase) -> new FixedMeter(0, 0));
    var operation = new ControlledOperation<>(controller, EVALUATE, () -> now.addAndGet(11));

    if (joined) {
      controller.begin(EVALUATE);
      try (var ignored = OperationScope.install(controller)) {
        assertThatThrownBy(operation::execute).isInstanceOf(OperationAbortedException.class);
      }
    } else {
      assertThatThrownBy(operation::execute).isInstanceOf(OperationAbortedException.class);
    }
  }

  @Test
  void cpuAndAllocationUseOperationBaselines() {
    var cpu = new AtomicLong(40);
    var allocated = new AtomicLong(80);
    var limits =
        ResourceLimits.newBuilder()
            .cpuTimeLimit(Duration.ofNanos(5))
            .allocatedBytesLimit(100)
            .build();
    var now = new AtomicLong();
    var controller =
        new OperationController(
            limits,
            now::get,
            (ignored, phase) ->
                new ThreadResourceMeter() {
                  @Override
                  public long cpuTimeNanos(long threadId) {
                    return cpu.get();
                  }

                  @Override
                  public long allocatedBytes(long threadId) {
                    return allocated.get();
                  }
                });

    controller.begin(EVALUATE);
    cpu.set(46);
    now.set(CPU_INTERVAL);

    assertThatThrownBy(() -> controller.checkpointNow(EVALUATE))
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e -> assertThat(e.getReason()).isEqualTo(Reason.CPU_TIME_LIMIT));
  }

  @Test
  void allocationUsesItsOwnOperationBaseline() {
    var allocated = new AtomicLong(1_000);
    var controller =
        new OperationController(
            ResourceLimits.newBuilder().allocatedBytesLimit(5).build(),
            () -> 0,
            (limits, phase) -> new FixedMeter(new AtomicLong(), allocated));

    controller.begin(EVALUATE);
    allocated.set(1_006);

    assertThatThrownBy(() -> controller.checkpointNow(EVALUATE))
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e -> {
              assertThat(e.getReason()).isEqualTo(Reason.ALLOCATED_BYTES_LIMIT);
              assertThat(e.getObserved()).hasValue(6);
            });
  }

  @Test
  void preCancellationDoesNotInitializeManagementMeter() {
    var factoryCalls = new AtomicInteger();
    var controller =
        new OperationController(
            ResourceLimits.newBuilder().allocatedBytesLimit(1).build(),
            () -> 0,
            (limits, phase) -> {
              factoryCalls.incrementAndGet();
              return new FixedMeter(0, 0);
            });
    controller.cancel();

    assertThatThrownBy(() -> controller.begin(EVALUATE))
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e -> assertThat(e.getReason()).isEqualTo(Reason.EXPLICIT_CANCELLATION));
    assertThat(factoryCalls).hasValue(0);
  }

  @Test
  void preExistingInterruptionIsObservedAndPreserved() {
    var controller = new OperationController(ResourceLimits.unlimited());
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> controller.begin(EVALUATE))
          .isInstanceOfSatisfying(
              OperationAbortedException.class,
              e -> assertThat(e.getReason()).isEqualTo(Reason.THREAD_INTERRUPTED));
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void negativeOrRegressingMeasurementsFailClosed() {
    var negative =
        new OperationController(
            ResourceLimits.newBuilder().cpuTimeLimit(Duration.ofNanos(1)).build(),
            () -> 0,
            (limits, phase) -> new FixedMeter(-1, 0));
    assertThatThrownBy(() -> negative.begin(EVALUATE))
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e -> assertThat(e.getReason()).isEqualTo(Reason.MEASUREMENT_UNAVAILABLE));

    var cpu = new AtomicLong(10);
    var now = new AtomicLong();
    var regressing =
        new OperationController(
            ResourceLimits.newBuilder().cpuTimeLimit(Duration.ofNanos(100)).build(),
            now::get,
            (limits, phase) -> new FixedMeter(cpu, new AtomicLong()));
    regressing.begin(EVALUATE);
    cpu.set(9);
    now.set(CPU_INTERVAL);
    assertThatThrownBy(() -> regressing.checkpointNow(EVALUATE))
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e -> assertThat(e.getReason()).isEqualTo(Reason.MEASUREMENT_UNAVAILABLE));
  }

  @Test
  void controlledOperationRestoresScopeAfterArbitraryFailure() {
    var original = OperationScope.current();
    var controller = new OperationController(ResourceLimits.unlimited());
    var operation =
        new ControlledOperation<Object>(
            controller,
            EVALUATE,
            () -> {
              assertThat(OperationScope.current()).isSameAs(controller);
              throw new IllegalArgumentException("action failure");
            });

    assertThatThrownBy(operation::execute)
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("action failure");
    assertThat(OperationScope.current()).isSameAs(original);
    assertThatThrownBy(operation::execute).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void checkpointsAreConfinedToTheExecutingThread() throws InterruptedException {
    var controller = new OperationController(ResourceLimits.unlimited());
    controller.begin(EVALUATE);
    var failure = new AtomicReference<Throwable>();
    var thread =
        new Thread(
            () -> {
              try {
                controller.checkpoint(EVALUATE);
              } catch (Throwable t) {
                failure.set(t);
              }
            });
    thread.start();
    thread.join();

    assertThat(failure.get()).isInstanceOf(IllegalStateException.class);
  }

  private record FixedMeter(AtomicLong cpu, AtomicLong allocated) implements ThreadResourceMeter {
    FixedMeter(long cpu, long allocated) {
      this(new AtomicLong(cpu), new AtomicLong(allocated));
    }

    @Override
    public long cpuTimeNanos(long threadId) {
      return cpu.get();
    }

    @Override
    public long allocatedBytes(long threadId) {
      return allocated.get();
    }
  }
}
