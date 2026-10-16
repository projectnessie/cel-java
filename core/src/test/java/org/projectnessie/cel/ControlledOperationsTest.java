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
package org.projectnessie.cel;

import static java.util.Collections.emptyMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.projectnessie.cel.EnvOption.declarations;
import static org.projectnessie.cel.EvalOption.OptDisableNativeEval;
import static org.projectnessie.cel.ProgramOption.evalOptions;
import static org.projectnessie.cel.ProgramOption.functions;
import static org.projectnessie.cel.checker.Decls.Int;
import static org.projectnessie.cel.checker.Decls.newFunction;
import static org.projectnessie.cel.checker.Decls.newOverload;
import static org.projectnessie.cel.common.types.IntT.intOf;

import com.google.api.expr.v1alpha1.Expr;
import com.google.api.expr.v1alpha1.SourceInfo;
import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.projectnessie.cel.checker.Decls;
import org.projectnessie.cel.common.Source;
import org.projectnessie.cel.common.types.pb.ProtoTypeRegistry;
import org.projectnessie.cel.common.types.ref.TypeEnum;
import org.projectnessie.cel.common.types.ref.TypeRegistry;
import org.projectnessie.cel.extension.StringsLib;
import org.projectnessie.cel.internal.OperationController;
import org.projectnessie.cel.internal.OperationScope;
import org.projectnessie.cel.interpreter.ActivationFunction;
import org.projectnessie.cel.interpreter.functions.Overload;

class ControlledOperationsTest {
  @Test
  void controlledCompilePlanAndEvaluationSucceed() {
    var env = Env.newEnv();
    var checked = env.compileCancelable("[1, 2, 3].exists(x, x == 2)").execute();
    assertThat(checked.hasIssues()).isFalse();

    var program = env.programCancelable(checked.getAst()).execute();
    assertThat(program.evalCancelable(emptyMap()).eval().getVal().booleanValue()).isTrue();
  }

