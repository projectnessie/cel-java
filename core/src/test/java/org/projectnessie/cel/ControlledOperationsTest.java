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
import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.projectnessie.cel.CEL.attributePattern;
import static org.projectnessie.cel.CEL.partialVars;
import static org.projectnessie.cel.EnvOption.declarations;
import static org.projectnessie.cel.EvalOption.OptDisableNativeEval;
import static org.projectnessie.cel.EvalOption.OptExhaustiveEval;
import static org.projectnessie.cel.EvalOption.OptPartialEval;
import static org.projectnessie.cel.EvalOption.OptTrackState;
import static org.projectnessie.cel.ProgramOption.evalOptions;
import static org.projectnessie.cel.ProgramOption.functions;
import static org.projectnessie.cel.checker.Decls.Int;
import static org.projectnessie.cel.checker.Decls.newFunction;
import static org.projectnessie.cel.checker.Decls.newOverload;
import static org.projectnessie.cel.common.types.IntT.intOf;

import com.google.api.expr.v1alpha1.Expr;
import com.google.api.expr.v1alpha1.SourceInfo;
import com.sun.management.ThreadMXBean;
import dev.cel.expr.conformance.proto3.TestAllTypes;
import java.lang.management.ManagementFactory;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.AbstractList;
import java.util.AbstractMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.projectnessie.cel.checker.Decls;
import org.projectnessie.cel.common.Source;
import org.projectnessie.cel.common.types.ListT;
import org.projectnessie.cel.common.types.MapT;
import org.projectnessie.cel.common.types.StringT;
import org.projectnessie.cel.common.types.UnknownT;
import org.projectnessie.cel.common.types.pb.DefaultTypeAdapter;
import org.projectnessie.cel.common.types.pb.ProtoTypeRegistry;
import org.projectnessie.cel.common.types.ref.TypeEnum;
import org.projectnessie.cel.common.types.ref.TypeRegistry;
import org.projectnessie.cel.common.types.ref.Val;
import org.projectnessie.cel.common.types.traits.Lister;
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

  @ParameterizedTest
  @CsvSource(
      delimiter = ';',
      quoteCharacter = '`',
      value = {
        "1                       ; 1 ; 1",
        "1 + 2 + 3               ; 5 ; 3",
        "'a'.size()              ; 2 ; 2",
        "[1, 2, 3]               ; 4 ; 2",
        "{'a': 1, 'b': [2]}      ; 6 ; 3",
        "google.protobuf.Int64Value{value: 1} ; 2 ; 2",
        "{'a': 1}.a              ; 4 ; 3",
        // The range, the accumulator, the condition, the step, and the result with their operands.
        "[1].exists(x, x == 2)   ; 13 ; 4"
      })
  void structuralLimitsCountEveryNode(String expression, long nodes, int depth) {
    var env = Env.newEnv();
    env.parseCancelable(expression, ResourceLimits.newBuilder().astNodeLimit(nodes).build())
        .execute();
    env.parseCancelable(expression, ResourceLimits.newBuilder().astDepthLimit(depth).build())
        .execute();

    for (var limits :
        List.of(
            ResourceLimits.newBuilder().astNodeLimit(nodes - 1),
            ResourceLimits.newBuilder().astDepthLimit(depth - 1))) {
      assertThatThrownBy(() -> env.parseCancelable(expression, limits.build()).execute())
          .isInstanceOf(OperationAbortedException.class);
    }
  }

  @Test
  void metadataLimitCountsPositionsReferencesTypesAndMacroCalls() {
    var env = Env.newEnv(declarations(Decls.newVar("i", Int)));
    var checked = env.compile("i + 1 == 2").getAst();
    var argument = Expr.newBuilder().setIdentExpr(Expr.Ident.newBuilder().setName("i"));
    var macroCall =
        Expr.newBuilder()
            .setCallExpr(
                Expr.Call.newBuilder()
                    .setTarget(argument)
                    .setFunction("macro")
                    .addArgs(argument)
                    .addArgs(
                        Expr.newBuilder()
                            .setListExpr(Expr.CreateList.newBuilder().addElements(argument))))
            .build();
    var info = checked.getSourceInfo().toBuilder().putMacroCalls(1, macroCall).build();
    var ast =
        new Ast(checked.getExpr(), info, checked.getSource(), checked.refMap, checked.typeMap);
    // The macro call has one entry and five expressions.
    long entries =
        info.getPositionsCount()
            + info.getLineOffsetsCount()
            + 1
            + 5
            + checked.refMap.size()
            + checked.typeMap.size();
    env.programCancelable(ast, ResourceLimits.newBuilder().astMetadataEntryLimit(entries).build())
        .execute();

    var limits = ResourceLimits.newBuilder().astMetadataEntryLimit(entries - 1).build();
    assertThatThrownBy(() -> env.programCancelable(ast, limits).execute())
        .isInstanceOfSatisfying(
            OperationAbortedException.class, e -> assertThat(e.getObserved()).hasValue(entries));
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

  @ParameterizedTest
  @ValueSource(ints = {1, 2, 3, 4, 5, 6})
  void hostFunctionsAreCheckedAfterEveryCall(int arity) {
    var overload =
        switch (arity) {
          case 1 -> Overload.unary("same_ints", a -> a);
          case 2 -> Overload.binary("same_ints", (a, b) -> a);
          case 3 -> Overload.ternary("same_ints", (a, b, c) -> a);
          case 4 -> Overload.quaternary("same_ints", (a, b, c, d) -> a);
          case 5 -> Overload.quinary("same_ints", (a, b, c, d, e) -> a);
          default -> Overload.function("same_ints", arguments -> arguments[0]);
        };
    var env =
        Env.newEnv(
            declarations(
                Decls.newVar("xs", Decls.newListType(Int)),
                newFunction(
                    "same", newOverload("same_ints", Collections.nCopies(arity, Int), Int))));
    var expression = "xs.all(x, same(x" + ", 1".repeat(arity - 1) + ") == x)";
    var program = env.program(env.compile(expression).getAst(), functions(overload));

    assertThat(polls(program, Map.of("xs", LongStream.range(0, 100).toArray())))
        .isGreaterThanOrEqualTo(100);
  }

  @Test
  void limitsKeepUnknownPatterns() {
    var env = Env.newEnv(declarations(Decls.newVar("xs", Decls.newListType(Int))));
    var program =
        env.program(env.compile("xs.exists(x, x == 3)").getAst(), evalOptions(OptPartialEval));
    var input = partialVars(Map.of("xs", List.of(3L)), attributePattern("xs"));
    var limits = ResourceLimits.newBuilder().elapsedTimeLimit(Duration.ofDays(1)).build();

    assertThat(program.evalCancelable(input, limits).eval().getVal()).isInstanceOf(UnknownT.class);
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
  void abortsInsideCustomListsAreNotErrors() {
    var innerEnv = Env.newEnv();
    var innerProgram = innerEnv.program(innerEnv.compile("1 + 1").getAst());
    var values = (ListT) ListT.newGenericArrayList(DefaultTypeAdapter.Instance, new Object[] {1L});
    Lister lazy =
        (Lister)
            Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {Lister.class},
                (proxy, method, arguments) -> {
                  if (Set.of("size", "nativeSize", "iterator").contains(method.getName())) {
                    var inner = innerProgram.evalCancelable(emptyMap());
                    inner.cancel();
                    inner.eval();
                  }
                  try {
                    return method.invoke(values, arguments);
                  } catch (InvocationTargetException e) {
                    throw e.getCause();
                  }
                });
    var env =
        Env.newEnv(
            StringsLib.strings(), declarations(Decls.newVar("xs", Decls.newListType(Decls.Dyn))));
    for (String expression :
        List.of("xs.size() == 1", "xs.size() == 1 || true", "xs.join() == '' || true")) {
      for (var options : List.of(evalOptions(), evalOptions(OptDisableNativeEval))) {
        var program = env.program(env.compile(expression).getAst(), options);
        assertThatThrownBy(() -> program.eval(Map.of("xs", lazy)), "%s", expression)
            .isInstanceOf(OperationAbortedException.class);
      }
    }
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
  void loopsCheckpointEveryIteration() {
    int size = 64 * 100;
    long[] xs = LongStream.range(0, size).toArray();
    Map<String, Object> input = new HashMap<>();
    input.put("xs", xs);
    input.put("ys", xs.clone());
    input.put("unsigned", xs);
    input.put("doubles", LongStream.range(0, size).asDoubleStream().toArray());
    input.put("names", LongStream.range(0, size).mapToObj(i -> "n" + i).toArray(String[]::new));
    input.put("boxed", LongStream.range(0, size).boxed().toArray());
    input.put("collection", new ArrayDeque<>(LongStream.range(0, size).boxed().toList()));
    for (String map : List.of("m", "n")) {
      input.put(
          map, LongStream.range(0, size).boxed().collect(Collectors.toMap(i -> "n" + i, i -> i)));
    }

    // A controller polls its clock once per 64 checkpoints. The mapped folds traverse the source
    // twice (map, then predicate); most other expressions traverse it once. The exact and general
    // registries reach different native loops, so both are checked.
    int once = size / 64 - 1;
    Map<String, Integer> minimumPolls =
        Map.ofEntries(
            entry("xs.map(x, x + 1).all(y, y > 0)", 2 * size / 64 - 2),
            entry("xs.map(x, x + 1).exists_one(y, y == 1)", 2 * size / 64 - 2),
            entry("xs.exists(x, x == -1)", once),
            entry("unsigned.exists(x, x == 7000u)", once),
            entry("doubles.exists(x, x == -1.0)", once),
            entry("names.exists(x, x == 'missing')", once),
            entry("boxed.exists(x, x == -1)", once),
            entry("collection.exists(x, x == -1)", once),
            entry("m.exists(k, k == 'missing')", once),
            entry("'missing' in names", once),
            entry("xs == ys", once),
            entry("m == n", once),
            entry("xs + xs == ys + ys", 2 * size / 64 - 2),
            entry("size(xs.transformMap(i, x, x)) == 6400", once),
            // The time for a regular expression can be long, so it is checked immediately.
            entry("names.all(x, x.matches('n.*'))", size));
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
                      Decls.newVar("unsigned", Decls.newListType(Decls.Uint)),
                      Decls.newVar("doubles", Decls.newListType(Decls.Double)),
                      Decls.newVar("names", Decls.newListType(Decls.String)),
                      Decls.newVar("boxed", Decls.newListType(Int)),
                      Decls.newVar("collection", Decls.newListType(Int)),
                      Decls.newVar("m", Decls.newMapType(Decls.String, Int)),
                      Decls.newVar("n", Decls.newMapType(Decls.String, Int)))));
      minimumPolls.forEach(
          (expression, minimum) -> {
            var program = env.program(env.compile(expression).getAst());
            assertThat(polls(program, input)).as(expression).isGreaterThanOrEqualTo(minimum);
          });
    }
  }

  /** Returns how often a successful evaluation looked at the clock. */
  private static long polls(Program program, Map<String, Object> input) {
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
      assertThat(program.eval(input).getVal().type().typeEnum()).isEqualTo(TypeEnum.Bool);
    }
    return polls.get();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "bad_list[0] == 1",
        "bad_list[i] == 1",
        "size(bad_list) == 1",
        "i in bad_list",
        "bad_list == xs",
        "xs != bad_list",
        "bad_list.exists(x, x == 1)",
        "bad_list.map(x, x + 1)[0] == 1",
        "size(bad_list.filter(x, x > 1)) == 1",
        "(bad_list + xs)[0] == 1",
        "(xs + bad_list)[i] == 1",
        "size(xs + bad_list) == 1",
        "i in xs + bad_list",
        "xs + xs == xs + bad_list",
        "(bad_lists + lists)[0] == xs",
        "(lists + bad_lists)[2] == xs",
        "(xs + xs)[bad_int] == 1",
        "bad_map['a'] == 1",
        "bad_map[s] == 1",
        "bad_map.a == 1",
        "has(bad_map.a)",
        "'a' in bad_map",
        "s in bad_map",
        "size(bad_map) == 1",
        "bad_map == m",
        "m != bad_map",
        "bad_map.exists(k, k == 'a')",
        "bad_int + 1 == 1",
        "bad_int == 1",
        "[bad_int][0] == 1",
        "xs[bad_int] == 1",
        "bad_int in xs",
        "xs.all(x, x == bad_int)",
        "xs.exists_one(x, x == bad_int)",
        "xs.map(x, x + 1).exists_one(y, y == bad_int)",
        "m[bad_string] == 1",
        "bad_string in m",
        "bad_string.startsWith('a')",
        "bad_string.matches('a')",
        "m.exists(k, k == bad_string)",
        "m.exists_one(k, k == bad_string)"
      })
  void abortsOfHostValuesAreNotAbsorbedAsErrors(String expression) {
    var aborted =
        new OperationAbortedException(
            OperationAbortedException.Reason.EXPLICIT_CANCELLATION,
            OperationAbortedException.Phase.EVALUATE);
    var badList =
        new AbstractList<>() {
          @Override
          public Object get(int index) {
            throw aborted;
          }

          @Override
          public int size() {
            throw aborted;
          }
        };
    var badMap =
        new AbstractMap<String, Object>() {
          @Override
          public Set<Entry<String, Object>> entrySet() {
            throw aborted;
          }
        };
    Map<String, Object> values =
        Map.of(
            "bad_list",
            badList,
            "bad_lists",
            badList,
            "lists",
            List.of(List.of(1L)),
            "bad_map",
            badMap,
            "xs",
            new long[] {1, 2},
            "m",
            Map.of("a", 1L, "b", 2L),
            "i",
            0L,
            "s",
            "a");
    // The value aborts when it is read, or the activation when it resolves the variable.
    ActivationFunction reading =
        name -> {
          if (name.equals("bad_int") || name.equals("bad_string")) {
            throw aborted;
          }
          return values.getOrDefault(name, ActivationFunction.ABSENT);
        };
    ActivationFunction resolving =
        name -> {
          if (name.startsWith("bad_")) {
            throw aborted;
          }
          return values.getOrDefault(name, ActivationFunction.ABSENT);
        };
    for (TypeRegistry registry :
        List.of(ProtoTypeRegistry.newExactAggregateRegistry(), ProtoTypeRegistry.newRegistry())) {
      var env =
          Env.newCustomEnv(
              registry,
              List.of(
                  Library.StdLib(),
                  declarations(
                      Decls.newVar("bad_list", Decls.newListType(Int)),
                      Decls.newVar("bad_lists", Decls.newListType(Decls.newListType(Int))),
                      Decls.newVar("lists", Decls.newListType(Decls.newListType(Int))),
                      Decls.newVar("bad_map", Decls.newMapType(Decls.String, Int)),
                      Decls.newVar("bad_int", Int),
                      Decls.newVar("bad_string", Decls.String),
                      Decls.newVar("xs", Decls.newListType(Int)),
                      Decls.newVar("m", Decls.newMapType(Decls.String, Int)),
                      Decls.newVar("i", Int),
                      Decls.newVar("s", Decls.String))));
      var ast = env.compile(expression + " || true").getAst();
      for (var options :
          List.of(
              evalOptions(),
              evalOptions(OptDisableNativeEval),
              evalOptions(OptTrackState),
              evalOptions(OptExhaustiveEval))) {
        var program = env.program(ast, options);
        assertThatThrownBy(() -> program.eval(reading)).isSameAs(aborted);
        assertThatThrownBy(() -> program.eval(resolving)).isSameAs(aborted);
      }
    }
  }

  @Test
  void adaptingHostMapsCheckpointsEveryEntry() {
    int size = 64 * 10;
    Map<Long, Long> host = new HashMap<>();
    for (long i = 0; i < size; i++) {
      host.put(i, i);
    }
    TypeRegistry registry = ProtoTypeRegistry.newRegistry();
    List<Supplier<Val>> adaptations =
        List.of(
            () -> MapT.newMaybeWrappedMap(registry, host),
            () -> MapT.newCheckedMap(registry, registry, host));
    for (Supplier<Val> adaptation : adaptations) {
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
        assertThat(adaptation.get().type().typeEnum()).isEqualTo(TypeEnum.Map);
      }
      assertThat(polls.get()).isGreaterThanOrEqualTo(size / 64);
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
            "has({'a': y}.a) || true",
            "(x > 0 ? {'a': y} : {'a': x}).a > 0 || true",
            "(x > 0 ? y : 0) == 1 || true",
            "(x > 0 ? string(y) : '') == '1' || true",
            "(x > 0 ? double(y) : 0.0) == 1.0 || true",
            "(x > 0 ? uint(y) : 0u) == 1u || true")) {
      var ast = env.compile(expression).getAst();
      for (var options :
          List.of(
              evalOptions(), evalOptions(OptDisableNativeEval), evalOptions(OptExhaustiveEval))) {
        var program = env.program(ast, options);
        assertThatThrownBy(() -> program.eval(activation))
            .as(expression)
            .isInstanceOf(OperationAbortedException.class);
      }
    }
  }

  @Test
  void messageEqualityCheckpointsEveryElement() {
    int size = 64 * 10;
    var message = TestAllTypes.newBuilder();
    for (int i = 0; i < size; i++) {
      message.addRepeatedInt64(i).putMapStringBool("k" + i, true).addRepeatedNestedMessageBuilder();
    }
    var registry = ProtoTypeRegistry.newRegistry(TestAllTypes.getDefaultInstance());
    Val left = registry.nativeToValue(message.build());
    Val right = registry.nativeToValue(message.build());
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
      assertThat(left.equal(right).booleanValue()).isTrue();
    }
    assertThat(polls.get()).isGreaterThanOrEqualTo(3 * size / 64);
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
            "(s + s).split('').map(x, s + s)",
            "s.replace('', s.substring(0, 100)).split('')",
            "s.replace('', s.substring(0, 100)).split('', 1000000)",
            "s.replace('x', 'x,,,').replace('', ',x').split(',').map(x, s + s)")) {
      var program = env.program(env.compile("size(" + expression + ") > 0").getAst());
      assertAllocationAbort(program, input, expression);
    }
  }

  @Test
  void allocationLimitStopsConversionsOfLargeValues() {
    int size = 3_000_000;
    Map<Long, Long> entries = new HashMap<>();
    for (long i = 0; i < 20_000; i++) {
      entries.put(i, i);
    }
    var message = TestAllTypes.newBuilder().putAllMapInt64Int64(entries).build();
    Map<String, Object> input = new HashMap<>();
    input.put("s", "x".repeat(2_000_000));
    input.put("word", "x".repeat(300_000));
    input.put("b", new byte[2_000_000]);
    input.put("xs", new int[size]);
    input.put("us", new long[size]);
    input.put("collection", Collections.unmodifiableCollection(Arrays.asList(new Long[size])));
    input.put("m", entries);
    input.put("msg", message);
    input.put("same", message.toBuilder().build());
    String type = TestAllTypes.getDescriptor().getFullName();
    List<EnvOption> declarations =
        List.of(
            declarations(
                Decls.newVar("s", Decls.String),
                Decls.newVar("word", Decls.String),
                Decls.newVar("b", Decls.Bytes),
                Decls.newVar("xs", Decls.newListType(Int)),
                Decls.newVar("us", Decls.newListType(Decls.Uint)),
                Decls.newVar("collection", Decls.newListType(Int)),
                Decls.newVar("m", Decls.newMapType(Int, Int)),
                Decls.newVar("msg", Decls.newObjectType(type)),
                Decls.newVar("same", Decls.newObjectType(type))));
    String conversions = "[1, 2, 3, 4, 5, 6, 7, 8, 9, 10].all(i, %s)";
    for (var registry :
        List.of(
            ProtoTypeRegistry.newRegistry(TestAllTypes.getDefaultInstance()),
            ProtoTypeRegistry.newExactAggregateRegistry(TestAllTypes.getDefaultInstance()))) {
      List<EnvOption> options = new ArrayList<>(declarations);
      options.add(Library.StdLib());
      var env = Env.newCustomEnv(registry, options);
      for (String expression :
          List.of(
              String.format(conversions, "size(bytes(s)) > 0"),
              String.format(conversions, "size(string(b)) > 0"),
              String.format(conversions, "int(word) == 1 || true"),
              "xs.map(x, x + 1).exists(y, y == 0)",
              "xs.map(x, string(x)).exists(y, y == '')",
              "7 in collection",
              String.format(conversions, "size(dyn(m)) > 0"),
              String.format(conversions, type + "{map_int64_int64: m} == msg"),
              String.format(conversions, "msg == same"),
              String.format(conversions, "msg.map_int64_int64 == same.map_int64_int64"))) {
        var ast = env.compile(expression);
        assertThat(ast.hasIssues()).as(expression).isFalse();
        for (var planning : List.of(evalOptions(), evalOptions(OptDisableNativeEval))) {
          assertAllocationAbort(env.program(ast.getAst(), planning), input, expression);
        }
      }
    }
    var exact = new ArrayList<>(declarations);
    exact.add(Library.StdLib());
    var env = Env.newCustomEnv(ProtoTypeRegistry.newExactAggregateRegistry(), exact);
    for (String expression : List.of("7u in us", "us == us")) {
      assertAllocationAbort(
          env.program(env.compile(expression).getAst(), evalOptions(OptDisableNativeEval)),
          input,
          expression);
    }
  }

  @Test
  void allocationChecksDoNotAbortWorkWithoutAllocations() {
    Map<String, Object> input =
        Map.of("s", "x".repeat(5_000_000), "flags", Collections.nCopies(5_000_000, false));
    var env =
        Env.newEnv(
            StringsLib.strings(),
            declarations(
                Decls.newVar("s", Decls.String),
                Decls.newVar("flags", Decls.newListType(Decls.Bool))));
    for (String expression :
        List.of(
            "s + '' == s",
            "'' + s == s",
            "s.replace('zz', 'longer') == s",
            "s.split('zz') == [s]",
            // The capacity of the result does not depend on the elements that are dropped.
            "flags.filter(x, x) == []")) {
      for (var options : List.of(evalOptions(), evalOptions(OptDisableNativeEval))) {
        var program = env.program(env.compile(expression).getAst(), options);
        assertThat(program.evalCancelable(input, ALLOCATION_LIMIT).eval().getVal().booleanValue())
            .as(expression)
            .isTrue();
      }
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
                "'abc'.replace('', s + s, 9)", 40_003,
                "'abc'.replace('', s + s, 2)", 20_003,
                "'\uD83D\uDE00'.replace('', s + s)", 20_001,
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

  @Test
  void allocationLimitStopsTheCopyOfAStringResult() {
    var threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    var value = StringT.stringOf("x".repeat(10_000_000));
    var adapter = Env.newEnv().getTypeAdapter();
    var controller = new OperationController(ALLOCATION_LIMIT);
    controller.begin(OperationAbortedException.Phase.RESULT_CONVERSION);
    long before = threads.getCurrentThreadAllocatedBytes();
    try (var ignored = OperationScope.install(controller)) {
      assertThatThrownBy(() -> adapter.valueToNative(value, byte[].class))
          .isInstanceOfSatisfying(
              OperationAbortedException.class,
              e ->
                  assertThat(e.getPhase())
                      .isEqualTo(OperationAbortedException.Phase.RESULT_CONVERSION));
    }
    assertThat(threads.getCurrentThreadAllocatedBytes() - before).isLessThan(4_000_000);
  }

  @Test
  void theOperationReadsTheSourceText() {
    var threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    var env = Env.newEnv();
    // Reading this text records the offset of each line, which takes more than 1 MB.
    var text = "1" + "\n".repeat(90_000);
    long before = threads.getCurrentThreadAllocatedBytes();
    var parse = env.parseCancelable(text);
    var compile = env.compileCancelable(text);
    assertThat(threads.getCurrentThreadAllocatedBytes() - before).isLessThan(100_000);

    assertThat(parse.execute().hasIssues()).isFalse();
    assertThat(compile.execute().hasIssues()).isFalse();
    assertThat(threads.getCurrentThreadAllocatedBytes() - before).isGreaterThan(1_000_000);
  }

  private static final ResourceLimits ALLOCATION_LIMIT =
      ResourceLimits.newBuilder().allocatedBytesLimit(4_000_000).build();

  /** Asserts an abort that happened before, not after, an oversized value was allocated. */
  private static void assertAllocationAbort(
      Program program, Map<String, Object> input, String description) {
    var threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    var handle = program.evalCancelable(input, ALLOCATION_LIMIT);
    long before = threads.getCurrentThreadAllocatedBytes();
    assertThatThrownBy(handle::eval, "%s", description)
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
