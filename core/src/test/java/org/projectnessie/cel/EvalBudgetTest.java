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
package org.projectnessie.cel;

import static java.util.Collections.emptyMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.projectnessie.cel.EnvOption.declarations;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.projectnessie.cel.OperationAbortedException.Reason;
import org.projectnessie.cel.checker.Decls;
import org.projectnessie.cel.common.types.Err;
import org.projectnessie.cel.internal.OperationBudget;
import org.projectnessie.cel.internal.OperationController;
import org.projectnessie.cel.internal.OperationScope;
import org.projectnessie.cel.internal.ThreadResourceMeter;

class EvalBudgetTest {
  private static final Env ENV =
      Env.newEnv(declarations(Decls.newVar("v", Decls.Int), Decls.newVar("s", Decls.String)));

  private final AtomicLong now = new AtomicLong(1_000);
  private final AtomicLong cpu = new AtomicLong(2_000);
  private final AtomicLong allocated = new AtomicLong(3_000);

  @Test
  void consumptionAddsUpOverScopesWithoutTheTimeInBetween() {
    var budget = measuredBudget(limits().elapsedTimeLimit(Duration.ofNanos(10)));
    consume(budget, now, 6);
    now.addAndGet(1_000);
    consume(budget, now, 4);
    budget.check();

    assertAborted(() -> consume(budget, now, 1), Reason.ELAPSED_TIME_LIMIT, 11);
  }

  @Test
  void closingAScopeReportsOverrunsThatNoEvaluationNoticed() {
    var allocation = measuredBudget(limits().allocatedBytesLimit(10));
    consume(allocation, allocated, 10);
    assertAborted(() -> consume(allocation, allocated, 2), Reason.ALLOCATED_BYTES_LIMIT, 12);

    // The clock does not advance, so an evaluation would not read the expensive CPU counter.
    var cpuTime = measuredBudget(limits().cpuTimeLimit(Duration.ofNanos(10)));
    consume(cpuTime, cpu, 10);
    assertAborted(() -> consume(cpuTime, cpu, 3), Reason.CPU_TIME_LIMIT, 13);
  }

  @Test
  void anEndedBudgetStaysEndedAndIsReportedByAllFurtherUse() {
    var budget = EvalBudget.of(limits().allocatedBytesLimit(1_000_000).build());
    var program = program("size(s + s)");
    var scope = budget.open();
    assertThat(program.eval(Map.of("s", "x"), scope).getVal().intValue()).isEqualTo(2);

    // The prevented allocation never happens, so only the budget remembers that it ended.
    Map<String, Object> large = Map.of("s", "x".repeat(600_000));
    assertAborted(() -> program.eval(large, scope), Reason.ALLOCATED_BYTES_LIMIT);
    assertAborted(() -> program.eval(Map.of("s", "x"), scope), Reason.ALLOCATED_BYTES_LIMIT);
    scope.close();
    assertAborted(budget::open, Reason.ALLOCATED_BYTES_LIMIT);
    assertThatThrownBy(budget::check)
        .isInstanceOf(OperationAbortedException.class)
        .hasCauseInstanceOf(OperationAbortedException.class);
  }

  @Test
  void manyCheapEvaluationsExhaustOneBudget() {
    var budget = EvalBudget.of(limits().allocatedBytesLimit(1_000_000).build());
    var program = program("v * 2 + 1");
    assertAborted(
        () -> {
          try (var scope = budget.open()) {
            for (long v = 0; v < 1_000_000; v++) {
              assertThat(program.eval(Map.of("v", v), scope).getVal().intValue())
                  .isEqualTo(v * 2 + 1);
            }
          }
        },
        Reason.ALLOCATED_BYTES_LIMIT);
  }

  @Test
  void celErrorsDoNotEndTheBudget() {
    var budget = EvalBudget.of(ResourceLimits.unlimited());
    var program = program("1 / v");
    try (var scope = budget.open()) {
      assertThat(Err.isError(program.eval(Map.of("v", 0L), scope).getVal())).isTrue();
      assertThat(program.eval(Map.of("v", 1L), scope).getVal().intValue()).isEqualTo(1);
    }
    budget.check();
  }

