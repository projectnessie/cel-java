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
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.projectnessie.cel.OperationAbortedException.Phase.EVALUATE;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.projectnessie.cel.OperationAbortedException;
import org.projectnessie.cel.OperationAbortedException.Reason;
import org.projectnessie.cel.ResourceLimits;

class OperationScopeTest {
  private static final ResourceLimits LIMITS =
      ResourceLimits.newBuilder().elapsedTimeLimit(Duration.ofDays(1)).build();

  @Test
  void aNestedScopeDoesNotRemoveTheControllerOfTheOuterScope() {
    var outer = new OperationController(LIMITS);
    var inner = new OperationController(LIMITS);

    try (var ignored = OperationScope.install(outer)) {
      try (var nested = OperationScope.install(inner)) {
        assertThat(OperationScope.current()).isSameAs(inner);
      }
      assertThat(OperationScope.current()).isSameAs(outer);
    }
    assertThat(OperationScope.current().isControlled()).isFalse();
  }

  @Test
  void onlyAJoiningFactoryWithTheSameLimitsSharesTheRunningOperation() {
    var running = new OperationController(LIMITS);
    var other = new OperationController(LIMITS);
    var equalLimits = ResourceLimits.newBuilder().elapsedTimeLimit(Duration.ofDays(1)).build();
    var otherLimits = ResourceLimits.newBuilder().elapsedTimeLimit(Duration.ofDays(2)).build();
    running.begin(EVALUATE);

    try (var ignored = OperationScope.install(running)) {
      assertThat(
              OperationScope.joining(running, () -> OperationScope.handleController(equalLimits)))
          .isSameAs(running);
      assertThat(
              OperationScope.joining(running, () -> OperationScope.handleController(otherLimits)))
          .isNotSameAs(running);
      assertThat(OperationScope.joining(other, () -> OperationScope.handleController(LIMITS)))
          .isNotSameAs(other)
          .isNotSameAs(running);
      assertThat(OperationScope.handleController(LIMITS)).isNotSameAs(running);
    }
  }

  @Test
  void aConcatenationIsCheckedWithBothOperands() {
    int size = OperationCheckpoints.ALLOCATION_CHECK_BYTES;
    var allocated = new AtomicLong();
    var controller =
        new OperationController(
            ResourceLimits.newBuilder().allocatedBytesLimit(2L * size).build(),
            System::nanoTime,
            (limits, phase) ->
                new ThreadResourceMeter() {
                  @Override
                  public long cpuTimeNanos(long threadId) {
                    return 0L;
                  }

                  @Override
                  public long allocatedBytes(long threadId) {
                    return allocated.get();
                  }
                });
    controller.begin(EVALUATE);
    String full = "x".repeat(size);

    try (var ignored = OperationScope.install(controller)) {
      assertThatCode(() -> OperationCheckpoints.beforeConcat(full, full))
          .doesNotThrowAnyException();
      for (String[] operands : new String[][] {{full + full, "x"}, {"x", full + full}}) {
        assertThatThrownBy(() -> OperationCheckpoints.beforeConcat(operands[0], operands[1]))
            .isInstanceOfSatisfying(
                OperationAbortedException.class,
                e -> {
                  assertThat(e.getReason()).isEqualTo(Reason.ALLOCATED_BYTES_LIMIT);
                  assertThat(e.getObserved()).hasValue(2L * size + 1);
                });
      }
    }
  }
}
