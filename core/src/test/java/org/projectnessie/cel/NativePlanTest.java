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

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.projectnessie.cel.CEL.attributePattern;
import static org.projectnessie.cel.CEL.partialVars;
import static org.projectnessie.cel.Env.newCustomEnv;
import static org.projectnessie.cel.Env.newEnv;
import static org.projectnessie.cel.EnvOption.customTypeAdapter;
import static org.projectnessie.cel.EnvOption.customTypeProvider;
import static org.projectnessie.cel.EnvOption.declarations;
import static org.projectnessie.cel.EnvOption.types;
import static org.projectnessie.cel.EvalOption.OptDisableNativeEval;
import static org.projectnessie.cel.EvalOption.OptExhaustiveEval;
import static org.projectnessie.cel.EvalOption.OptOptimize;
import static org.projectnessie.cel.EvalOption.OptPartialEval;
import static org.projectnessie.cel.EvalOption.OptTrackState;
import static org.projectnessie.cel.ProgramOption.customDecorator;
import static org.projectnessie.cel.ProgramOption.evalOptions;
import static org.projectnessie.cel.ProgramOption.functions;
import static org.projectnessie.cel.ProgramOption.globals;
import static org.projectnessie.cel.common.types.BoolT.False;
import static org.projectnessie.cel.common.types.BoolT.True;
import static org.projectnessie.cel.common.types.DoubleT.doubleOf;
import static org.projectnessie.cel.common.types.Err.newErr;
import static org.projectnessie.cel.common.types.IntT.intOf;
import static org.projectnessie.cel.common.types.StringT.stringOf;
import static org.projectnessie.cel.common.types.UintT.uintOf;
import static org.projectnessie.cel.common.types.UnknownT.unknownOf;
import static org.projectnessie.cel.extension.OptionalLib.optionals;

import com.google.api.expr.v1alpha1.Constant;
import com.google.api.expr.v1alpha1.Type;
import com.google.protobuf.DynamicMessage;
import dev.cel.expr.conformance.proto3.TestAllTypes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.projectnessie.cel.Env.AstIssuesTuple;
import org.projectnessie.cel.checker.Decls;
import org.projectnessie.cel.common.ULong;
import org.projectnessie.cel.common.operators.Operator;
import org.projectnessie.cel.common.types.Err;
import org.projectnessie.cel.common.types.IntT;
import org.projectnessie.cel.common.types.Overloads;
import org.projectnessie.cel.common.types.UnknownT;
import org.projectnessie.cel.common.types.pb.DefaultTypeAdapter;
import org.projectnessie.cel.common.types.pb.ProtoTypeRegistry;
import org.projectnessie.cel.common.types.ref.StandardScalarFieldProvider;
import org.projectnessie.cel.common.types.ref.StandardScalarTypeAdapter;
import org.projectnessie.cel.common.types.ref.TypeAdapter;
import org.projectnessie.cel.common.types.ref.TypeRegistry;
import org.projectnessie.cel.common.types.ref.Val;
import org.projectnessie.cel.common.types.traits.Adder;
import org.projectnessie.cel.common.types.traits.Trait;
import org.projectnessie.cel.interpreter.ActivationFunction;
import org.projectnessie.cel.interpreter.Interpretable;
import org.projectnessie.cel.interpreter.PlanShapes;
import org.projectnessie.cel.interpreter.functions.Overload;

class NativePlanTest {
  private final Env env =
      newEnv(
          declarations(
              Decls.newVar("x", Decls.Int),
              Decls.newVar("y", Decls.Int),
              Decls.newVar("d", Decls.Double),
              Decls.newVar("e", Decls.Double),
              Decls.newVar("b", Decls.Bool),
              Decls.newVar("c", Decls.Bool),
              Decls.newVar("s", Decls.String),
              Decls.newVar("n", Decls.Null),
              Decls.newVar("attrs", Decls.newMapType(Decls.String, Decls.Int)),
              Decls.newVar("other", Decls.newMapType(Decls.String, Decls.Int)),
              Decls.newVar("t", Decls.Timestamp),
              Decls.newVar("xs", Decls.newListType(Decls.Dyn)),
              Decls.newVar("names", Decls.newMapType(Decls.Int, Decls.String)),
              Decls.newVar("ua", Decls.Uint),
              Decls.newVar("ub", Decls.Uint),
              Decls.newVar("labels", Decls.newMapType(Decls.String, Decls.String)),
              Decls.newVar("numbers", Decls.newListType(Decls.Int)),
              Decls.newVar("doubles", Decls.newListType(Decls.Double)),
              Decls.newVar("words", Decls.newListType(Decls.String)),
              Decls.newVar("flags", Decls.newListType(Decls.Bool)),
              Decls.newVar("key", Decls.String),
              Decls.newVar("target", Decls.Int),
              Decls.newVar("wordTarget", Decls.String)));

  @Test
  void builtInAdaptersDeclareStandardScalarSemantics() {
    assertThat(DefaultTypeAdapter.Instance).isInstanceOf(StandardScalarTypeAdapter.class);
    assertThat(ProtoTypeRegistry.newRegistry()).isInstanceOf(StandardScalarTypeAdapter.class);
    assertThat(ProtoTypeRegistry.newRegistry()).isInstanceOf(StandardScalarFieldProvider.class);
  }

  static Stream<Evaluation> supportedScalarEvaluations() {
    return Stream.of(
        new Evaluation("x", Map.of("x", 41L)),
        new Evaluation("x", Map.of("x", "not an int")),
        new Evaluation("x + 1", Map.of("x", intOf(41L))),
        new Evaluation("d + 1.0", Map.of("d", doubleOf(41.5d))),
        new Evaluation("b && true", Map.of("b", True)),
        new Evaluation("s + '!'", Map.of("s", stringOf("hello"))),
        new Evaluation("s", Map.of("s", stringOf(null))),
        new Evaluation("b ? s : 'unused'", Map.of("b", true, "s", stringOf(null))),
        new Evaluation("s + ' suffix'", Map.of("s", stringOf(null))),
        new Evaluation("'prefix ' + s", Map.of("s", stringOf(null))),
        new Evaluation("x + 1", Map.of("x", 41L)),
        new Evaluation("(x + 1) * (y - 2) / 3 % 5", Map.of("x", 8L, "y", 7L)),
        new Evaluation("-(x + 1)", Map.of("x", 41L)),
        new Evaluation("d / 3.0 + 0.5", Map.of("d", -0.0d)),
        new Evaluation("s + ' world' + '!'", Map.of("s", "hello")),
        new Evaluation("b && x < y", Map.of("b", false, "x", 1L, "y", 2L)),
        new Evaluation("b || x >= y", Map.of("b", true, "x", 1L, "y", 2L)),
        new Evaluation("!(x == y)", Map.of("x", 1L, "y", 2L)),
        new Evaluation("b ? x + 1 : y + 2", Map.of("b", true, "x", 1L, "y", 9L)),
        new Evaluation("d == -0.0", Map.of("d", 0.0d)),
        new Evaluation("d != d", Map.of("d", Double.NaN)),
        new Evaluation("b ? x / y : x + y", Map.of("b", true, "x", 1L, "y", 0L)),
        new Evaluation("b ? x : y", Map.of("b", "not a bool", "x", 1L, "y", 2L)),
        new Evaluation("x / y", Map.of("x", 1L, "y", 0L)),
        new Evaluation("x + 1", Map.of("x", Long.MAX_VALUE)),
        new Evaluation("x + 1", Map.of("x", "not an int")),
        new Evaluation("x + 1", Map.of("x", IntT.IntType)),
        new Evaluation("x", Map.of()));
  }

  @ParameterizedTest(name = "{index}: {0}")
  @MethodSource("supportedScalarEvaluations")
  void evaluatesSupportedScalarTreesLikeTheExistingInterpreter(Evaluation evaluation) {
    assertExpression(evaluation.expression(), evaluation.input());
  }