  @Test
  void cancellationAppliesDuringBetweenAndAtTheEndOfScopes() {
    var program = program("true");

    var during = EvalBudget.of(ResourceLimits.unlimited());
    try (var scope = during.open()) {
      program.eval(emptyMap(), scope);
      CompletableFuture.runAsync(during::cancel).join();
      assertAborted(() -> program.eval(emptyMap(), scope), Reason.EXPLICIT_CANCELLATION);
    }

    var between = EvalBudget.of(ResourceLimits.unlimited());
    between.open().close();
    between.cancel();
    assertAborted(between::check, Reason.EXPLICIT_CANCELLATION);
    assertAborted(between::open, Reason.EXPLICIT_CANCELLATION);

    var atTheEnd = EvalBudget.of(ResourceLimits.unlimited());
    var scope = atTheEnd.open();
    program.eval(emptyMap(), scope);
    atTheEnd.cancel();
    assertAborted(scope::close, Reason.EXPLICIT_CANCELLATION);
  }

  @Test
  void onlyOneScopeCanBeOpenAndOnlyItsThreadCanUseIt() {
    var budget =
        EvalBudget.of(
            limits()
                .cpuTimeLimit(Duration.ofMinutes(1))
                .allocatedBytesLimit(1_000_000_000)
                .build());
    var program = program("true");
    var scope = budget.open();
    assertThatThrownBy(budget::open).isInstanceOf(IllegalStateException.class);
    CompletableFuture.runAsync(
            () -> {
              assertThatThrownBy(() -> program.eval(emptyMap(), scope))
                  .isInstanceOf(IllegalStateException.class);
              assertThatThrownBy(scope::close).isInstanceOf(IllegalStateException.class);
            })
        .join();

    // Misuse by another thread has no effect, and a later scope can use another thread.
    program.eval(emptyMap(), scope);
    scope.close();
    scope.close();
    assertThatThrownBy(() -> program.eval(emptyMap(), scope))
        .isInstanceOf(IllegalStateException.class);
    CompletableFuture.runAsync(
            () -> {
              try (var other = budget.open()) {
                program.eval(emptyMap(), other);
              }
            })
        .join();
    budget.check();
  }

  @Test
  void closingAScopeAgainDoesNotCloseALaterScope() {
    var budget = EvalBudget.of(ResourceLimits.unlimited());
    var first = budget.open();
    first.close();

    try (var second = budget.open()) {
      first.close();
      assertThatThrownBy(budget::open).isInstanceOf(IllegalStateException.class);
      assertThat(program("true").eval(emptyMap(), second).getVal().booleanValue()).isTrue();
    }
  }

  @Test
  void anOpenScopeAffectsOnlyEvaluationsThatUseIt() {
    var budget = EvalBudget.of(ResourceLimits.unlimited());
    try (var scope = budget.open()) {
      var program = program("true");
      program.eval(emptyMap(), scope);
      assertThat(OperationScope.current().isControlled()).isFalse();
      budget.cancel();
      assertThat(program.eval(emptyMap()).getVal().booleanValue()).isTrue();
      assertThat(program.evalCancelable(emptyMap()).eval().getVal().booleanValue()).isTrue();
      assertAborted(() -> program.eval(emptyMap(), scope), Reason.EXPLICIT_CANCELLATION);
    }
  }

  @Test
  void unsupportedImplementationsAreRejected() {
    Program thirdParty = vars -> null;
    try (var scope = EvalBudget.of(ResourceLimits.unlimited()).open()) {
      assertThatThrownBy(() -> thirdParty.eval(emptyMap(), scope))
          .isInstanceOf(UnsupportedOperationException.class);
    }
    assertThatThrownBy(() -> program("true").eval(emptyMap(), () -> {}))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static ResourceLimits.Builder limits() {
    return ResourceLimits.newBuilder();
  }

  private static Program program(String expression) {
    return ENV.program(ENV.compile(expression).getAst());
  }

  private EvalBudget measuredBudget(ResourceLimits.Builder limits) {
    return new OperationBudget(
        () ->
            new OperationController(
                limits.build(),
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
                    }));
  }

  private static void consume(EvalBudget budget, AtomicLong counter, long amount) {
    try (var ignored = budget.open()) {
      counter.addAndGet(amount);
    }
  }

  private static void assertAborted(ThrowingCallable action, Reason reason) {
    assertThatThrownBy(action)
        .isInstanceOfSatisfying(
            OperationAbortedException.class, e -> assertThat(e.getReason()).isEqualTo(reason));
  }

  private static void assertAborted(ThrowingCallable action, Reason reason, long observed) {
    assertThatThrownBy(action)
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e -> {
              assertThat(e.getReason()).isEqualTo(reason);
              assertThat(e.getObserved()).hasValue(observed);
            });
  }
}