  @Test
  void preCancelledEvaluationAbortsAndHandleIsOneShot() {
    var env = Env.newEnv();
    var checked = env.compile("true");
    var handle = env.program(checked.getAst()).evalCancelable(emptyMap());
    handle.cancel();

    assertThatThrownBy(handle::eval)
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e ->
                assertThat(e.getReason())
                    .isEqualTo(OperationAbortedException.Reason.EXPLICIT_CANCELLATION));
    assertThatThrownBy(handle::eval).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void structuralLimitsApplyAfterMacroExpansion() {
    var limits = ResourceLimits.newBuilder().astNodeLimit(1).build();
    var handle = Env.newEnv().parseCancelable("[1, 2].exists(x, x == 2)", limits);

    assertThatThrownBy(handle::execute)
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e -> {
              assertThat(e.getReason()).isEqualTo(OperationAbortedException.Reason.AST_NODE_LIMIT);
              assertThat(e.getPhase()).isEqualTo(OperationAbortedException.Phase.AST_BUILD);
            });
  }

  @Test
  void metadataLimitReportsTheTotalAcrossRetainedMacroTrees() {
    var env = Env.newEnv();
    var scalar =
        Expr.newBuilder()
            .setId(1)
            .setConstExpr(com.google.api.expr.v1alpha1.Constant.getDefaultInstance())
            .build();
    var info = SourceInfo.newBuilder().putMacroCalls(1, scalar).build();
    var ast = new Ast(scalar, info, Source.newTextSource(""));
    long metadataBeforeRetainedTrees =
        (long) info.getPositionsCount() + info.getLineOffsetsCount() + info.getMacroCallsCount();
    var limits =
        ResourceLimits.newBuilder().astMetadataEntryLimit(metadataBeforeRetainedTrees).build();

    assertThatThrownBy(() -> env.checkCancelable(ast, limits).execute())
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e -> {
              assertThat(e.getReason())
                  .isEqualTo(OperationAbortedException.Reason.AST_METADATA_LIMIT);
              assertThat(e.getLimit()).hasValue(metadataBeforeRetainedTrees);
              assertThat(e.getObserved()).hasValue(metadataBeforeRetainedTrees + 1);
            });
  }

  @Test
  void structuralAdmissionHandlesDeepCallerSuppliedAstIteratively() {
    Expr expression =
        Expr.newBuilder()
            .setId(1)
            .setConstExpr(com.google.api.expr.v1alpha1.Constant.getDefaultInstance())
            .build();
    for (int depth = 2; depth <= 2_000; depth++) {
      expression =
          Expr.newBuilder()
              .setId(depth)
              .setSelectExpr(Expr.Select.newBuilder().setOperand(expression).setField("field"))
              .build();
    }
    var ast =
        new Ast(
            expression,
            SourceInfo.getDefaultInstance(),
            Source.newStringSource("", "deep imported AST"));
    var limits = ResourceLimits.newBuilder().astDepthLimit(1_999).build();

    assertThatThrownBy(() -> Env.newEnv().checkCancelable(ast, limits).execute())
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e -> {
              assertThat(e.getReason()).isEqualTo(OperationAbortedException.Reason.AST_DEPTH_LIMIT);
              assertThat(e.getLimit()).hasValue(1_999);
              assertThat(e.getObserved()).hasValue(2_000);
            });
  }

  @Test
  void cancellationFromActivationEscapesEstablishedAndNativeFastPaths() {
    for (var options :
        new ProgramOption[][] {new ProgramOption[0], {evalOptions(OptDisableNativeEval)}}) {
      var env = Env.newEnv(declarations(Decls.newVar("xs", Decls.newListType(Decls.Int))));
      var checked = env.compile("xs.exists(x, x == 3)");
      var program = env.program(checked.getAst(), options);
      var handleReference = new AtomicReference<CancelableEval>();
      ActivationFunction activation =
          name -> {
            handleReference.get().cancel();
            return name.equals("xs") ? List.of(1L, 2L, 3L) : ActivationFunction.ABSENT;
          };
      var handle = program.evalCancelable(activation);
      handleReference.set(handle);

      assertThatThrownBy(handle::eval)
          .isInstanceOfSatisfying(
              OperationAbortedException.class,
              e ->
                  assertThat(e.getReason())
                      .isEqualTo(OperationAbortedException.Reason.EXPLICIT_CANCELLATION));
    }
  }

  @Test
  void cancellationRequestedByCustomOverloadIsObservedAtCallbackBoundary() {
    var env =
        Env.newEnv(
            declarations(
                newFunction("cancel_me", newOverload("cancel_me_int", List.of(Int), Int)),
                newFunction("observe", newOverload("observe_int", List.of(Int), Int))));
    var checked = env.compile("cancel_me(1) + observe(1)");
    var handleReference = new AtomicReference<CancelableEval>();
    var observerCalled = new AtomicBoolean();
    var program =
        env.program(
            checked.getAst(),
            functions(
                Overload.unary(
                    "cancel_me_int",
                    ignored -> {
                      handleReference.get().cancel();
                      return intOf(1);
                    }),
                Overload.unary(
                    "observe_int",
                    ignored -> {
                      observerCalled.set(true);
                      return intOf(1);
                    })));
    var handle = program.evalCancelable(emptyMap());
    handleReference.set(handle);

    assertThatThrownBy(handle::eval)
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e -> {
              assertThat(e.getReason())
                  .isEqualTo(OperationAbortedException.Reason.EXPLICIT_CANCELLATION);
              assertThat(e.getPhase()).isEqualTo(OperationAbortedException.Phase.EVALUATE);
            });
    assertThat(observerCalled).isFalse();
  }

  @Test
  void nestedHandlesDoNotShareTheEnclosingOperation() {
    var innerEnv = Env.newEnv();
    var innerProgram = innerEnv.program(innerEnv.compile("1 + 1").getAst());
    var env =
        Env.newEnv(
            declarations(
                newFunction("cancel_inner", newOverload("cancel_inner_int", List.of(Int), Int)),
                newFunction("other_thread", newOverload("other_thread_int", List.of(Int), Int))));
    var checked = env.compile("cancel_inner(1) + other_thread(1)");
    var program =
        env.program(
            checked.getAst(),
            functions(
                Overload.unary(
                    "cancel_inner_int",
                    ignored -> {
                      var inner = innerProgram.evalCancelable(emptyMap());
                      inner.cancel();
                      assertThatThrownBy(inner::eval).isInstanceOf(OperationAbortedException.class);
                      var compile = innerEnv.compileCancelable("2 + 2");
                      compile.cancel();
                      assertThatThrownBy(compile::execute)
                          .isInstanceOf(OperationAbortedException.class);
                      return intOf(1);
                    }),
                Overload.unary(
                    "other_thread_int",
                    ignored -> {
                      var inner = innerProgram.evalCancelable(emptyMap());
                      return CompletableFuture.supplyAsync(() -> inner.eval().getVal()).join();
                    })));

    var outer = program.evalCancelable(emptyMap()).eval();
    assertThat(outer.getVal().intValue()).isEqualTo(3L);
  }

  @Test
  void nestedHandlesObserveCancellationOfTheEnclosingOperation() {
    var innerEnv = Env.newEnv();
    var innerProgram = innerEnv.program(innerEnv.compile("1 + 1").getAst());
    var env =
        Env.newEnv(
            declarations(newFunction("nested", newOverload("nested_int", List.of(Int), Int))));
    var outerHandle = new AtomicReference<CancelableEval>();
    var innerFailure = new AtomicReference<Throwable>();
    var program =
        env.program(
            env.compile("nested(1)").getAst(),
            functions(
                Overload.unary(
                    "nested_int",
                    ignored -> {
                      var inner = innerProgram.evalCancelable(emptyMap());
                      outerHandle.get().cancel();
                      try {
                        inner.eval();
                      } catch (OperationAbortedException e) {
                        innerFailure.set(e);
                        throw e;
                      }
                      return intOf(1);
                    })));
    var handle = program.evalCancelable(emptyMap());
    outerHandle.set(handle);

    assertThatThrownBy(handle::eval).isInstanceOf(OperationAbortedException.class);
    assertThat(innerFailure.get())
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e ->
                assertThat(e.getReason())
                    .isEqualTo(OperationAbortedException.Reason.EXPLICIT_CANCELLATION));
  }

  @Test
  void nativeLoopsCheckpointEveryIteration() {
    int size = 64 * 100;
    long[] xs = new long[size];
    String[] names = new String[size];
    for (int i = 0; i < size; i++) {
      xs[i] = i;
      names[i] = "n" + i;
    }
    Map<String, Object> input = Map.of("xs", xs, "ys", xs.clone(), "names", names);

    // A controller polls its clock once per 64 checkpoints. The mapped folds traverse the source
    // twice (map, then predicate); the other expressions traverse it once. The exact and general
    // registries reach different native loops for membership and equality, so both are checked.
    Map<String, Integer> minimumPolls =
        Map.of(
            "xs.map(x, x + 1).all(y, y > 0)", 2 * size / 64 - 2,
            "xs.map(x, x + 1).exists_one(y, y == 1)", 2 * size / 64 - 2,
            "'missing' in names", size / 64 - 1,
            "xs == ys", size / 64 - 1);
    for (TypeRegistry registry :
        List.of(ProtoTypeRegistry.newExactAggregateRegistry(), ProtoTypeRegistry.newRegistry())) {
      var env =
          Env.newCustomEnv(
              registry,
              List.of(
                  Library.StdLib(),
                  declarations(
                      Decls.newVar("xs", Decls.newListType(Int)),
                      Decls.newVar("ys", Decls.newListType(Int)),
                      Decls.newVar("names", Decls.newListType(Decls.String)))));
      minimumPolls.forEach(
          (expression, minimum) -> {
            var program = env.program(env.compile(expression).getAst());
            var polls = new AtomicLong();
            var controller =
                new OperationController(
                    ResourceLimits.newBuilder().elapsedTimeLimit(Duration.ofDays(1)).build(),
                    polls::getAndIncrement,
                    (limits, phase) -> {
                      throw new UnsupportedOperationException();
                    });
            controller.begin(OperationAbortedException.Phase.EVALUATE);
            try (var ignored = OperationScope.install(controller)) {
              assertThat(program.eval(input).getVal().type().typeEnum())
                  .as(expression)
                  .isEqualTo(TypeEnum.Bool);
            }
            assertThat(polls.get()).as(expression).isGreaterThanOrEqualTo(minimum);
          });
    }
  }

  @Test
  void abortsInConditionalBranchesAreNotAbsorbedAsErrors() {
    var env = Env.newEnv(declarations(Decls.newVar("x", Int), Decls.newVar("y", Int)));
    ActivationFunction activation =
        name -> {
          if (name.equals("y")) {
            throw new OperationAbortedException(
                OperationAbortedException.Reason.EXPLICIT_CANCELLATION,
                OperationAbortedException.Phase.EVALUATE);
          }
          return name.equals("x") ? 1L : ActivationFunction.ABSENT;
        };
    for (String expression :
        List.of(
            "y > 0 || true",
            "(x > 0 ? y > 0 : false) || true",
            "(y > 0 ? true : false) || true",
            "(x > 0 ? y : 0) == 1 || true",
            "(x > 0 ? string(y) : '') == '1' || true",
            "(x > 0 ? double(y) : 0.0) == 1.0 || true",
            "(x > 0 ? uint(y) : 0u) == 1u || true")) {
      var ast = env.compile(expression).getAst();
      for (var options : List.of(evalOptions(), evalOptions(OptDisableNativeEval))) {
        var program = env.program(ast, options);
        assertThatThrownBy(() -> program.eval(activation))
            .as(expression)
            .isInstanceOf(OperationAbortedException.class);
      }
    }
  }

  @Test
  void allocationLimitStopsConcatenationBeforeTheCopy() {
    Map<String, Object> input =
        Map.of("s", "x", "b", new byte[] {1}, "xs", List.of(1L), "array", new long[] {1L});
    var env =
        Env.newEnv(
            declarations(
                Decls.newVar("s", Decls.String),
                Decls.newVar("b", Decls.Bytes),
                Decls.newVar("xs", Decls.newListType(Int)),
                Decls.newVar("array", Decls.newListType(Int))));
    for (String variable : List.of("s", "b", "xs", "array")) {
      // Few checkpoints, but every step doubles the value: 32 MB of strings, 128 MB of lists.
      var ast = env.compile("size([" + variable + "]" + ".map(x, x + x)".repeat(24) + "[0]) > 0");
      for (var options : List.of(evalOptions(), evalOptions(OptDisableNativeEval))) {
        assertAllocationAbort(env.program(ast.getAst(), options), input, variable);
      }
    }
  }

  @Test
  void allocationLimitStopsAmplifyingStringFunctionsBeforeTheResult() {
    Map<String, Object> input = Map.of("s", "x".repeat(5_000), "xs", new long[2_500]);
    var env =
        Env.newEnv(
            StringsLib.strings(),
            declarations(
                Decls.newVar("s", Decls.String), Decls.newVar("xs", Decls.newListType(Int))));
    for (String expression :
        List.of(
            "s.replace('', s)",
            "s.replace('x', s)",
            "s.replace('', s, 5000)",
            "s.replace('x', s, 5000)",
            "xs.map(x, s + s).join()",
            "xs.map(x, s).join(s)",
            "'%s'.format([xs.map(x, s + s)])",
            "'%.20000000f'.format([1.0])",
            "'%.20000000e'.format([1.0])")) {
      var program = env.program(env.compile("size(" + expression + ") > 0").getAst());
      assertAllocationAbort(program, input, expression);
    }
  }

  @Test
  void allocationChecksDoNotAbortResultsWithinTheLimit() {
    // 'y' does not occur, so the largest conceivable result (25 MB) is not the actual one.
    Map<String, Object> input = Map.of("s", "x".repeat(5_000));
    var env = Env.newEnv(StringsLib.strings(), declarations(Decls.newVar("s", Decls.String)));
    for (var expected :
        Map.of(
                "s.replace('y', s)", 5_000,
                "s.replace('y', s, 5000)", 5_000,
                "s.replace('x', s, 10)", 54_990,
                "(s + s).replace('xx', '')", 0,
                "'abc'.replace('', s + s, 9)", 30_003,
                "[s, s].join(s)", 15_000,
                "'%s-%s'.format([s, s])", 10_001,
                "s + s + s", 15_000)
            .entrySet()) {
      var program = env.program(env.compile("size(" + expected.getKey() + ")").getAst());
      assertThat(program.evalCancelable(input, ALLOCATION_LIMIT).eval().getVal().intValue())
          .as(expected.getKey())
          .isEqualTo(expected.getValue().longValue());
    }
  }

  private static final ResourceLimits ALLOCATION_LIMIT =
      ResourceLimits.newBuilder().allocatedBytesLimit(4_000_000).build();

  /** Asserts an abort that happened before, not after, an oversized value was allocated. */
  private static void assertAllocationAbort(
      Program program, Map<String, Object> input, String description) {
    var threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    var handle = program.evalCancelable(input, ALLOCATION_LIMIT);
    long before = threads.getCurrentThreadAllocatedBytes();
    assertThatThrownBy(handle::eval)
        .as(description)
        .isInstanceOfSatisfying(
            OperationAbortedException.class,
            e -> {
              assertThat(e.getReason())
                  .isEqualTo(OperationAbortedException.Reason.ALLOCATED_BYTES_LIMIT);
              assertThat(e.getObserved().getAsLong()).isGreaterThan(4_000_000);
            });
    assertThat(threads.getCurrentThreadAllocatedBytes() - before)
        .as(description)
        .isLessThan(8_000_000);
  }
}