  @ParameterizedTest(name = "{index}: {0}")
  @ValueSource(strings = {"s == 'value'", "s < 'value'"})
  void nullBackedStringOperationsUseTheCurrentCompatibilityPath(String expression) {
    Programs programs = programs(expression);
    Object input = Map.of("s", stringOf(null));

    Throwable nativeFailure = catchThrowable(() -> programs.nativeProgram.eval(input));
    Throwable interpreterFailure = catchThrowable(() -> programs.interpreterProgram.eval(input));

    assertThat(nativeFailure).isNotNull();
    assertThat(interpreterFailure).isNotNull();
    assertThat(nativeFailure.getClass()).isEqualTo(interpreterFailure.getClass());
    assertThat(nativeFailure.getMessage()).isEqualTo(interpreterFailure.getMessage());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "(b ? s == 'value' : false) || true",
        "(b ? false : s == 'value') || true",
        "(s == 'value' ? true : false) || true",
        "b ? s == 'value' : false",
        "b ? false : s == 'value'",
        "s == 'value' ? true : false"
      })
  void conditionalComparisonExceptionsBecomeCelErrors(String expression) {
    for (boolean condition : new boolean[] {true, false}) {
      assertExpression(expression, Map.of("b", condition, "s", stringOf(null)));
    }
  }

  static Stream<Type> conditionalResultTypes() {
    return Stream.of(Decls.Bool, Decls.Int, Decls.Uint, Decls.Double, Decls.String, Decls.Null);
  }

  @ParameterizedTest
  @MethodSource("conditionalResultTypes")
  void conditionalEvaluationExceptionsBecomeCelErrors(Type type) {
    Env conditionalEnv =
        newEnv(declarations(Decls.newVar("condition", Decls.Bool), Decls.newVar("value", type)));
    Ast ast = compile(conditionalEnv, "condition ? value : value");
    for (boolean condition : new boolean[] {true, false}) {
      for (String failingName : List.of("condition", "value")) {
        AtomicInteger nativeFailures = new AtomicInteger();
        AtomicInteger establishedFailures = new AtomicInteger();
        Val expected =
            conditionalEnv
                .program(ast, evalOptions(OptDisableNativeEval))
                .eval(throwingConditionalActivation(condition, failingName, establishedFailures))
                .getVal();
        for (ProgramOption[] options : new ProgramOption[][] {{}, {evalOptions(OptOptimize)}}) {
          nativeFailures.set(0);
          Val actual =
              conditionalEnv
                  .program(ast, options)
                  .eval(throwingConditionalActivation(condition, failingName, nativeFailures))
                  .getVal();
          assertThat(actual).isInstanceOf(Err.class);
          assertEquivalent(actual, expected);
          assertThat(nativeFailures).hasValue(1);
        }
        assertThat(establishedFailures).hasValue(1);
      }
    }
  }

  private static ActivationFunction throwingConditionalActivation(
      boolean condition, String failingName, AtomicInteger failures) {
    return name -> {
      if (name.equals(failingName)) {
        failures.incrementAndGet();
        throw new IllegalArgumentException("conditional evaluation failed");
      }
      return name.equals("condition") ? condition : ActivationFunction.ABSENT;
    };
  }

  @Test
  void bindingErrorsCanBeAbsorbedByLogicalOr() {
    Ast ast = compile("b || true");
    Supplier<Boolean> binding =
        () -> {
          throw new Err.ErrException("binding failed");
        };
    Map<String, Object> input = Map.of("b", binding);
    for (EvalOption[] options :
        new EvalOption[][] {
          {}, {OptOptimize}, {OptDisableNativeEval}, {OptOptimize, OptDisableNativeEval}
        }) {
      assertThat(env.program(ast, evalOptions(options)).eval(input).getVal()).isSameAs(True);
    }
    assertThat(env.program(compile("b")).eval(input).getVal()).hasToString("binding failed");
  }

  @Test
  void preservesNullAndAbsentAsDifferentActivationStates() {
    Map<String, Object> presentNull = new java.util.HashMap<>();
    presentNull.put("n", null);

    Programs programs = programs("n == null");
    assertEquivalent(
        programs.nativeProgram.eval(presentNull).getVal(),
        programs.interpreterProgram.eval(presentNull).getVal());
    assertEquivalent(
        programs.nativeProgram.eval(Map.of()).getVal(),
        programs.interpreterProgram.eval(Map.of()).getVal());
  }

  static Stream<Evaluation> checkedMapSelectorEvaluations() {
    Val adaptedMap = DefaultTypeAdapter.Instance.nativeToValue(Map.of("answer", 50_021L));
    Map<String, Object> presentNull = new java.util.HashMap<>();
    presentNull.put("answer", null);
    Map<String, Object> presentNullString = new java.util.HashMap<>();
    presentNullString.put("name", stringOf(null));
    return Stream.of(
        new Evaluation("attrs.answer", Map.of("attrs", Map.of("answer", 50_021L))),
        new Evaluation(
            "attrs.answer == target",
            Map.of("attrs", Map.of("answer", 50_021L), "target", 50_021L)),
        new Evaluation("labels.name == 'cel'", Map.of("labels", Map.of("name", "cel"))),
        new Evaluation("attrs.missing", Map.of("attrs", Map.of())),
        new Evaluation("attrs.answer", Map.of("attrs", Map.of("answer", "wrong"))),
        new Evaluation("attrs.answer", Map.of("attrs", newErr("map error"))),
        new Evaluation("attrs.answer", Map.of("attrs", unknownOf(87L))),
        new Evaluation("attrs.answer", Map.of("attrs", "wrong container")),
        new Evaluation("attrs.answer", Map.of()),
        new Evaluation("attrs.answer == 50021", Map.of("attrs", adaptedMap)),
        new Evaluation("attrs.answer", Map.of("attrs", presentNull)),
        new Evaluation("labels.name", Map.of("labels", presentNullString)));
  }

  @ParameterizedTest(name = "{index}: {0}")
  @MethodSource("checkedMapSelectorEvaluations")
  void evaluatesCheckedMapSelectorsWithoutTerminalValueAdaptation(Evaluation evaluation) {
    assertExpression(evaluation.expression(), evaluation.input());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "attrs.answer == target",
        "b ? attrs.answer == target : false",
        "b ? attrs.answer : numbers[0]"
      })
  void mapSelectorsMatchQualifierPatternsOnlyWithPartialEval(String expression) {
    Ast ast = compile(expression);
    Object input =
        partialVars(
            Map.of("attrs", Map.of("answer", 1L), "target", 1L, "b", true, "numbers", List.of(0L)),
            attributePattern("attrs").qualString("answer"));

    Val expected = env.program(ast, evalOptions(OptDisableNativeEval)).eval(input).getVal();
    for (EvalOption[] options : new EvalOption[][] {{}, {OptOptimize}, {OptTrackState}}) {
      assertEquivalent(env.program(ast, evalOptions(options)).eval(input).getVal(), expected);
    }
    Val partial = env.program(ast, evalOptions(OptPartialEval)).eval(input).getVal();
    assertThat(partial).isInstanceOf(UnknownT.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"answer", "other"})
  void constantMapIndexUsesTheConfiguredAttributePath(String key) {
    Ast ast = compile("attrs['answer'] == target");
    Object input =
        partialVars(
            Map.of("attrs", Map.of("answer", 1L), "target", 1L),
            attributePattern("attrs").qualString(key));

    Prog nativeProgram = (Prog) env.program(ast);
    assertIntegratedPlan(nativeProgram, "attrs['answer'] == target");
    Val expected = env.program(ast, evalOptions(OptDisableNativeEval)).eval(input).getVal();
    assertEquivalent(nativeProgram.eval(input).getVal(), expected);
  }

  @Test
  void dynamicMapKeysRemainOnTheCurrentEvaluator() {
    Ast ast = compile("attrs[key]");
    Prog program = (Prog) env.program(ast);

    assertCurrentPlan(program);
    assertThat(program.eval(Map.of("attrs", Map.of("answer", 50_021L), "key", "answer")).getVal())
        .isEqualTo(intOf(50_021L));
  }

  @TestFactory
  Stream<DynamicTest> evaluatesGeneratedDynamicAndWrappedProtobufStringSelectors()
      throws Exception {
    String messageType = TestAllTypes.getDescriptor().getFullName();
    Env protoEnv =
        newEnv(
            types(TestAllTypes.getDefaultInstance()),
            declarations(
                Decls.newVar("msg", Decls.newObjectType(messageType)),
                Decls.newVar("target", Decls.Int)));
    TestAllTypes message =
        TestAllTypes.newBuilder().setSingleInt64(50_021L).setSingleString("cel").build();
    DynamicMessage dynamic =
        DynamicMessage.parseFrom(TestAllTypes.getDescriptor(), message.toByteString());
    Val wrapped = protoEnv.getTypeAdapter().nativeToValue(message);

    Map<String, Object> presentNull = new java.util.HashMap<>();
    presentNull.put("msg", null);

    return Stream.of(
        dynamicTest(
            "generated message equality",
            () -> assertExpression(protoEnv, "msg.single_string == 'cel'", Map.of("msg", message))),
        dynamicTest(
            "dynamic message",
            () -> assertExpression(protoEnv, "msg.single_string", Map.of("msg", dynamic))),
        dynamicTest(
            "wrapped message",
            () -> assertExpression(protoEnv, "msg.single_string", Map.of("msg", wrapped))),
        dynamicTest(
            "default message",
            () ->
                assertExpression(
                    protoEnv,
                    "msg.single_string",
                    Map.of("msg", TestAllTypes.getDefaultInstance()))),
        dynamicTest(
            "wrong runtime object",
            () -> assertExpression(protoEnv, "msg.single_string", Map.of("msg", "wrong object"))),
        dynamicTest(
            "message error",
            () ->
                assertExpression(
                    protoEnv, "msg.single_string", Map.of("msg", newErr("message error")))),
        dynamicTest(
            "message unknown",
            () -> assertExpression(protoEnv, "msg.single_string", Map.of("msg", unknownOf(91L)))),
        dynamicTest(
            "absent message", () -> assertExpression(protoEnv, "msg.single_string", Map.of())),
        dynamicTest(
            "present null message",
            () -> assertExpression(protoEnv, "msg.single_string", presentNull)));
  }

  @Test
  void evaluatesGeneratedAndDynamicProtobufPrimitiveSelectors() throws Exception {
    String messageType = TestAllTypes.getDescriptor().getFullName();
    Env protoEnv =
        newEnv(
            types(TestAllTypes.getDefaultInstance()),
            declarations(
                Decls.newVar("msg", Decls.newObjectType(messageType)),
                Decls.newVar("target", Decls.Int)));
    TestAllTypes generated =
        TestAllTypes.newBuilder()
            .setSingleBool(true)
            .setSingleInt64(50_021L)
            .setSingleDouble(-0.0d)
            .build();
    DynamicMessage dynamic =
        DynamicMessage.parseFrom(TestAllTypes.getDescriptor(), generated.toByteString());

    for (Object message : List.of(generated, dynamic)) {
      assertExpression(protoEnv, "msg.single_bool", Map.of("msg", message));
      assertExpression(
          protoEnv, "msg.single_int64 == target", Map.of("msg", message, "target", 50_021L));
      assertExpression(protoEnv, "msg.single_double == -0.0", Map.of("msg", message));
    }
  }

  @Test
  void protobufSelectorsHonorTheConfiguredAttributeFactory() {
    String messageType = TestAllTypes.getDescriptor().getFullName();
    Env protoEnv =
        newEnv(
            types(TestAllTypes.getDefaultInstance()),
            declarations(Decls.newVar("msg", Decls.newObjectType(messageType))));
    Ast ast = compile(protoEnv, "msg.single_string == 'cel'");
    Prog nativeProgram = (Prog) protoEnv.program(ast);
    Prog interpreterProgram = (Prog) protoEnv.program(ast, evalOptions(OptDisableNativeEval));
    Object input =
        partialVars(
            Map.of("msg", TestAllTypes.newBuilder().setSingleString("cel").build()),
            attributePattern("msg").qualString("single_string"));

    assertIntegratedPlan(nativeProgram, "msg.single_string == 'cel'");
    assertEquivalent(nativeProgram.eval(input).getVal(), interpreterProgram.eval(input).getVal());
  }

  @TestFactory
  Stream<DynamicTest> preservesTerminalOrderingAndShortCircuitSuppression() {
    Val error = newErr("terminal error");
    Val unknown = unknownOf(123L);

    return Stream.of(
        dynamicTest(
            "false right operand suppresses left error for logical and",
            () -> assertExpression("b && c", activation(Map.of("b", error, "c", false)))),
        dynamicTest(
            "false right operand suppresses left unknown for logical and",
            () -> assertExpression("b && c", activation(Map.of("b", unknown, "c", false)))),
        dynamicTest(
            "true right operand suppresses left error for logical or",
            () -> assertExpression("b || c", activation(Map.of("b", error, "c", true)))),
        dynamicTest(
            "true right operand suppresses left unknown for logical or",
            () -> assertExpression("b || c", activation(Map.of("b", unknown, "c", true)))),
        dynamicTest(
            "left error precedes right unknown for equality",
            () -> assertExpression("b == c", activation(Map.of("b", error, "c", unknown)))),
        dynamicTest(
            "left unknown precedes right error for equality",
            () -> assertExpression("b == c", activation(Map.of("b", unknown, "c", error)))),
        dynamicTest(
            "conditional propagates an error condition",
            () -> assertExpression("b ? x : y", activation(Map.of("b", error, "x", 1L, "y", 2L)))),
        dynamicTest(
            "conditional propagates an unknown condition",
            () ->
                assertExpression("b ? x : y", activation(Map.of("b", unknown, "x", 1L, "y", 2L)))));
  }

  @Test
  void shortCircuitAndConditionalReachOnlyRequiredIdentifiers() {
    assertResolutionCounts("b && c", Map.of("b", false, "c", true), Map.of("b", 1, "c", 0));
    assertResolutionCounts("b || c", Map.of("b", true, "c", false), Map.of("b", 1, "c", 0));
    assertResolutionCounts(
        "b ? x : y", Map.of("b", true, "x", 1L, "y", 2L), Map.of("b", 1, "x", 1, "y", 0));
    assertResolutionCounts(
        "b ? x : y", Map.of("b", false, "x", 1L, "y", 2L), Map.of("b", 1, "x", 0, "y", 1));
  }

  static Stream<Evaluation> numericBoundaryEvaluations() {
    return Stream.of(
        new Evaluation("x + y", Map.of("x", Long.MAX_VALUE, "y", 1L)),
        new Evaluation("x - y", Map.of("x", Long.MIN_VALUE, "y", 1L)),
        new Evaluation("x * y", Map.of("x", Long.MAX_VALUE, "y", 2L)),
        new Evaluation("-x", Map.of("x", Long.MIN_VALUE)),
        new Evaluation("x / y", Map.of("x", Long.MIN_VALUE, "y", -1L)),
        new Evaluation("x % y", Map.of("x", 10L, "y", 0L)),
        new Evaluation("d + 1.0", Map.of("d", Double.POSITIVE_INFINITY)),
        new Evaluation("d - 1.0", Map.of("d", Double.NEGATIVE_INFINITY)),
        new Evaluation("d < 0.0", Map.of("d", Double.NaN)),
        new Evaluation("d >= -0.0", Map.of("d", 0.0d)),
        new Evaluation("d == d", Map.of("d", Double.NaN)));
  }

  @ParameterizedTest(name = "{index}: {0}")
  @MethodSource("numericBoundaryEvaluations")
  void coversIntegerBoundariesAndDoubleSpecialValues(Evaluation evaluation) {
    assertExpression(evaluation.expression(), evaluation.input());
  }

  @ParameterizedTest
  @ValueSource(strings = {"attrs['answer']", "attrs['answer'] + 1"})
  void constantMapIndexPreservesCustomAdapterSemantics(String expression) {
    TypeAdapter customAdapter =
        value ->
            value instanceof Long number
                ? intOf(number + 100L)
                : DefaultTypeAdapter.Instance.nativeToValue(value);
    Env adapterEnv =
        newEnv(
            customTypeAdapter(customAdapter),
            declarations(Decls.newVar("attrs", Decls.newMapType(Decls.String, Decls.Int))));
    Ast ast = compile(adapterEnv, expression);
    Object input = Map.of("attrs", Map.of("answer", 1L));
    for (EvalOption[] options : new EvalOption[][] {{}, {OptOptimize}}) {
      Prog program = (Prog) adapterEnv.program(ast, evalOptions(options));
      assertCurrentPlan(program);
      // The established plan with the same options is the reference: optimized plans already
      // resolved host values differently from unoptimized ones.
      EvalOption[] established = Arrays.copyOf(options, options.length + 1);
      established[options.length] = OptDisableNativeEval;
      Val expected = adapterEnv.program(ast, evalOptions(established)).eval(input).getVal();
      assertEquivalent(program.eval(input).getVal(), expected);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "b ? attrs.answer : 0", "b ? 0 : attrs.answer",
        "b ? attrs.answer : numbers[0]", "b ? numbers[0] : attrs.answer",
        "b ? (c ? attrs.answer : 0) : 0", "b ? attrs['answer'] : 0"
      })
  void conditionalAttributeBranchesPreserveErrors(String expression) {
    for (boolean condition : new boolean[] {true, false}) {
      for (Map<String, Object> attrs :
          List.<Map<String, Object>>of(Map.of("answer", newErr("branch error")), Map.of())) {
        Object input = Map.of("b", condition, "c", true, "attrs", attrs, "numbers", List.of(0L));
        Ast ast = compile(expression);
        Val expected = env.program(ast, evalOptions(OptDisableNativeEval)).eval(input).getVal();
        assertEquivalent(env.program(ast).eval(input).getVal(), expected);
        assertEquivalent(env.program(ast, evalOptions(OptOptimize)).eval(input).getVal(), expected);
      }
    }
  }

  @Test
  void customAdapterAndUntrustedStandardLookingOverloadFallBack() {
    TypeAdapter customAdapter = DefaultTypeAdapter.Instance::nativeToValue;
    Env adapterEnv =
        newEnv(customTypeAdapter(customAdapter), declarations(Decls.newVar("x", Decls.Int)));
    Prog adapterProgram = (Prog) adapterEnv.program(compile(adapterEnv, "x + 1"));
    assertCurrentPlan(adapterProgram);

    Library.StdLibrary standard = new Library.StdLibrary();
    List<EnvOption> compileOptions = new ArrayList<>(standard.getCompileOptions());
    compileOptions.add(
        declarations(
            Decls.newVar("x", Decls.Int),
            Decls.newVar("wordTarget", Decls.String),
            Decls.newVar("words", Decls.newListType(Decls.String)),
            Decls.newVar("target", Decls.Int),
            Decls.newVar("numbers", Decls.newListType(Decls.Int))));
    Env untrustedEnv = newCustomEnv(compileOptions.toArray(EnvOption[]::new));
    Overload add =
        Overload.binary(Operator.Add, Trait.AdderType, (left, right) -> ((Adder) left).add(right));
    Prog untrustedProgram =
        (Prog) untrustedEnv.program(compile(untrustedEnv, "x + 1"), functions(add));
    assertCurrentPlan(untrustedProgram);
    assertThat(untrustedProgram.eval(Map.of("x", 41L)).getVal().intValue()).isEqualTo(42L);

    Ast mappedExistsAst =
        compile(
            untrustedEnv, "numbers.map(value, value + target).exists(mapped, mapped == target)");
    Prog untrustedMappedExists = (Prog) untrustedEnv.program(mappedExistsAst, functions(add));
    assertCurrentPlan(untrustedMappedExists);

    Ast mappedAllAst =
        compile(untrustedEnv, "numbers.map(value, value + target).all(mapped, mapped != target)");
    Prog untrustedMappedAll = (Prog) untrustedEnv.program(mappedAllAst, functions(add));
    assertCurrentPlan(untrustedMappedAll);

    Ast mappedExistsOneAst =
        compile(
            untrustedEnv,
            "numbers.map(value, value + target).exists_one(mapped, mapped == target)");
    Prog untrustedMappedExistsOne = (Prog) untrustedEnv.program(mappedExistsOneAst, functions(add));
    assertCurrentPlan(untrustedMappedExistsOne);

    Overload membership = Overload.binary(Overloads.InList, (left, right) -> False);
    Ast membershipAst = compile(untrustedEnv, "wordTarget in words");
    Prog untrustedMembership = (Prog) untrustedEnv.program(membershipAst, functions(membership));
    assertCurrentPlan(untrustedMembership);
    assertThat(
            untrustedMembership
                .eval(Map.of("wordTarget", "cel", "words", List.of("cel")))
                .getVal()
                .booleanValue())
        .isFalse();

    Ast literalMembershipAst = compile(untrustedEnv, "wordTarget in ['cel']");
    Prog untrustedLiteralMembership =
        (Prog) untrustedEnv.program(literalMembershipAst, functions(membership));
    assertEstablishedRoot(
        untrustedLiteralMembership, "EvalBinary", "literal membership replacement");
    assertThat(untrustedLiteralMembership.eval(Map.of("wordTarget", "cel")).getVal().booleanValue())
        .isFalse();

    Ast mappedMembershipAst = compile(untrustedEnv, "wordTarget in words.map(value, value)");
    Prog untrustedMappedMembership =
        (Prog) untrustedEnv.program(mappedMembershipAst, functions(membership));
    assertCurrentPlan(untrustedMappedMembership);
    assertThat(
            untrustedMappedMembership
                .eval(Map.of("wordTarget", "cel", "words", List.of("cel")))
                .getVal()
                .booleanValue())
        .isFalse();

    Overload index = Overload.binary(Overloads.IndexList, (left, right) -> intOf(99L));
    Ast topLevelIndexAst = compile(untrustedEnv, "numbers[0]");
    Prog untrustedTopLevelIndex = (Prog) untrustedEnv.program(topLevelIndexAst, functions(index));
    assertCurrentPlan(untrustedTopLevelIndex);
    assertThat(PlanShapes.isNativeIsland(untrustedTopLevelIndex.interpretable)).isFalse();
    assertThat(untrustedTopLevelIndex.eval(Map.of("numbers", new long[] {1L})).getVal().intValue())
        .isEqualTo(1L);

    Ast indexAst = compile(untrustedEnv, "[x, 2][0]");
    Prog untrustedIndex = (Prog) untrustedEnv.program(indexAst, functions(index));
    assertEstablishedRoot(untrustedIndex, "EvalAttr", "integer literal index replacement");
    assertThat(untrustedIndex.eval(Map.of("x", 1L)).getVal().intValue()).isEqualTo(1L);

    Ast stringIndexAst = compile(untrustedEnv, "['cel'][0]");
    Prog untrustedStringIndex = (Prog) untrustedEnv.program(stringIndexAst, functions(index));
    assertEstablishedRoot(untrustedStringIndex, "EvalAttr", "string literal index replacement");
    assertThat(untrustedStringIndex.eval(Map.of()).getVal().value()).isEqualTo("cel");

    Ast boolIndexAst = compile(untrustedEnv, "[true, false][0]");
    Prog untrustedBoolIndex = (Prog) untrustedEnv.program(boolIndexAst, functions(index));
    assertEstablishedRoot(untrustedBoolIndex, "EvalAttr", "boolean literal index replacement");
    assertThat(untrustedBoolIndex.eval(Map.of()).getVal().booleanValue()).isTrue();

    Ast mapIndexAst = compile(untrustedEnv, "numbers.map(value, value + target)[0]");
    Prog untrustedMapIndex = (Prog) untrustedEnv.program(mapIndexAst, functions(index));
    assertCurrentPlan(untrustedMapIndex);

    Overload size = Overload.unary(Overloads.SizeList, ignored -> intOf(99L));
    Ast sizeAst = compile(untrustedEnv, "size([x, 2])");
    Prog untrustedSize = (Prog) untrustedEnv.program(sizeAst, functions(size));
    assertEstablishedRoot(untrustedSize, "EvalUnary", "literal global size replacement");
    assertThat(untrustedSize.eval(Map.of("x", 1L)).getVal().intValue()).isEqualTo(99L);

    Ast filterSizeAst = compile(untrustedEnv, "size(numbers.filter(value, value == target))");
    Prog untrustedFilterSize = (Prog) untrustedEnv.program(filterSizeAst, functions(size));
    assertCurrentPlan(untrustedFilterSize);

    Ast mapSizeAst = compile(untrustedEnv, "size(numbers.map(value, value + target))");
    Prog untrustedMapSize = (Prog) untrustedEnv.program(mapSizeAst, functions(size));
    assertCurrentPlan(untrustedMapSize);

    Ast stringSizeAst = compile(untrustedEnv, "size(['cel'])");
    Prog untrustedStringSize = (Prog) untrustedEnv.program(stringSizeAst, functions(size));
    assertEstablishedRoot(
        untrustedStringSize, "EvalUnary", "string literal global size replacement");
    assertThat(untrustedStringSize.eval(Map.of()).getVal().intValue()).isEqualTo(99L);

    Ast boolSizeAst = compile(untrustedEnv, "size([true, false])");
    Prog untrustedBoolSize = (Prog) untrustedEnv.program(boolSizeAst, functions(size));
    assertEstablishedRoot(
        untrustedBoolSize, "EvalUnary", "boolean literal global size replacement");
    assertThat(untrustedBoolSize.eval(Map.of()).getVal().intValue()).isEqualTo(99L);

    Overload receiverSize = Overload.unary(Overloads.SizeListInst, ignored -> intOf(99L));
    Ast receiverSizeAst = compile(untrustedEnv, "[x, 2].size()");
    Prog untrustedReceiverSize =
        (Prog) untrustedEnv.program(receiverSizeAst, functions(receiverSize));
    assertEstablishedRoot(untrustedReceiverSize, "EvalUnary", "literal receiver size replacement");
    assertThat(untrustedReceiverSize.eval(Map.of("x", 1L)).getVal().intValue()).isEqualTo(99L);

    Ast filterReceiverSizeAst =
        compile(untrustedEnv, "numbers.filter(value, value == target).size()");
    Prog untrustedFilterReceiverSize =
        (Prog) untrustedEnv.program(filterReceiverSizeAst, functions(receiverSize));
    assertCurrentPlan(untrustedFilterReceiverSize);

    Ast mapReceiverSizeAst = compile(untrustedEnv, "numbers.map(value, value + target).size()");
    Prog untrustedMapReceiverSize =
        (Prog) untrustedEnv.program(mapReceiverSizeAst, functions(receiverSize));
    assertCurrentPlan(untrustedMapReceiverSize);

    Ast stringReceiverSizeAst = compile(untrustedEnv, "['cel'].size()");
    Prog untrustedStringReceiverSize =
        (Prog) untrustedEnv.program(stringReceiverSizeAst, functions(receiverSize));
    assertEstablishedRoot(
        untrustedStringReceiverSize, "EvalUnary", "string literal receiver size replacement");
    assertThat(untrustedStringReceiverSize.eval(Map.of()).getVal().intValue()).isEqualTo(99L);

    Ast boolReceiverSizeAst = compile(untrustedEnv, "[true, false].size()");
    Prog untrustedBoolReceiverSize =
        (Prog) untrustedEnv.program(boolReceiverSizeAst, functions(receiverSize));
    assertEstablishedRoot(
        untrustedBoolReceiverSize, "EvalUnary", "boolean literal receiver size replacement");
    assertThat(untrustedBoolReceiverSize.eval(Map.of()).getVal().intValue()).isEqualTo(99L);
  }

  @Test
  void customLibraryWithoutNativeDescriptorRemainsOnTheCurrentEvaluator() {
    Env customEnv =
        newEnv(Library.Lib(new IncrementLibrary()), declarations(Decls.newVar("x", Decls.Int)));
    Prog program = (Prog) customEnv.program(compile(customEnv, "increment(x) + 1"));

    assertCurrentPlan(program);
    assertThat(program.eval(Map.of("x", 40L)).getVal().intValue()).isEqualTo(42L);
  }

  @ParameterizedTest
  @ValueSource(strings = {"x + 1", "attrs['answer'] + 1", "attrs.answer + 1"})
  void variablePatternsProduceUnknownsOnlyWithPartialEval(String expression) {
    Ast ast = compile(expression);
    Object vars =
        partialVars(
            Map.of("x", 41L, "attrs", Map.of("answer", 41L)),
            attributePattern("x"),
            attributePattern("attrs"));

    for (EvalOption[] options :
        new EvalOption[][] {
          {}, {OptOptimize}, {OptDisableNativeEval}, {OptOptimize, OptDisableNativeEval}
        }) {
      assertThat(env.program(ast, evalOptions(options)).eval(vars).getVal().intValue())
          .isEqualTo(42L);
    }
    for (EvalOption[] options :
        new EvalOption[][] {
          {OptPartialEval}, {OptPartialEval, OptOptimize}, {OptPartialEval, OptDisableNativeEval}
        }) {
      assertThat(env.program(ast, evalOptions(options)).eval(vars).getVal())
          .isInstanceOf(UnknownT.class);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"b || true", "!(b && false)", "x > 0 || true", "attrs['a'] > 0 || true"})
  void resolverExceptionsAreErrorsThatLogicalOperatorsAbsorb(String expression) {
    Ast ast = compile(expression);
    Supplier<Object> failing =
        () -> {
          throw new IllegalArgumentException("unavailable");
        };
    Map<String, Object> vars = Map.of("b", failing, "x", failing, "attrs", failing);

    for (EvalOption[] options :
        new EvalOption[][] {
          {}, {OptOptimize}, {OptDisableNativeEval}, {OptOptimize, OptDisableNativeEval}
        }) {
      assertThat(env.program(ast, evalOptions(options)).eval(vars).getVal()).isSameAs(True);
    }
    Val error = env.program(compile("b")).eval(vars).getVal();
    assertThat(error).isInstanceOf(Err.class);
    assertThat(error.toString()).contains("unavailable");
  }

  @Test
  void constantIndexOnACheckedVariableUsesTheHostMapLookup() {
    TreeMap<String, Long> attrs = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    attrs.put("Answer", 41L);
    for (String expression : new String[] {"attrs['answer'] + 1", "attrs.answer + 1"}) {
      Ast ast = compile(expression);
      for (EvalOption[] options :
          new EvalOption[][] {
            {}, {OptOptimize}, {OptDisableNativeEval}, {OptOptimize, OptDisableNativeEval}
          }) {
        assertThat(env.program(ast, evalOptions(options)).eval(Map.of("attrs", attrs)).getVal())
            .isEqualTo(intOf(42));
      }
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"ua < ub", "ua <= ub", "ua > ub", "ua >= ub", "ua < ub || ub < ua"})
  void uintComparisonsArePlannedNatively(String expression) {
    // The maximum uint is negative as a signed long, so a signed comparison would be wrong.
    assertExpression(expression, Map.of("ua", ULong.valueOf(1L), "ub", ULong.valueOf(-1L)));
    assertExpression(expression, Map.of("ua", ULong.valueOf(-1L), "ub", ULong.valueOf(-1L)));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "d < e",
        "d <= e",
        "d > e",
        "d >= e",
        "e < d",
        "dyn(x) < d",
        "dyn(x) >= d",
        "double('NaN') > 1.0",
        "double('NaN') <= double('NaN')"
      })
  void orderingComparisonsWithNaNAreFalse(String expression) {
    Ast ast = compile(expression);
    Map<String, Object> vars = Map.of("d", Double.NaN, "e", 1.0d, "x", 1L);
    for (EvalOption[] options :
        new EvalOption[][] {
          {}, {OptOptimize}, {OptDisableNativeEval}, {OptOptimize, OptDisableNativeEval}
        }) {
      assertThat(env.program(ast, evalOptions(options)).eval(vars).getVal())
          .describedAs(expression)
          .isSameAs(False);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "dyn('text') < double('NaN')",
        "dyn('text') >= d",
        "!(dyn('text') < d)",
        "dyn('text') > d || false"
      })
  void orderingComparisonsWithNaNAndWithoutOverloadAreErrors(String expression) {
    Ast ast = compile(expression);
    Map<String, Object> vars = Map.of("d", Double.NaN);
    for (EvalOption[] options :
        new EvalOption[][] {
          {}, {OptOptimize}, {OptDisableNativeEval}, {OptOptimize, OptDisableNativeEval}
        }) {
      assertThat(env.program(ast, evalOptions(options)).eval(vars).getVal())
          .describedAs(expression)
          .isInstanceOf(Err.class)
          .asString()
          .contains("no such overload");
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "[1, 2]",
        "{'a': 1}",
        "[int('1'), 2]",
        "{'a': [string(1)]}",
        "int('42')",
        "double('1.5')",
        "string(1)",
        "x in [1, 2, 3]",
        "s in ['a', 'b']"
      })
  void optimizerRulesFoldTheSameWithNativePlanning(String expression) {
    // Native planning applies the optimizer rules itself, so the folded plans must agree.
    Ast ast = compile(expression);
    Interpretable nativePlan = ((Prog) env.program(ast, evalOptions(OptOptimize))).interpretable;
    Interpretable establishedPlan =
        ((Prog) env.program(ast, evalOptions(OptOptimize, OptDisableNativeEval))).interpretable;
    assertThat(nativePlan instanceof Interpretable.InterpretableConst)
        .describedAs(expression)
        .isEqualTo(establishedPlan instanceof Interpretable.InterpretableConst);
    assertThat(PlanShapes.isConstantSetMembership(nativePlan))
        .describedAs(expression)
        .isEqualTo(PlanShapes.isConstantSetMembership(establishedPlan));
    assertThat(
            establishedPlan instanceof Interpretable.InterpretableConst
                || PlanShapes.isConstantSetMembership(establishedPlan))
        .describedAs("%s is folded by the optimizer", expression)
        .isTrue();
  }

  @Test
  void celValueInputsMatchEstablishedEvaluation() {
    assertExpression(
        "x + y > 0 && b && s + 'a' == 'ba' && d * e > 1.0",
        Map.of(
            "x", intOf(1),
            "y", intOf(2),
            "b", True,
            "s", stringOf("b"),
            "d", doubleOf(1.5),
            "e", doubleOf(2.0)));
    assertExpression("ua < ub", Map.of("ua", uintOf(1L), "ub", uintOf(2L)));
  }

  @Test
  void variableArgumentsOfEstablishedCallsAreNotReAdapted() {
    Prog program = (Prog) env.program(compile("s.matches(wordTarget)"));
    assertThat(program.interpretable).isInstanceOf(Interpretable.InterpretableCall.class);
    // A plain read returns the resolved value as is, so it needs no native island.
    assertThat(((Interpretable.InterpretableCall) program.interpretable).args())
        .noneMatch(PlanShapes::isNativeIsland);
    assertThat(program.eval(Map.of("s", stringOf("cel"), "wordTarget", "c")).getVal())
        .isSameAs(True);
  }

  @Test
  void constantIndexesReturnNullElementsAndValues() {
    Map<Long, String> nullValue = new HashMap<>();
    nullValue.put(1L, null);
    Map<String, Object> vars = Map.of("xs", Collections.singletonList(null), "names", nullValue);
    for (String expression : new String[] {"xs[0] == null", "names[1] == null"}) {
      Ast ast = compile(expression);
      for (EvalOption[] options :
          new EvalOption[][] {
            {}, {OptOptimize}, {OptDisableNativeEval}, {OptOptimize, OptDisableNativeEval}
          }) {
        assertThat(env.program(ast, evalOptions(options)).eval(vars).getVal())
            .describedAs(expression)
            .isSameAs(True);
      }
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "names[key] != 'blocked'",
        "names[key] == null",
        "names[dyn(null)] == null",
        "xs[key] == null",
        "xs[dyn(null)] == null",
        "(b ? names : names)[key] == null",
        "dyn(names)[key] == null",
        "{1: 'one'}[key] == null"
      })
  void nullIndexesAreErrors(String expression) {
    Env nullEnv =
        newEnv(
            declarations(
                Decls.newVar("names", Decls.newMapType(Decls.Int, Decls.String)),
                Decls.newVar("xs", Decls.newListType(Decls.String)),
                Decls.newVar("b", Decls.Bool),
                Decls.newVar("key", Decls.Int)));
    // Declared as int, but the host has no value for it.
    Map<String, Object> vars = new HashMap<>();
    vars.put("key", null);
    vars.put("b", true);
    vars.put("names", Map.of(1L, "blocked"));
    vars.put("xs", List.of("a"));

    Ast ast = compile(nullEnv, expression);
    Ast absorbed = compile(nullEnv, expression + " || true");
    for (EvalOption[] options :
        new EvalOption[][] {
          {},
          {OptOptimize},
          {OptDisableNativeEval},
          {OptOptimize, OptDisableNativeEval},
          {OptTrackState},
          {OptExhaustiveEval},
          {OptPartialEval}
        }) {
      assertThat(nullEnv.program(ast, evalOptions(options)).eval(vars).getVal())
          .describedAs("%s with %s", expression, Arrays.toString(options))
          .isInstanceOf(Err.class);
      assertThat(nullEnv.program(absorbed, evalOptions(options)).eval(vars).getVal())
          .describedAs("%s || true with %s", expression, Arrays.toString(options))
          .isSameAs(True);
    }
  }

  /** A host map that can be asked for a key, but whose entries must not be copied. */
  private static <K, V> Map<K, V> uncopyable(Map<K, V> entries, boolean keysVisible) {
    return new HashMap<>(entries) {
      @Override
      public Set<K> keySet() {
        assertThat(keysVisible).describedAs("must not traverse the keys").isTrue();
        return super.keySet();
      }

      @Override
      public Set<Map.Entry<K, V>> entrySet() {
        throw new AssertionError("must not copy the map");
      }
    };
  }

  static Stream<Arguments> missingKeysDoNotCopyTheHostMap() {
    Map<?, ?> strings = uncopyable(Map.of("a", "x"), false);
    Map<?, ?> bools = uncopyable(Map.of(true, "x"), false);
    Map<?, ?> longs = uncopyable(Map.of(1L, "x"), true);
    Map<?, ?> ints = uncopyable(Map.of(1, "x"), true);
    Map<?, ?> uints = uncopyable(Map.of(ULong.valueOf(1L), "x"), true);
    return Stream.of(
        arguments("m.b", strings, "b"),
        arguments("m['b']", strings, "b"),
        arguments("m[k]", strings, "b"),
        arguments("(k == k ? m : m).b", strings, "b"),
        arguments("m[false]", bools, false),
        arguments("m[k]", bools, false),
        arguments("m[2]", longs, 2L),
        arguments("m[k]", longs, 2L),
        arguments("m[2]", ints, 2L),
        arguments("m[k]", ints, 2),
        arguments("m[2u]", uints, 2L),
        arguments("m[k]", uints, ULong.valueOf(2L)));
  }

  @ParameterizedTest
  @MethodSource
  void missingKeysDoNotCopyTheHostMap(String expression, Map<?, ?> map, Object key) {
    Env mapEnv =
        newEnv(
            declarations(
                Decls.newVar("m", Decls.newMapType(Decls.Dyn, Decls.String)),
                Decls.newVar("k", Decls.Dyn)));
    Ast ast = compile(mapEnv, expression);
    for (EvalOption[] options :
        new EvalOption[][] {
          {}, {OptOptimize}, {OptDisableNativeEval}, {OptOptimize, OptDisableNativeEval}
        }) {
      Val actual =
          mapEnv.program(ast, evalOptions(options)).eval(Map.of("m", map, "k", key)).getVal();
      assertThat(actual)
          .describedAs("%s with %s", expression, Arrays.toString(options))
          .isInstanceOf(Err.class);
      assertThat(actual.toString()).contains("no such key");
    }
  }

  static Stream<Arguments> listIndexesOfAnotherTypeAreNotTheElement() {
    return Stream.of(
        arguments("xs[key]", "admin", null),
        arguments("xs[key]", true, null),
        arguments("xs[key]", 1.5d, null),
        arguments("xs[key]", null, null),
        arguments("xs[key]", 1.0d, stringOf("b")),
        arguments("xs[key]", ULong.valueOf(1L), stringOf("b")),
        arguments("xs.map(x, xs[key])[0]", "admin", null),
        arguments("xs.map(x, xs[key])[0]", 1.0d, stringOf("b")),
        arguments("[xs][0][key]", "admin", null),
        arguments("(xs + xs)[key]", "admin", null),
        arguments("(xs + xs)[key]", 1.5d, null),
        arguments("(xs + xs)[key]", 1.0d, stringOf("b")),
        arguments("(xs + xs + xs)[key]", ULong.valueOf(1L), stringOf("b")),
        arguments("(xs + xs)[key] + '!'", 1.0d, stringOf("b!")),
        arguments("([xs] + [xs])[key][0]", 1.0d, stringOf("a")));
  }

  @ParameterizedTest
  @MethodSource
  void listIndexesOfAnotherTypeAreNotTheElement(String expression, Object key, Val expected) {
    // Declared as int, but the host provides a value of another type.
    Map<String, Object> vars = new HashMap<>();
    vars.put("key", key);
    for (Object list : new Object[] {List.of("a", "b"), new String[] {"a", "b"}}) {
      vars.put("xs", list);
      for (TypeRegistry registry :
          new TypeRegistry[] {
            ProtoTypeRegistry.newRegistry(), ProtoTypeRegistry.newExactAggregateRegistry()
          }) {
        Env listEnv =
            newEnv(
                customTypeAdapter(registry),
                customTypeProvider(registry),
                declarations(
                    Decls.newVar("xs", Decls.newListType(Decls.String)),
                    Decls.newVar("key", Decls.Int)));
        Ast ast = compile(listEnv, expression);
        for (EvalOption[] options :
            new EvalOption[][] {
              {}, {OptOptimize}, {OptDisableNativeEval}, {OptOptimize, OptDisableNativeEval}
            }) {
          Val actual = listEnv.program(ast, evalOptions(options)).eval(vars).getVal();
          String description = "%s with %s".formatted(expression, Arrays.toString(options));
          if (expected == null) {
            assertThat(actual).describedAs(description).isInstanceOf(Err.class);
          } else {
            assertThat(actual).describedAs(description).isEqualTo(expected);
          }
        }
      }
    }
  }

  @Test
  void constantIntKeysAreNotNarrowedAndFindCelValueKeys() {
    Ast wide = compile("names[4294967297]");
    Ast one = compile("names[1]");
    for (EvalOption[] options :
        new EvalOption[][] {
          {}, {OptOptimize}, {OptDisableNativeEval}, {OptOptimize, OptDisableNativeEval}
        }) {
      Map<String, Object> javaKeys = Map.of("names", Map.of(1, "one"));
      assertThat(env.program(wide, evalOptions(options)).eval(javaKeys).getVal())
          .isInstanceOf(Err.class);
      assertThat(env.program(one, evalOptions(options)).eval(javaKeys).getVal())
          .isEqualTo(stringOf("one"));
      Map<String, Object> celKeys = Map.of("names", Map.of(intOf(1), stringOf("one")));
      assertThat(env.program(one, evalOptions(options)).eval(celKeys).getVal())
          .isEqualTo(stringOf("one"));
    }
  }

  @Test
  void failedConversionsOfDeclaredConstantsAreEvaluationErrors() {
    Env constEnv =
        newEnv(
            declarations(
                Decls.newConst(
                    "bad", Decls.String, Constant.newBuilder().setStringValue("oops").build())));
    Ast skipped = compile(constEnv, "true || int(bad) == 0");
    Ast failing = compile(constEnv, "int(bad) == 0");
    for (EvalOption[] options :
        new EvalOption[][] {
          {}, {OptOptimize}, {OptDisableNativeEval}, {OptOptimize, OptDisableNativeEval}
        }) {
      assertThat(constEnv.program(skipped, evalOptions(options)).eval(Map.of()).getVal())
          .isSameAs(True);
      assertThat(constEnv.program(failing, evalOptions(options)).eval(Map.of()).getVal())
          .isInstanceOf(Err.class);
    }
    // A failed conversion of a literal is still reported while planning.
    for (String expression :
        new String[] {"true || int('oops') == 0", "true || int(double('1e400')) == 0"}) {
      Ast literal = compile(constEnv, expression);
      for (EvalOption[] options :
          new EvalOption[][] {{OptOptimize}, {OptOptimize, OptDisableNativeEval}}) {
        assertThatThrownBy(() -> constEnv.program(literal, evalOptions(options)))
            .describedAs(expression)
            .isInstanceOf(IllegalStateException.class);
      }
    }
  }

  static Stream<Arguments> hostIndexesMatchAdaptedLookups() {
    return Stream.of(
        // CEL compares numeric keys across types, and the adapter widens narrow host keys.
        arguments("dm[1]", Map.of("dm", Map.of(1.0d, "a")), stringOf("a")),
        arguments("dm[1.0]", Map.of("dm", Map.of(1L, "a")), stringOf("a")),
        arguments("dm[1u]", Map.of("dm", Map.of(1L, "a")), stringOf("a")),
        arguments("im[1]", Map.of("im", Map.of((short) 1, "a")), stringOf("a")),
        arguments("im[1]", Map.of("im", Map.of((byte) 1, "a")), stringOf("a")),
        arguments("dm[1]", Map.of("dm", Map.of("x", "b", 1.0f, "a")), stringOf("a")),
        arguments("dm[1]", Map.of("dm", Map.of(ULong.valueOf(1L), "a")), stringOf("a")),
        arguments("dm[1u]", Map.of("dm", Map.of(1.0d, "a")), stringOf("a")),
        arguments("dm[1]", Map.of("dm", Map.of("1", "a", true, "b", 2L, "c")), null),
        arguments("dm[-1]", Map.of("dm", Map.of(ULong.valueOf(-1L), "a")), null),
        arguments("dm['a']", Map.of("dm", Map.of(1L, "b", stringOf("a"), "a")), stringOf("a")),
        arguments("dm[true]", Map.of("dm", Map.of(True, "a")), stringOf("a")),
        arguments("dm[true]", Map.of("dm", Map.of("true", "a", 1L, "b")), null),
        arguments("im[k]", Map.of("im", Map.of(1L, "a"), "k", 1.0d), stringOf("a")),
        arguments("l[dyn(1u)]", Map.of("l", new int[] {7, 8}), intOf(8)),
        // A non-integral, NaN or out-of-range index is an error, as for the adapted list.
        arguments("l[dyn(1.5)]", Map.of("l", List.of(10, 20, 30)), null),
        arguments("l[k]", Map.of("l", new int[] {10, 20, 30}, "k", 1.5d), null),
        arguments("l[k]", Map.of("l", List.of(10, 20, 30), "k", Double.NaN), null),
        arguments("l[dyn(4294967296u)]", Map.of("l", new int[] {7, 8}), null));
  }

  @ParameterizedTest
  @MethodSource
  void hostIndexesMatchAdaptedLookups(String expression, Map<String, Object> vars, Val expected) {
    Env indexEnv =
        newEnv(
            declarations(
                Decls.newVar("dm", Decls.newMapType(Decls.Dyn, Decls.String)),
                Decls.newVar("im", Decls.newMapType(Decls.Int, Decls.String)),
                Decls.newVar("l", Decls.newListType(Decls.Int)),
                Decls.newVar("k", Decls.Dyn)));
    Ast ast = compile(indexEnv, expression);
    for (EvalOption[] options :
        new EvalOption[][] {
          {}, {OptOptimize}, {OptDisableNativeEval}, {OptOptimize, OptDisableNativeEval}
        }) {
      Val actual = indexEnv.program(ast, evalOptions(options)).eval(vars).getVal();
      if (expected == null) {
        assertThat(actual).describedAs(expression).isInstanceOf(Err.class);
      } else {
        assertThat(actual).describedAs(expression).isEqualTo(expected);
      }
    }
  }

  @Test
  void narrowJavaNumbersMatchEstablishedEvaluation() {
    assertExpression(
        "x + y > 0 && d * e > 1.0", Map.of("x", 1, "y", (short) 2, "d", 1.5f, "e", 2.0d));
    assertExpression("x - y", Map.of("x", (byte) 1, "y", Integer.MIN_VALUE));
  }

  @Test
  void constantIntKeysFindEntriesInSortedMaps() {
    // A TreeMap rejects a key of another type, so probing it with a Long must not end the lookup.
    Map<String, Object> vars = Map.of("names", new TreeMap<>(Map.of(1, "one")));
    Ast one = compile("names[1]");
    Ast absent = compile("names[2]");
    for (EvalOption[] options :
        new EvalOption[][] {
          {}, {OptOptimize}, {OptDisableNativeEval}, {OptOptimize, OptDisableNativeEval}
        }) {
      assertThat(env.program(one, evalOptions(options)).eval(vars).getVal())
          .isEqualTo(stringOf("one"));
      assertThat(env.program(absent, evalOptions(options)).eval(vars).getVal())
          .asString()
          .contains("no such key");
    }
  }

  @Test
  void constantQualifiersFindCelValueKeysInMixedKeyMaps() {
    Map<Object, Object> mixed = new LinkedHashMap<>();
    mixed.put("other", 1L);
    mixed.put(stringOf("answer"), intOf(41));
    Map<String, Object> vars = Map.of("attrs", mixed);
    for (String expression : new String[] {"attrs['answer'] + 1", "attrs.answer + 1"}) {
      Ast ast = compile(expression);
      for (EvalOption[] options :
          new EvalOption[][] {
            {}, {OptOptimize}, {OptDisableNativeEval}, {OptOptimize, OptDisableNativeEval}
          }) {
        assertThat(env.program(ast, evalOptions(options)).eval(vars).getVal())
            .describedAs(expression)
            .isEqualTo(intOf(42));
      }
    }
  }

  @Test
  void indexAndConditionalMapLookupsHonorCustomMapAdapters() {
    // The adapter replaces the whole host map, so its entries must not be read before adapting.
    TypeAdapter customAdapter =
        value ->
            value instanceof Map<?, ?> map && map.containsKey("answer")
                ? DefaultTypeAdapter.Instance.nativeToValue(Map.of("answer", 41L))
                : DefaultTypeAdapter.Instance.nativeToValue(value);
    Env adapterEnv =
        newEnv(
            customTypeAdapter(customAdapter),
            declarations(
                Decls.newVar("b", Decls.Bool),
                Decls.newVar("attrs", Decls.newMapType(Decls.String, Decls.Int)),
                Decls.newVar("other", Decls.newMapType(Decls.String, Decls.Int))));
    Map<String, Object> vars =
        Map.of("b", true, "attrs", Map.of("answer", 1L), "other", Map.of("answer", 2L));
    for (String expression :
        new String[] {
          "attrs['answer']", "(b ? attrs : other).answer", "(b ? attrs : other)['answer']"
        }) {
      Ast ast = compile(adapterEnv, expression);
      for (EvalOption[] options : new EvalOption[][] {{}, {OptDisableNativeEval}}) {
        assertThat(adapterEnv.program(ast, evalOptions(options)).eval(vars).getVal())
            .describedAs(expression)
            .isEqualTo(intOf(41));
      }
      // The established optimized plan reads host maps through attributes, as before, and native
      // planning must not change that for an adapter it does not plan natively with.
      assertThat(adapterEnv.program(ast, evalOptions(OptOptimize)).eval(vars).getVal())
          .describedAs(expression)
          .isEqualTo(
              adapterEnv
                  .program(ast, evalOptions(OptOptimize, OptDisableNativeEval))
                  .eval(vars)
                  .getVal());
    }
  }

  @Test
  void partialEvaluationUnknownsBypassCustomAdapters() {
    TypeAdapter numbersOnly =
        value ->
            value instanceof Number
                ? DefaultTypeAdapter.Instance.nativeToValue(value)
                : newErr("unsupported: %s", value);
    Env adapterEnv =
        newEnv(customTypeAdapter(numbersOnly), declarations(Decls.newVar("x", Decls.Int)));
    Ast ast = compile(adapterEnv, "x + 1");
    Object vars = partialVars(Map.of("x", 41L), attributePattern("x"));
    for (EvalOption[] options :
        new EvalOption[][] {{OptPartialEval}, {OptPartialEval, OptDisableNativeEval}}) {
      assertThat(adapterEnv.program(ast, evalOptions(options)).eval(vars).getVal())
          .isInstanceOf(UnknownT.class);
    }
  }

  @Test
  void adapterExceptionsAreErrorsThatLogicalOperatorsAbsorb() {
    // The default adapter cannot represent Instant.MAX as a CEL timestamp.
    Map<String, Object> vars = Map.of("t", Instant.MAX);
    Ast ast = compile("t == t || true");
    for (EvalOption[] options :
        new EvalOption[][] {
          {}, {OptOptimize}, {OptDisableNativeEval}, {OptOptimize, OptDisableNativeEval}
        }) {
      assertThat(env.program(ast, evalOptions(options)).eval(vars).getVal()).isSameAs(True);
    }
    assertThat(env.program(compile("t")).eval(vars).getVal()).isInstanceOf(Err.class);
  }

  @Test
  void emptySortedMapsAcceptKeysOfEveryType() {
    Env mapEnv =
        newEnv(
            optionals(),
            declarations(
                Decls.newVar("byName", Decls.newMapType(Decls.String, Decls.String)),
                Decls.newVar("byId", Decls.newMapType(Decls.Int, Decls.String)),
                Decls.newVar("any", Decls.Dyn)));
    Map<String, Object> vars =
        Map.of("byName", new TreeMap<>(), "byId", new TreeMap<>(), "any", new TreeMap<>());
    for (String expression :
        List.of(
            "!('env' in byName)",
            "!has(byName.env)",
            "!(1 in byId)",
            "[1].all(k, !(k in byId))",
            "!byId[?1].hasValue()",
            "!(true in any)",
            "byId == {}")) {
      Ast ast = compile(mapEnv, expression);
      for (EvalOption[] options : new EvalOption[][] {{}, {OptOptimize}, {OptDisableNativeEval}}) {
        assertThat(mapEnv.program(ast, evalOptions(options)).eval(vars).getVal())
            .as("%s with %s", expression, Arrays.toString(options))
            .isSameAs(True);
      }
    }
  }

  @Test
  void constantQualifiersFindCelValueKeysInHostMaps() {
    Map<String, Object> vars = Map.of("attrs", Map.of(stringOf("answer"), intOf(41)));
    for (String expression : new String[] {"attrs['answer'] + 1", "attrs.answer + 1"}) {
      Ast ast = compile(expression);
      for (EvalOption[] options :
          new EvalOption[][] {
            {}, {OptOptimize}, {OptDisableNativeEval}, {OptOptimize, OptDisableNativeEval}
          }) {
        assertThat(env.program(ast, evalOptions(options)).eval(vars).getVal())
            .describedAs(expression)
            .isEqualTo(intOf(42));
      }
    }
    Val missing = env.program(compile("attrs['missing']")).eval(vars).getVal();
    assertThat(missing).isInstanceOf(Err.class);
    assertThat(missing.toString()).contains("missing");
  }

  @Test
  void conditionalMapBranchesUseTheHostMapLookup() {
    TreeMap<String, Long> host = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    host.put("Answer", 41L);
    for (String expression :
        new String[] {"(b ? attrs : other).answer + 1", "(b ? attrs : other)['answer'] + 1"}) {
      Ast ast = compile(expression);
      for (Map<String, Object> vars :
          List.of(
              Map.<String, Object>of("b", true, "attrs", host, "other", Map.of()),
              Map.<String, Object>of("b", false, "attrs", Map.of(), "other", host))) {
        for (EvalOption[] options :
            new EvalOption[][] {
              {}, {OptOptimize}, {OptDisableNativeEval}, {OptOptimize, OptDisableNativeEval}
            }) {
          assertThat(env.program(ast, evalOptions(options)).eval(vars).getVal())
              .describedAs("%s with %s", expression, vars.get("b"))
              .isEqualTo(intOf(42));
        }
      }
    }
  }

  @Test
  void usesDefaultVariablesThroughTheExistingActivationHierarchy() {
    Ast ast = compile("x + y");
    Prog nativeProgram = (Prog) env.program(ast, globals(Map.of("x", 40L)));
    Prog interpreterProgram =
        (Prog) env.program(ast, globals(Map.of("x", 40L)), evalOptions(OptDisableNativeEval));

    assertIntegratedPlan(nativeProgram, "x + y");
    assertEquivalent(
        nativeProgram.eval(Map.of("y", 2L)).getVal(),
        interpreterProgram.eval(Map.of("y", 2L)).getVal());
  }

  @Test
  void resolvesEachIdentifierAtTheSamePoint() {
    Programs programs = programs("x + x * x");
    AtomicInteger nativeResolutions = new AtomicInteger();
    AtomicInteger interpreterResolutions = new AtomicInteger();

    Val nativeResult = programs.nativeProgram.eval(countingActivation(nativeResolutions)).getVal();
    Val interpreterResult =
        programs.interpreterProgram.eval(countingActivation(interpreterResolutions)).getVal();

    assertEquivalent(nativeResult, interpreterResult);
    assertThat(nativeResolutions).hasValue(interpreterResolutions.get()).hasValue(3);
  }

  @Test
  void fallsBackWhenAnyUnsupportedProgramFeatureOrExpressionIsPresent() {
    Ast supported = compile("x + 1");
    Prog decorated = (Prog) env.program(supported, customDecorator(interpretable -> interpretable));
    Prog nativeDisabled = (Prog) env.program(supported, evalOptions(OptDisableNativeEval));
    Prog optimized = (Prog) env.program(supported, evalOptions(OptOptimize));
    Prog unsupported = (Prog) env.program(compile("[x, y]"));
    Prog unchecked = (Prog) env.program(env.parse("x + 1").getAst());

    assertCurrentPlan(decorated);
    assertCurrentPlan(nativeDisabled);
    assertIntegratedPlan(optimized, "x + 1 with OptOptimize");
    assertCurrentPlan(unsupported);
    assertCurrentPlan(unchecked);
  }

  @SuppressWarnings("resource")
  @Test
  void immutablePlanCanBeEvaluatedConcurrently() throws Exception {
    Prog program = (Prog) env.program(compile("(x + 1) * (y - 2)"));
    assertIntegratedPlan(program, "(x + 1) * (y - 2)");
    // Conditionals, map lookups, and comprehensions with native bodies share the immutable plan
    // too.
    String mixedExpression =
        "(b ? attrs['answer'] : x) + numbers.filter(n, n > x).size()"
            + " + (numbers.exists(n, n == target) ? 1 : 0)";
    Ast mixedAst = compile(mixedExpression);
    Prog mixed = (Prog) env.program(mixedAst);
    Prog mixedEstablished = (Prog) env.program(mixedAst, evalOptions(OptDisableNativeEval));
    ExecutorService executor = Executors.newFixedThreadPool(4);
    try {
      List<Future<Long>> results = new ArrayList<>();
      List<Future<Val>> mixedResults = new ArrayList<>();
      List<Map<String, Object>> mixedInputs = new ArrayList<>();
      for (int i = 0; i < 200; i++) {
        long value = i;
        results.add(
            executor.submit(
                () -> program.eval(Map.of("x", value, "y", value + 4L)).getVal().intValue()));
        Map<String, Object> input =
            Map.of(
                "b",
                i % 2 == 0,
                "attrs",
                Map.of("answer", value),
                "x",
                value % 7,
                "numbers",
                List.of(1L, 5L, 9L, value),
                "target",
                value % 11);
        mixedInputs.add(input);
        mixedResults.add(executor.submit(() -> mixed.eval(input).getVal()));
      }
      for (int i = 0; i < results.size(); i++) {
        assertThat(results.get(i).get(5, SECONDS)).isEqualTo((long) (i + 1) * (i + 2));
        assertEquivalent(
            mixedResults.get(i).get(5, SECONDS),
            mixedEstablished.eval(mixedInputs.get(i)).getVal());
      }
    } finally {
      executor.shutdownNow();
      assertThat(executor.awaitTermination(5, SECONDS)).isTrue();
    }
  }

  private Programs programs(String expression) {
    return programs(env, expression);
  }

  private static Programs programs(Env env, String expression) {
    Ast ast = compile(env, expression);
    Prog nativeProgram = (Prog) env.program(ast);
    Prog interpreterProgram = (Prog) env.program(ast, evalOptions(OptDisableNativeEval));
    Interpretable nativePlan = assertIntegratedPlan(nativeProgram, expression);
    assertThat(nativePlan.id()).as(expression).isEqualTo(ast.getExpr().getId());
    assertCurrentPlan(interpreterProgram, expression);
    assertThat(nativeProgram.cost()).as(expression).isEqualTo(interpreterProgram.cost());
    return new Programs(nativeProgram, interpreterProgram);
  }

  private void assertExpression(String expression, Object input) {
    Programs programs = programs(expression);
    assertEquivalent(
        programs.nativeProgram.eval(input).getVal(),
        programs.interpreterProgram.eval(input).getVal());
    assertThat(programs.nativeProgram.cost()).isEqualTo(programs.interpreterProgram.cost());
  }

  private static Interpretable undecoratedCurrent(Prog nativeProgram, Ast ast) {
    return ((Prog) nativeProgram.e.program(ast, evalOptions(OptDisableNativeEval))).interpretable;
  }

  private static Interpretable assertIntegratedPlan(Prog program, String description) {
    // A plain variable or field read is native without an island, since it returns its value as is.
    assertThat(PlanShapes.isNative(program.interpretable)).as(description).isTrue();
    return program.interpretable;
  }

  private static void assertCurrentPlan(Prog program) {
    assertThat(program.interpretable).isNotNull();
    assertThat(PlanShapes.isNative(program.interpretable)).isFalse();
  }

  private static void assertCurrentPlan(Prog program, String description) {
    assertThat(program.interpretable).as(description).isNotNull();
    assertThat(PlanShapes.isNative(program.interpretable)).as(description).isFalse();
  }

  private static void assertEstablishedRoot(
      Prog program, String expectedSimpleName, String description) {
    assertThat(program.interpretable).as(description).isNotNull();
    assertThat(program.interpretable.getClass().getSimpleName())
        .as(description)
        .isEqualTo(expectedSimpleName);
  }

  private static void assertExpression(Env env, String expression, Object input) {
    Programs programs = programs(env, expression);
    assertEquivalent(
        programs.nativeProgram.eval(input).getVal(),
        programs.interpreterProgram.eval(input).getVal());
    assertThat(programs.nativeProgram.cost()).isEqualTo(programs.interpreterProgram.cost());
  }

  private void assertResolutionCounts(
      String expression, Map<String, Object> values, Map<String, Integer> expectedCounts) {
    Programs programs = programs(expression);
    Map<String, AtomicInteger> nativeCounts = new java.util.HashMap<>();
    Map<String, AtomicInteger> interpreterCounts = new java.util.HashMap<>();

    Val nativeResult =
        programs.nativeProgram.eval(countingActivation(values, nativeCounts)).getVal();
    Val interpreterResult =
        programs.interpreterProgram.eval(countingActivation(values, interpreterCounts)).getVal();

    assertEquivalent(nativeResult, interpreterResult);
    for (Map.Entry<String, Integer> expected : expectedCounts.entrySet()) {
      assertThat(count(nativeCounts, expected.getKey())).isEqualTo(expected.getValue());
      assertThat(count(interpreterCounts, expected.getKey())).isEqualTo(expected.getValue());
    }
  }

  private static int count(Map<String, AtomicInteger> counts, String name) {
    AtomicInteger count = counts.get(name);
    return count != null ? count.get() : 0;
  }

  private static ActivationFunction countingActivation(
      Map<String, Object> values, Map<String, AtomicInteger> counts) {
    return name -> {
      counts.computeIfAbsent(name, ignored -> new AtomicInteger()).incrementAndGet();
      return values.getOrDefault(name, ActivationFunction.ABSENT);
    };
  }

  private static ActivationFunction activation(Map<String, Object> values) {
    return name -> values.getOrDefault(name, ActivationFunction.ABSENT);
  }

  private static ActivationFunction orderedActivation(
      Map<String, Object> values, List<String> order) {
    return name -> {
      order.add(name);
      return values.getOrDefault(name, ActivationFunction.ABSENT);
    };
  }

  private static ActivationFunction orderedMembershipActivation(List<String> order) {
    return name -> {
      order.add(name);
      return switch (name) {
        case "wordTarget" -> newErr("needle");
        case "words" -> newErr("list");
        default -> ActivationFunction.ABSENT;
      };
    };
  }

  @SuppressWarnings("SameParameterValue")
  private static ActivationFunction orderedMappedStringMembershipActivation(
      List<String> order, Object needle, Object words) {
    return name -> {
      order.add(name);
      return switch (name) {
        case "wordTarget" -> needle;
        case "words" -> words;
        case "s" -> "!";
        default -> ActivationFunction.ABSENT;
      };
    };
  }

  @SuppressWarnings("SameParameterValue")
  private static ActivationFunction orderedBoolListActivation(
      List<String> order, Object b, Object c) {
    return name -> {
      order.add(name);
      return switch (name) {
        case "b" -> b;
        case "c" -> c;
        case "x" -> 1L;
        default -> ActivationFunction.ABSENT;
      };
    };
  }

  private static ActivationFunction orderedIntListActivation(List<String> order, boolean error) {
    return name -> {
      order.add(name);
      return switch (name) {
        case "x" -> error ? newErr("first") : 1L;
        case "y" -> 2L;
        default -> ActivationFunction.ABSENT;
      };
    };
  }

  @SuppressWarnings("SameParameterValue")
  private static ActivationFunction orderedDoubleListActivation(
      List<String> order, Object d, Object e) {
    return name -> {
      order.add(name);
      return switch (name) {
        case "d" -> d;
        case "e" -> e;
        default -> ActivationFunction.ABSENT;
      };
    };
  }

  private static ActivationFunction orderedStringListLiteralMembershipActivation(
      List<String> order, Object needle, Object first, Object second) {
    return name -> {
      order.add(name);
      return switch (name) {
        case "wordTarget" -> needle;
        case "s" -> first;
        case "key" -> second;
        default -> ActivationFunction.ABSENT;
      };
    };
  }

  private Ast compile(String expression) {
    return compile(env, expression);
  }

  private static Ast compile(Env env, String expression) {
    AstIssuesTuple result = env.compile(expression);
    assertThat(result.hasIssues()).as(expression).isFalse();
    return result.getAst();
  }

  private static ActivationFunction countingActivation(AtomicInteger counter) {
    return name -> {
      counter.incrementAndGet();
      return name.equals("x") ? 3L : ActivationFunction.ABSENT;
    };
  }

  private static void assertEquivalent(Val actual, Val expected) {
    assertThat(actual.getClass()).isEqualTo(expected.getClass());
    assertThat(actual.type()).isSameAs(expected.type());
    assertThat(actual.toString()).isEqualTo(expected.toString());
    if (actual instanceof Err actualError && expected instanceof Err expectedError) {
      assertThat(actualError.hasCause()).isEqualTo(expectedError.hasCause());
      if (actualError.hasCause()) {
        assertThat(actualError.getCause().getClass())
            .isEqualTo(expectedError.getCause().getClass());
        assertThat(actualError.getCause().getMessage())
            .isEqualTo(expectedError.getCause().getMessage());
      }
      return;
    }
    if (actual.value() instanceof Double actualDouble
        && expected.value() instanceof Double expectedDouble) {
      assertThat(Double.doubleToRawLongBits(actualDouble))
          .isEqualTo(Double.doubleToRawLongBits(expectedDouble));
    } else {
      assertThat(actual.value()).isEqualTo(expected.value());
    }
  }

  private record Evaluation(String expression, Object input) {
    @Override
    @NonNull
    public String toString() {
      return expression;
    }
  }

  private static final class IncrementLibrary implements Library {
    private static final String FUNCTION = "increment";
    private static final String OVERLOAD = "increment_int";

    private final Overload implementation;

    private IncrementLibrary() {
      this.implementation = Overload.unary(OVERLOAD, IncrementLibrary::increment);
    }

    @Override
    public List<EnvOption> getCompileOptions() {
      return List.of(
          declarations(
              Decls.newFunction(
                  FUNCTION, Decls.newOverload(OVERLOAD, List.of(Decls.Int), Decls.Int))));
    }

    @Override
    public List<ProgramOption> getProgramOptions() {
      return List.of(functions(implementation));
    }

    private static Val increment(Val value) {
      return value instanceof IntT
          ? intOf(value.intValue() + 1L)
          : Err.maybeNoSuchOverloadErr(value);
    }
  }

  private record Programs(Prog nativeProgram, Prog interpreterProgram) {}
}
