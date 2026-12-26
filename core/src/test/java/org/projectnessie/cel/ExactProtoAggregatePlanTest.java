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

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.projectnessie.cel.CEL.attributePattern;
import static org.projectnessie.cel.CEL.partialVars;
import static org.projectnessie.cel.Env.newCustomEnv;
import static org.projectnessie.cel.EnvOption.declarations;
import static org.projectnessie.cel.EvalOption.OptDisableNativeEval;
import static org.projectnessie.cel.EvalOption.OptExhaustiveEval;
import static org.projectnessie.cel.EvalOption.OptOptimize;
import static org.projectnessie.cel.EvalOption.OptPartialEval;
import static org.projectnessie.cel.EvalOption.OptTrackState;
import static org.projectnessie.cel.ProgramOption.evalOptions;

import com.google.protobuf.DynamicMessage;
import com.google.protobuf.ListValue;
import com.google.protobuf.Struct;
import com.google.protobuf.Value;
import dev.cel.expr.conformance.proto3.TestAllTypes;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.projectnessie.cel.checker.Decls;
import org.projectnessie.cel.common.ULong;
import org.projectnessie.cel.common.types.BoolT;
import org.projectnessie.cel.common.types.Err;
import org.projectnessie.cel.common.types.IntT;
import org.projectnessie.cel.common.types.UnknownT;
import org.projectnessie.cel.common.types.pb.ProtoTypeRegistry;
import org.projectnessie.cel.common.types.ref.ExactAggregateTypeAdapter;
import org.projectnessie.cel.common.types.ref.TypeRegistry;
import org.projectnessie.cel.common.types.ref.Val;

class ExactProtoAggregatePlanTest {
  private static final String TYPE = TestAllTypes.getDescriptor().getFullName();

  private static final EvalOption[][] OPTION_SETS = {
    {},
    {OptOptimize},
    {OptDisableNativeEval},
    {OptOptimize, OptDisableNativeEval},
    {OptTrackState},
    {OptExhaustiveEval}
  };

  @Test
  void aggregateComprehensionLocalsAreNotHostInputs() {
    List<String> expressions =
        List.of(
            "[[1, 2]].all(v, v.size() == 2)",
            "xs.all(v, v.size() == 2)",
            "xs.exists(v, v.exists(w, w == 2))",
            "[[1]].map(v, v)[0][0] == 1",
            "xs.map(v, v.map(w, w + 1))[0][1] == 3",
            "cel.bind(v, [1, 2], v.size() == 2)",
            "[[1]].all(xs, xs.size() == 1)",
            "ms.all(k, ms[k].size() == 1)");
    Map<String, Object> input =
        Map.of("xs", List.of(List.of(1L, 2L)), "ms", Map.of("a", List.of(1L)));

    for (TypeRegistry registry :
        List.of(ProtoTypeRegistry.newExactAggregateRegistry(), ProtoTypeRegistry.newRegistry())) {
      Env env =
          newCustomEnv(
              registry,
              List.of(
                  Library.StdLib(),
                  declarations(
                      Decls.newVar("xs", Decls.newListType(Decls.newListType(Decls.Int))),
                      Decls.newVar(
                          "ms", Decls.newMapType(Decls.String, Decls.newListType(Decls.Int))))));
      for (String expression : expressions) {
        Ast ast = compile(env, expression);
        for (EvalOption[] options : OPTION_SETS) {
          assertThat(env.program(ast, evalOptions(options)).eval(input).getVal())
              .as(
                  "%s %s %s",
                  registry.getClass().getSimpleName(), expression, Arrays.toString(options))
              .isEqualTo(BoolT.True);
        }
      }
    }
  }

  @Test
  void nestedLoopsWithShadowedNamesAgreeAcrossPlans() {
    // Inner loops rebind the outer loop's name with a different type, over native and established
    // ranges; the outer binding must be visible again after the inner loop.
    List<String> expressions =
        List.of(
            "xs.all(x, ss.exists(x, x == 'b') && x > 0)",
            "xs.exists(x, ss.exists(x, x.size() == 1) && x == 2)",
            "xs.exists(x, [x, 10].exists(x, x == 10) && x == 2)",
            "[1, 2].exists(x, xs.exists(x, x == 3) && x == 2)",
            "xs.all(x, ss.map(x, x + 'z').all(x, x.endsWith('z')) && x < 4)",
            "xs.exists(x, cel.bind(x, ss[0], x == 'a') && x == 1)",
            "ms.all(x, xs.exists(x, x == 3) && ms[x] == 3)",
            "xs.exists(x, xs.exists(y, ss.exists(x, x == 'c') && y == 3) && x == 1)");
    Map<String, Object> input =
        Map.of("xs", List.of(1L, 2L, 3L), "ss", List.of("a", "b", "c"), "ms", Map.of("k", 3L));

    for (TypeRegistry registry :
        List.of(ProtoTypeRegistry.newExactAggregateRegistry(), ProtoTypeRegistry.newRegistry())) {
      Env env =
          newCustomEnv(
              registry,
              List.of(
                  Library.StdLib(),
                  declarations(
                      Decls.newVar("xs", Decls.newListType(Decls.Int)),
                      Decls.newVar("ss", Decls.newListType(Decls.String)),
                      Decls.newVar("ms", Decls.newMapType(Decls.String, Decls.Int)))));
      for (String expression : expressions) {
        Ast ast = compile(env, expression);
        for (EvalOption[] options : OPTION_SETS) {
          assertThat(env.program(ast, evalOptions(options)).eval(input).getVal())
              .as(
                  "%s %s %s",
                  registry.getClass().getSimpleName(), expression, Arrays.toString(options))
              .isEqualTo(BoolT.True);
        }
      }
    }
  }

  @Test
  void absoluteNamesBypassEveryEnclosingComprehensionScope() {
    List<String> expressions =
        List.of(
            ".x == 'root'",
            "xs.all(x, .x == 'root')",
            "[0].all(x, [1].all(y, .x == 'root'))",
            "xs.all(x, xs.all(y, .x == 'root'))",
            "xs.all(x, [1].all(y, .x == 'root'))",
            "[0].all(x, xs.all(y, .x == 'root'))",
            "xs.all(x, xs.all(x, .x == 'root' && x > 0))",
            "[0].map(x, [1].map(y, .x))[0][0] == 'root'");
    Map<String, Object> input = Map.of("x", "root", "xs", List.of(1L, 2L));

    for (TypeRegistry registry :
        List.of(ProtoTypeRegistry.newExactAggregateRegistry(), ProtoTypeRegistry.newRegistry())) {
      Env env =
          newCustomEnv(
              registry,
              List.of(
                  Library.StdLib(),
                  declarations(
                      Decls.newVar("x", Decls.String),
                      Decls.newVar("xs", Decls.newListType(Decls.Int)))));
      for (String expression : expressions) {
        Ast ast = compile(env, expression);
        for (EvalOption[] options : OPTION_SETS) {
          assertThat(env.program(ast, evalOptions(options)).eval(input).getVal())
              .as(
                  "%s %s %s",
                  registry.getClass().getSimpleName(), expression, Arrays.toString(options))
              .isEqualTo(BoolT.True);
        }
      }
    }
  }

  @Test
  void exactRegistriesRejectPreAdaptedAndJsonAggregatesAsDocumented() {
    ListValue jsonList =
        ListValue.newBuilder().addValues(Value.newBuilder().setNumberValue(1d)).build();
    Struct jsonStruct =
        Struct.newBuilder().putFields("a", Value.newBuilder().setNumberValue(1d).build()).build();
    List<Map<String, Object>> inputs =
        List.of(
            Map.of("ds", ProtoTypeRegistry.newRegistry().nativeToValue(List.of(1L))),
            Map.of("ds", new Val[] {IntT.intOf(1)}),
            Map.of("ds", jsonList),
            Map.of("dm", ProtoTypeRegistry.newRegistry().nativeToValue(Map.of("a", 1L))),
            Map.of("dm", jsonStruct));

    for (TypeRegistry registry :
        List.of(ProtoTypeRegistry.newExactAggregateRegistry(), ProtoTypeRegistry.newRegistry())) {
      boolean exact = registry instanceof ExactAggregateTypeAdapter;
      Env env =
          newCustomEnv(
              registry,
              List.of(
                  Library.StdLib(),
                  declarations(
                      Decls.newVar("ds", Decls.newListType(Decls.Dyn)),
                      Decls.newVar("dm", Decls.newMapType(Decls.String, Decls.Dyn)))));
      for (Map<String, Object> input : inputs) {
        String expression = input.containsKey("ds") ? "size(ds) == 1" : "size(dm) == 1";
        Ast ast = compile(env, expression);
        for (EvalOption[] options : OPTION_SETS) {
          Val result = env.program(ast, evalOptions(options)).eval(input).getVal();
          if (exact) {
            assertThat(result)
                .as("%s %s %s", input, expression, Arrays.toString(options))
                .isInstanceOf(Err.class);
          } else {
            assertThat(result)
                .as("%s %s %s", input, expression, Arrays.toString(options))
                .isEqualTo(BoolT.True);
          }
        }
      }
    }
  }

  @Test
  void dynamicKeyLookupsReportContractBreachesLikeEstablishedEvaluation() {
    Env exact =
        newCustomEnv(
            ProtoTypeRegistry.newExactAggregateRegistry(),
            List.of(
                Library.StdLib(),
                declarations(
                    Decls.newVar("m", Decls.newMapType(Decls.String, Decls.Int)),
                    Decls.newVar("bm", Decls.newMapType(Decls.Bool, Decls.String)),
                    Decls.newVar("im", Decls.newMapType(Decls.Int, Decls.Double)),
                    Decls.newVar("key", Decls.String),
                    Decls.newVar("b", Decls.Bool),
                    Decls.newVar("i", Decls.Int))));
    Map<String, Object> input =
        Map.of(
            "m",
            Map.of("k", "not-an-int"),
            "bm",
            Map.of(true, 1L),
            "im",
            Map.of(1L, "not-a-double"),
            "key",
            "k",
            "b",
            true,
            "i",
            1L);
    for (String expression :
        List.of("m[key] + 1", "m[key] == 1", "bm[b] + 'z'", "im[i] + 1.0", "m['k'] + 1")) {
      Ast ast = compile(exact, expression);
      Val nativeValue = exact.program(ast).eval(input).getVal();
      Val disabledValue =
          exact.program(ast, evalOptions(OptDisableNativeEval)).eval(input).getVal();
      assertThat(nativeValue).as(expression).isInstanceOf(Err.class);
      assertThat(nativeValue.toString()).as(expression).contains("checked CEL type 'primitive:");
      assertEquivalent(nativeValue, disabledValue);
    }
  }

  @Test
  void exactAggregateVariablesUseTheCheckedTypeInEveryPlan() {
    Env exact =
        newCustomEnv(
            ProtoTypeRegistry.newExactAggregateRegistry(),
            List.of(
                Library.StdLib(), declarations(Decls.newVar("us", Decls.newListType(Decls.Uint)))));
    Ast ast = compile(exact, "us[0] + 1u == 2u");

    for (EvalOption[] options : OPTION_SETS) {
      assertThat(
              exact.program(ast, evalOptions(options)).eval(Map.of("us", new long[] {1L})).getVal())
          .as(Arrays.toString(options))
          .isEqualTo(BoolT.True);
    }
  }

  @Test
  void rejectedListRepresentationsFailLikeEstablishedEvaluation() {
    Env exact =
        newCustomEnv(
            ProtoTypeRegistry.newExactAggregateRegistry(),
            List.of(
                Library.StdLib(),
                declarations(
                    Decls.newVar("us", Decls.newListType(Decls.Uint)),
                    Decls.newVar("xs", Decls.newListType(Decls.Int)),
                    Decls.newVar("ds", Decls.newListType(Decls.Dyn)))));
    Map<String, Object> input =
        Map.of(
            "us", new int[] {1},
            "xs", new Val[] {IntT.intOf(1)},
            "ds", new long[] {1L});
    for (String expression :
        List.of(
            "size(us)",
            "us == [1u]",
            "size(us + [2u])",
            "2u in us + [2u]",
            "us.all(v, v > 0u)",
            "size(xs)",
            "xs == [1]",
            "xs.exists(v, v == 1)",
            "size(ds)",
            "ds == [1]")) {
      Ast ast = compile(exact, expression);
      Val nativeValue = exact.program(ast).eval(input).getVal();
      Val established = exact.program(ast, evalOptions(OptDisableNativeEval)).eval(input).getVal();
      assertThat(established).as(expression).isInstanceOf(Err.class);
      assertThat(nativeValue).as(expression).isInstanceOf(Err.class);
      assertEquivalent(nativeValue, established);
    }
  }

  @Test
  void sortedUintSetMembershipMatchesEstablishedEvaluation() {
    Env exact =
        newCustomEnv(
            ProtoTypeRegistry.newExactAggregateRegistry(),
            List.of(
                Library.StdLib(), declarations(Decls.newVar("us", Decls.newListType(Decls.Uint)))));
    Ast present = compile(exact, "5u in us");
    Ast absent = compile(exact, "6u in us");
    for (TreeSet<?> set :
        List.<TreeSet<?>>of(
            new TreeSet<>(List.of(ULong.valueOf(5L))), new TreeSet<>(List.of(5L)))) {
      for (EvalOption[] options : new EvalOption[][] {{}, {OptOptimize}, {OptDisableNativeEval}}) {
        String description = set.iterator().next().getClass() + " " + Arrays.toString(options);
        assertThat(exact.program(present, evalOptions(options)).eval(Map.of("us", set)).getVal())
            .as(description)
            .isEqualTo(BoolT.True);
        assertThat(exact.program(absent, evalOptions(options)).eval(Map.of("us", set)).getVal())
            .as(description)
            .isEqualTo(BoolT.False);
      }
    }
  }

  @Test
  void existsOneRejectsNonBooleanPredicateValuesLikeEstablishedEvaluation() {
    TestAllTypes message = TestAllTypes.newBuilder().setSingleInt64(1L).build();
    Map<String, Object> input =
        Map.of(
            "xs", List.of(1L, 2L),
            "flags", List.of(1L),
            "m", Map.of("a", 1L),
            "msgs", List.of(message));
    for (TypeRegistry registry :
        List.of(
            ProtoTypeRegistry.newExactAggregateRegistry(TestAllTypes.getDefaultInstance()),
            ProtoTypeRegistry.newRegistry(TestAllTypes.getDefaultInstance()))) {
      Env env =
          newCustomEnv(
              registry,
              List.of(
                  Library.StdLib(),
                  declarations(
                      Decls.newVar("xs", Decls.newListType(Decls.Int)),
                      Decls.newVar("flags", Decls.newListType(Decls.Bool)),
                      Decls.newVar("m", Decls.newMapType(Decls.String, Decls.Int)),
                      Decls.newVar("msgs", Decls.newListType(Decls.newObjectType(TYPE))))));
      for (String expression :
          List.of(
              "xs.exists_one(v, dyn(v))",
              "flags.exists_one(v, v)",
              "[true, dyn(1)].exists_one(v, v)",
              "m.exists_one(k, dyn(k))",
              "msgs.exists_one(x, dyn(x.single_int64))")) {
        Ast ast = compile(env, expression);
        Val nativeValue = env.program(ast).eval(input).getVal();
        Val established = env.program(ast, evalOptions(OptDisableNativeEval)).eval(input).getVal();
        assertThat(established)
            .as("%s %s", registry.getClass().getSimpleName(), expression)
            .isInstanceOf(Err.class);
        assertEquivalent(nativeValue, established);
      }
    }
  }

  @Test
  void exactMessageListsUseNestedObjectQuantifiersWithoutWrapperConversion() {
    TypeRegistry exactRegistry =
        ProtoTypeRegistry.newExactAggregateRegistry(TestAllTypes.getDefaultInstance());
    Env exact =
        newCustomEnv(
            exactRegistry,
            List.of(
                Library.StdLib(),
                declarations(
                    Decls.newVar("messages", Decls.newListType(Decls.newObjectType(TYPE))))));
    String expression =
        "messages.all(a1, "
            + "messages.exists_one(a2, "
            + "a2.single_string == a1.single_string && has(a2.single_string)))";
    Ast ast = compile(exact, expression);
    Prog enabled = (Prog) exact.program(ast, evalOptions(OptOptimize));
    Prog disabled = (Prog) exact.program(ast, evalOptions(OptOptimize, OptDisableNativeEval));
    List<TestAllTypes> messages =
        List.of(
            TestAllTypes.newBuilder().setSingleString("one").build(),
            TestAllTypes.newBuilder().setSingleString("two").build(),
            TestAllTypes.newBuilder().setSingleString("three").build());

    assertThat(enabled.interpretable.getClass().getSimpleName()).isEqualTo("NativeIsland");
    assertThat(disabled.interpretable.getClass().getSimpleName()).isNotEqualTo("NativeIsland");
    assertEquivalent(
        enabled.eval(Map.of("messages", messages)).getVal(),
        disabled.eval(Map.of("messages", messages)).getVal());
    assertThat(enabled.eval(Map.of("messages", messages)).getVal().booleanValue()).isTrue();

    for (Object invalidElement : List.of(NullSentinel.INSTANCE, BoolT.True, "not a message")) {
      List<Object> invalid = new ArrayList<>(messages);
      invalid.set(1, invalidElement == NullSentinel.INSTANCE ? null : invalidElement);
      Val enabledInvalid = enabled.eval(Map.of("messages", invalid)).getVal();
      Val disabledInvalid = disabled.eval(Map.of("messages", invalid)).getVal();
      assertThat(enabledInvalid).isInstanceOf(Err.class);
      assertThat(disabledInvalid).isInstanceOf(Err.class);
    }

    Ast allSuppression = compile(exact, "messages.all(a, a.single_string == 'keep')");
    Program enabledAll = exact.program(allSuppression);
    Program disabledAll = exact.program(allSuppression, evalOptions(OptDisableNativeEval));
    List<Object> invalidBeforeFalse =
        new ArrayList<>(
            java.util.Arrays.asList(
                null, TestAllTypes.newBuilder().setSingleString("false").build()));
    assertEquivalent(
        enabledAll.eval(Map.of("messages", invalidBeforeFalse)).getVal(),
        disabledAll.eval(Map.of("messages", invalidBeforeFalse)).getVal());
    assertThat(enabledAll.eval(Map.of("messages", invalidBeforeFalse)).getVal().booleanValue())
        .isFalse();

    Ast existsOne = compile(exact, "messages.exists_one(a, a.single_string == 'match')");
    Program enabledExistsOne = exact.program(existsOne);
    Program disabledExistsOne = exact.program(existsOne, evalOptions(OptDisableNativeEval));
    TestAllTypes match = TestAllTypes.newBuilder().setSingleString("match").build();
    TestAllTypes other = TestAllTypes.newBuilder().setSingleString("other").build();
    for (List<Object> invalidAroundMatch :
        List.of(
            new ArrayList<Object>(java.util.Arrays.asList(null, match, other)),
            new ArrayList<Object>(java.util.Arrays.asList(match, null, other)))) {
      assertThat(enabledExistsOne.eval(Map.of("messages", invalidAroundMatch)).getVal())
          .isInstanceOf(Err.class);
      assertThat(disabledExistsOne.eval(Map.of("messages", invalidAroundMatch)).getVal())
          .isInstanceOf(Err.class);
    }

    Env general =
        newCustomEnv(
            ProtoTypeRegistry.newRegistry(TestAllTypes.getDefaultInstance()),
            List.of(
                Library.StdLib(),
                declarations(
                    Decls.newVar("messages", Decls.newListType(Decls.newObjectType(TYPE))))));
    Prog generalProgram =
        (Prog) general.program(compile(general, expression), evalOptions(OptOptimize));
    assertThat(generalProgram.interpretable.getClass().getSimpleName())
        .isNotEqualTo("NativeIsland");
  }

  private enum NullSentinel {
    INSTANCE
  }

  @Test
  void repeatedFieldsFeedEveryExistingExactListConsumer() throws Exception {
    TestAllTypes generated =
        TestAllTypes.newBuilder()
            .addAllRepeatedInt64(List.of(1L, 2L, 3L))
            .addRepeatedUint32(-1)
            .addRepeatedBool(true)
            .addRepeatedDouble(1.5d)
            .addRepeatedString("value")
            .build();
    DynamicMessage dynamic =
        DynamicMessage.parseFrom(TestAllTypes.getDescriptor(), generated.toByteString());
    Env env = exactEnv();

    for (String expression :
        List.of(
            "msg.repeated_int64 == [1, 2, 3]",
            "msg.repeated_int64 != [1, 2]",
            "2 in msg.repeated_int64",
            "size(msg.repeated_int64) == 3",
            "msg.repeated_int64[index] == 2",
            "msg.repeated_int64.all(v, v > 0)",
            "msg.repeated_int64.exists(v, v == 3)",
            "msg.repeated_int64.exists_one(v, v == 2)",
            "msg.repeated_int64.map(v, v + 1)[0] == 2",
            "msg.repeated_int64.filter(v, v > 1).size() == 2",
            "(msg.repeated_int64 + msg.repeated_int64)[4] == 2",
            "msg.repeated_uint32[0] == 4294967295u",
            "msg.repeated_bool[0]",
            "msg.repeated_double[0] == 1.5",
            "msg.repeated_string[0] == 'value'")) {
      Ast ast = compile(env, expression);
      Prog nativeProgram = (Prog) env.program(ast);
      Prog disabledProgram = (Prog) env.program(ast, evalOptions(OptDisableNativeEval));
      if (!expression.contains(" == [") && !expression.contains(" != [")) {
        assertThat(nativeProgram.interpretable.getClass().getSimpleName())
            .as(expression)
            .isEqualTo("NativeIsland");
      }
      for (Object message : List.of(generated, dynamic)) {
        Map<String, Object> input = Map.of("msg", message, "index", 1L);
        assertEquivalent(nativeProgram.eval(input).getVal(), disabledProgram.eval(input).getVal());
      }
    }
  }

  @Test
  void repeatedFieldBoundsAndEmptySizeAgreeWithEstablishedEvaluation() throws Exception {
    TestAllTypes generated =
        TestAllTypes.newBuilder().addAllRepeatedInt64(List.of(1L, 2L, 3L)).build();
    DynamicMessage dynamic =
        DynamicMessage.parseFrom(TestAllTypes.getDescriptor(), generated.toByteString());
    Env env = exactEnv();
    Ast indexAst = compile(env, "msg.repeated_int64[index]");
    Program nativeIndex = env.program(indexAst);
    Program disabledIndex = env.program(indexAst, evalOptions(OptDisableNativeEval));

    for (Object message : List.of(generated, dynamic)) {
      for (long index : List.of(-1L, 3L)) {
        Map<String, Object> input = Map.of("msg", message, "index", index);
        Val nativeValue = nativeIndex.eval(input).getVal();
        assertEquivalent(nativeValue, disabledIndex.eval(input).getVal());
        assertThat(nativeValue).isInstanceOf(Err.class);
      }
    }

    Ast sizeAst = compile(env, "size(msg.repeated_int64)");
    Program nativeSize = env.program(sizeAst);
    Program disabledSize = env.program(sizeAst, evalOptions(OptDisableNativeEval));
    TestAllTypes empty = TestAllTypes.getDefaultInstance();
    DynamicMessage emptyDynamic = DynamicMessage.getDefaultInstance(TestAllTypes.getDescriptor());
    for (Object message : List.of(empty, emptyDynamic)) {
      Map<String, Object> input = Map.of("msg", message);
      assertEquivalent(nativeSize.eval(input).getVal(), disabledSize.eval(input).getVal());
    }
  }

  @Test
  void repeatedMessageFieldsPreserveGeneratedDynamicAndGeneralSemantics() throws Exception {
    TestAllTypes populated =
        TestAllTypes.newBuilder()
            .addRepeatedNestedMessage(TestAllTypes.NestedMessage.newBuilder().setBb(1))
            .addRepeatedNestedMessage(TestAllTypes.NestedMessage.newBuilder().setBb(0))
            .build();
    DynamicMessage dynamic =
        DynamicMessage.parseFrom(TestAllTypes.getDescriptor(), populated.toByteString());
    TestAllTypes singleton =
        TestAllTypes.newBuilder()
            .addRepeatedNestedMessage(TestAllTypes.NestedMessage.newBuilder().setBb(1))
            .build();
    DynamicMessage dynamicSingleton =
        DynamicMessage.parseFrom(TestAllTypes.getDescriptor(), singleton.toByteString());
    TestAllTypes empty = TestAllTypes.getDefaultInstance();
    DynamicMessage emptyDynamic = DynamicMessage.getDefaultInstance(TestAllTypes.getDescriptor());
    Env exact = exactEnv();
    Env general = generalEnv();

    for (Object message : List.of(populated, dynamic)) {
      assertThreeWayEquivalent(
          exact,
          general,
          "size(msg.repeated_nested_message) == expected",
          Map.of("msg", message, "expected", 2L));
      assertThat(
              assertThreeWayEquivalent(
                      exact,
                      general,
                      "msg.repeated_nested_message.all(item, item.bb > 0)",
                      Map.of("msg", message))
                  .booleanValue())
          .isFalse();
      assertThreeWayEquivalent(
          exact,
          general,
          "msg.repeated_nested_message[0].bb == expected",
          Map.of("msg", message, "expected", 1L));

      String outOfBoundsExpression = "msg.repeated_nested_message[2].bb";
      Map<String, Object> outOfBoundsInput = Map.of("msg", message);
      Ast outOfBoundsAst = compile(exact, outOfBoundsExpression);
      Val nativeOutOfBounds = exact.program(outOfBoundsAst).eval(outOfBoundsInput).getVal();
      Val disabledOutOfBounds =
          exact
              .program(outOfBoundsAst, evalOptions(OptDisableNativeEval))
              .eval(outOfBoundsInput)
              .getVal();
      Val generalOutOfBounds =
          general.program(compile(general, outOfBoundsExpression)).eval(outOfBoundsInput).getVal();
      assertThat(List.of(nativeOutOfBounds, disabledOutOfBounds, generalOutOfBounds))
          .allMatch(Err.class::isInstance);
      assertEquivalent(nativeOutOfBounds, disabledOutOfBounds);
      assertEquivalent(nativeOutOfBounds, generalOutOfBounds);
    }

    for (Object message : List.of(singleton, dynamicSingleton)) {
      assertThat(
              assertThreeWayEquivalent(
                      exact,
                      general,
                      "msg.repeated_nested_message.all(item, item.bb > 0)",
                      Map.of("msg", message))
                  .booleanValue())
          .isTrue();
    }

    for (Object message : List.of(empty, emptyDynamic)) {
      assertThreeWayEquivalent(
          exact,
          general,
          "size(msg.repeated_nested_message) == expected",
          Map.of("msg", message, "expected", 0L));
      assertThat(
              assertThreeWayEquivalent(
                      exact,
                      general,
                      "msg.repeated_nested_message.all(item, item.bb > 0)",
                      Map.of("msg", message))
                  .booleanValue())
          .isTrue();
    }
  }

  @Test
  void repeatedMessageFieldsPreservePartialQualifierMatching() {
    TestAllTypes populated =
        TestAllTypes.newBuilder()
            .addRepeatedNestedMessage(TestAllTypes.NestedMessage.newBuilder().setBb(1))
            .build();
    Env exact = exactEnv();

    for (Object message : List.of(populated, TestAllTypes.getDefaultInstance())) {
      Val fieldUnknown =
          assertPartialEquivalent(
              exact,
              "msg.repeated_nested_message.all(item, true)",
              partialVars(
                  Map.of("msg", message),
                  attributePattern("msg").qualString("repeated_nested_message")));
      assertThat(fieldUnknown).isInstanceOf(UnknownT.class);

      Val descendantUnknown =
          assertPartialEquivalent(
              exact,
              "msg.repeated_nested_message.all(item, item.bb > 0)",
              partialVars(
                  Map.of("msg", message),
                  attributePattern("msg")
                      .qualString("repeated_nested_message")
                      .wildcard()
                      .qualString("bb")));
      assertThat(descendantUnknown).isInstanceOf(UnknownT.class);

      Val nonmatching =
          assertPartialEquivalent(
              exact,
              "msg.repeated_nested_message.all(item, item.bb > 0)",
              partialVars(
                  Map.of("msg", message), attributePattern("msg").qualString("single_string")));
      assertThat(nonmatching.booleanValue()).isTrue();
    }
  }

  @SuppressWarnings("resource")
  @Test
  void repeatedMessageFieldPlansCanBeEvaluatedConcurrently() throws Exception {
    TestAllTypes populated =
        TestAllTypes.newBuilder()
            .addRepeatedNestedMessage(TestAllTypes.NestedMessage.newBuilder().setBb(1))
            .addRepeatedNestedMessage(TestAllTypes.NestedMessage.newBuilder().setBb(2))
            .build();
    DynamicMessage dynamic =
        DynamicMessage.parseFrom(TestAllTypes.getDescriptor(), populated.toByteString());
    DynamicMessage emptyDynamic = DynamicMessage.getDefaultInstance(TestAllTypes.getDescriptor());
    Env exact = exactEnv();
    Program program =
        exact.program(
            compile(
                exact,
                "msg.repeated_nested_message.all(item, true)"
                    + " && size(msg.repeated_nested_message) == expected"));

    ExecutorService executor = Executors.newFixedThreadPool(4);
    try {
      List<Future<Boolean>> results = new ArrayList<>();
      for (int i = 0; i < 100; i++) {
        Object message =
            switch (i % 4) {
              case 0 -> populated;
              case 1 -> dynamic;
              case 2 -> TestAllTypes.getDefaultInstance();
              default -> emptyDynamic;
            };
        long actualSize = i % 4 < 2 ? 2L : 0L;
        long expectedSize = i % 3 == 0 ? actualSize + 1L : actualSize;
        boolean expectedResult = actualSize == expectedSize;
        results.add(
            executor.submit(
                () ->
                    program
                            .eval(Map.of("msg", message, "expected", expectedSize))
                            .getVal()
                            .booleanValue()
                        == expectedResult));
      }
      for (Future<Boolean> result : results) {
        assertThat(result.get(5, SECONDS)).isTrue();
      }
    } finally {
      executor.shutdownNow();
      assertThat(executor.awaitTermination(5, SECONDS)).isTrue();
    }
  }

  @Test
  void exactProtobufMapSupportsConstantAndCheckedStringIndex() throws Exception {
    TestAllTypes generated =
        TestAllTypes.newBuilder()
            .putMapStringInt64("first", 1L)
            .putMapStringInt64("answer", 42L)
            .putMapStringBool("answer", true)
            .putMapStringBool("default", false)
            .putMapStringString("answer", "value")
            .putMapStringString("default", "")
            .putMapStringDouble("answer", -0.0d)
            .putMapStringDouble("positiveZero", 0.0d)
            .putMapStringDouble("nan", Double.NaN)
            .build();
    DynamicMessage dynamic =
        DynamicMessage.parseFrom(TestAllTypes.getDescriptor(), generated.toByteString());
    Env env = exactEnv();

    for (String expression :
        List.of(
            "msg.map_string_int64['answer']",
            "msg.map_string_int64[key]",
            "msg.map_string_int64['ans' + suffix]",
            "size(msg.map_string_int64)",
            "'answer' in msg.map_string_int64",
            "msg.map_string_bool['answer']",
            "msg.map_string_bool['default']",
            "msg.map_string_bool[key]",
            "msg.map_string_string['answer']",
            "msg.map_string_string['default']",
            "msg.map_string_string[key]",
            "msg.map_string_double['answer']",
            "msg.map_string_double['positiveZero']",
            "msg.map_string_double['nan']",
            "msg.map_string_double[key]",
            "msg.map_string_bool['missing']")) {
      Ast ast = compile(env, expression);
      Prog nativeProgram = (Prog) env.program(ast);
      Prog disabledProgram = (Prog) env.program(ast, evalOptions(OptDisableNativeEval));
      assertThat(nativeProgram.interpretable.getClass().getSimpleName())
          .as(expression)
          .isEqualTo("NativeIsland");
      for (Object message : List.of(generated, dynamic)) {
        Map<String, Object> input = Map.of("msg", message, "key", "answer", "suffix", "wer");
        assertEquivalent(nativeProgram.eval(input).getVal(), disabledProgram.eval(input).getVal());
      }
    }
  }

  @Test
  void exactProtobufMapTerminalMaterializationAndEqualityRemainEstablishedCompatible()
      throws Exception {
    TestAllTypes generated =
        TestAllTypes.newBuilder()
            .putMapStringBool("answer", true)
            .putMapStringString("answer", "value")
            .putMapStringDouble("answer", -0.0d)
            .build();
    DynamicMessage dynamic =
        DynamicMessage.parseFrom(TestAllTypes.getDescriptor(), generated.toByteString());
    Env env = exactEnv();

    for (String expression :
        List.of(
            "msg.map_string_bool == {'answer': true}",
            "msg.map_string_string == {'answer': 'value'}",
            "msg.map_string_double == {'answer': -0.0}")) {
      Ast ast = compile(env, expression);
      Program nativeProgram = env.program(ast);
      Program disabledProgram = env.program(ast, evalOptions(OptDisableNativeEval));
      for (Object message : List.of(generated, dynamic)) {
        Map<String, Object> input = Map.of("msg", message);
        assertEquivalent(nativeProgram.eval(input).getVal(), disabledProgram.eval(input).getVal());
      }
    }
  }

  @Test
  void mapSelectionsUseTheCheckedTypeLikeIndexesInEveryPlan() {
    // The checked type decides that the Java long bits of an exact map value are a uint.
    Env env =
        newCustomEnv(
            ProtoTypeRegistry.newExactAggregateRegistry(),
            List.of(
                Library.StdLib(),
                declarations(Decls.newVar("m", Decls.newMapType(Decls.String, Decls.Uint)))));
    Map<String, Object> input = Map.of("m", Map.of("k", 5L));
    for (String expression :
        List.of("type(m.k) == uint", "type(m['k']) == uint", "m.k + 1u == 6u", "m['k'] == 5u")) {
      Ast ast = compile(env, expression);
      for (EvalOption[] options : OPTION_SETS) {
        assertThat(env.program(ast, evalOptions(options)).eval(input).getVal())
            .as("%s %s", expression, Arrays.toString(options))
            .isEqualTo(BoolT.True);
      }
    }
  }

  @Test
  void partialPatternsBelowExactFieldsMatchLikeTheGeneralRegistry() {
    TestAllTypes message =
        TestAllTypes.newBuilder()
            .addRepeatedInt64(1)
            .addRepeatedInt64(2)
            .putMapStringInt64("a", 1)
            .putMapStringInt64("b", 2)
            .build();
    Object repeatedInput =
        partialVars(
            Map.of("msg", message),
            attributePattern("msg").qualString("repeated_int64").qualInt(0));
    Object mapInput =
        partialVars(
            Map.of("msg", message),
            attributePattern("msg").qualString("map_string_int64").qualString("a"));
    for (Env env : List.of(exactEnv(), generalEnv())) {
      assertThat(assertPartialEquivalent(env, "msg.repeated_int64[1] == 2", repeatedInput))
          .isEqualTo(BoolT.True);
      assertThat(assertPartialEquivalent(env, "msg.map_string_int64['b'] == 2", mapInput))
          .isEqualTo(BoolT.True);
      assertThat(assertPartialEquivalent(env, "msg.repeated_int64[0] == 1", repeatedInput))
          .isInstanceOf(UnknownT.class);
    }
  }

  /** A host map that counts the entries and keys that are visited, but not single lookups. */
  private static final class CountingMap<K, V> extends AbstractMap<K, V> {
    private final Map<K, V> entries;
    private final AtomicLong visited;

    private CountingMap(Map<K, V> entries, AtomicLong visited) {
      this.entries = entries;
      this.visited = visited;
    }

    @Override
    public V get(Object key) {
      return entries.get(key);
    }

    @Override
    public boolean containsKey(Object key) {
      return entries.containsKey(key);
    }

    @Override
    public int size() {
      return entries.size();
    }

    @Override
    public Set<Entry<K, V>> entrySet() {
      return new AbstractSet<>() {
        @Override
        public Iterator<Entry<K, V>> iterator() {
          Iterator<Entry<K, V>> iterator = entries.entrySet().iterator();
          return new Iterator<>() {
            @Override
            public boolean hasNext() {
              return iterator.hasNext();
            }

            @Override
            public Entry<K, V> next() {
              visited.incrementAndGet();
              return iterator.next();
            }
          };
        }

        @Override
        public int size() {
          return entries.size();
        }
      };
    }
  }

  @Test
  void selectingAMapEntryDoesNotVisitTheOtherEntries() {
    Env env =
        newCustomEnv(
            ProtoTypeRegistry.newExactAggregateRegistry(),
            List.of(
                Library.StdLib(),
                declarations(
                    Decls.newVar("byName", Decls.newMapType(Decls.String, Decls.Uint)),
                    Decls.newVar("byInt", Decls.newMapType(Decls.Int, Decls.String)),
                    Decls.newVar("byUint", Decls.newMapType(Decls.Uint, Decls.Int)),
                    Decls.newVar("flags", Decls.newMapType(Decls.Bool, Decls.Int)),
                    Decls.newVar(
                        "lists", Decls.newMapType(Decls.String, Decls.newListType(Decls.Int))),
                    Decls.newVar(
                        "maps",
                        Decls.newMapType(Decls.String, Decls.newMapType(Decls.String, Decls.Uint))),
                    Decls.newVar(
                        "wrappers",
                        Decls.newMapType(Decls.String, Decls.newWrapperType(Decls.Int))),
                    Decls.newVar("xs", Decls.newListType(Decls.Int)),
                    Decls.newVar("name", Decls.String),
                    Decls.newVar("i", Decls.Int),
                    Decls.newVar("u", Decls.Uint))));
    Map<String, Object> byName = new HashMap<>();
    Map<Object, Object> byInt = new HashMap<>();
    Map<Object, Object> byUint = new HashMap<>();
    Map<String, Object> lists = new HashMap<>();
    Map<String, Object> maps = new HashMap<>();
    Map<String, Object> wrappers = new HashMap<>();
    for (int i = 0; i < 100; i++) {
      byName.put("k" + i, (long) i);
      byInt.put(i, "v" + i);
      byUint.put(ULong.valueOf(i), i);
      lists.put("k" + i, new long[] {i});
      maps.put("k" + i, Map.of("x", (long) i));
      wrappers.put("k" + i, i == 2 ? null : i);
    }
    AtomicLong visited = new AtomicLong();
    Map<String, Object> input = new HashMap<>();
    input.put("byName", new CountingMap<>(byName, visited));
    input.put("byInt", new CountingMap<>(byInt, visited));
    input.put("byUint", new CountingMap<>(byUint, visited));
    input.put("flags", new CountingMap<>(Map.of(true, 1L), visited));
    input.put("lists", new CountingMap<>(lists, visited));
    input.put("maps", new CountingMap<>(maps, visited));
    input.put("wrappers", new CountingMap<>(wrappers, visited));
    input.put("xs", List.of(1L, 2L));
    input.put("name", "k1");
    input.put("i", 1L);
    input.put("u", ULong.valueOf(1));

    for (EvalOption[] options :
        new EvalOption[][] {
          {},
          {OptDisableNativeEval},
          {EvalOption.OptOptimize},
          {OptPartialEval},
          {EvalOption.OptTrackState},
          {EvalOption.OptExhaustiveEval}
        }) {
      for (String expression :
          List.of(
              "byName.k1 == 1u",
              "byName['k1'] == 1u",
              "byName[name] == 1u",
              "type(byName.k1) == uint",
              "xs.all(x, byName.k1 == 1u)",
              "byInt[1] == 'v1'",
              "byInt[i] == 'v1'",
              "byUint[1u] == 1",
              "byUint[u] == 1",
              "flags[true] == 1",
              "lists[name].size() == 1",
              "lists.k1[0] == 1",
              "maps.k1.x == 1u",
              "type(maps[name]['x']) == uint",
              "wrappers.k1 == 1",
              "wrappers['k2'] == null")) {
        visited.set(0);
        assertThat(env.program(compile(env, expression), evalOptions(options)).eval(input).getVal())
            .as("%s with %s", expression, List.of(options))
            .isEqualTo(BoolT.True);
        assertThat(visited).as("%s with %s", expression, List.of(options)).hasValue(0);
      }
      for (String expression :
          List.of("byName.missing", "byName['missing']", "byInt[1000]", "byUint[1000u]")) {
        visited.set(0);
        Val missing =
            env.program(compile(env, expression), evalOptions(options)).eval(input).getVal();
        assertThat(missing)
            .as("%s with %s", expression, List.of(options))
            .isInstanceOf(Err.class)
            .asString()
            .contains("no such key");
        assertThat(visited).as("%s with %s", expression, List.of(options)).hasValue(0);
      }
      // CEL compares numeric keys of different types.
      for (String expression :
          List.of(
              "byInt[dyn(1u)] == 'v1'",
              "byInt[dyn(1.0)] == 'v1'",
              "byUint[dyn(1)] == 1",
              "dyn(1u) in byInt && dyn(1.0) in byInt && dyn(1) in byUint",
              "!(dyn(1.5) in byInt) && !(dyn('k1') in byInt)",
              "name in byName && !('missing' in byName)",
              "has(byName.k1) && !has(byName.missing)",
              "size(byName) == 100",
              "byName == byName")) {
        assertThat(env.program(compile(env, expression), evalOptions(options)).eval(input).getVal())
            .as("%s with %s", expression, List.of(options))
            .isEqualTo(BoolT.True);
      }
    }
    // State tracking and exhaustive evaluation can observe the operand of these operations.
    for (EvalOption[] options :
        new EvalOption[][] {
          {}, {OptDisableNativeEval}, {EvalOption.OptOptimize}, {OptPartialEval}
        }) {
      for (String expression :
          List.of(
              "has(byName.k1) && !has(byName.missing)",
              "name in byName && 'k1' in byName && !('missing' in byName)",
              "xs.all(x, x in byInt)",
              "i in byInt && u in byUint && !(1000u in byUint)",
              "true in flags && !(false in flags)",
              "name in lists && name in maps && 'k2' in wrappers")) {
        visited.set(0);
        assertThat(env.program(compile(env, expression), evalOptions(options)).eval(input).getVal())
            .as("%s with %s", expression, List.of(options))
            .isEqualTo(BoolT.True);
        assertThat(visited).as("%s with %s", expression, List.of(options)).hasValue(0);
      }
    }
  }

  @Test
  void membershipReportsTheErrorsOfTheMap() {
    Env env =
        newCustomEnv(
            ProtoTypeRegistry.newExactAggregateRegistry(),
            List.of(
                Library.StdLib(),
                declarations(
                    Decls.newVar("m", Decls.newMapType(Decls.Int, Decls.Int)),
                    Decls.newVar("k", Decls.Int))));
    Map<Object, Object> equalKeys = new HashMap<>();
    equalKeys.put(1L, 1L);
    equalKeys.put(1, 1L);
    for (String expression : List.of("k in m", "1 in m", "k in m || 1 / 0 == 1", "m[k] == 1")) {
      assertThat(assertEnabledDisabled(env, expression, Map.of("m", equalKeys, "k", 1L)))
          .as(expression)
          .isInstanceOf(Err.class);
    }
    assertThat(assertEnabledDisabled(env, "k in m || true", Map.of("m", equalKeys, "k", 1L)))
        .isEqualTo(BoolT.True);
    assertThat(assertEnabledDisabled(env, "1 / 0 in m", Map.of("m", Map.of(1L, 1L), "k", 1L)))
        .isInstanceOf(Err.class);
    assertThat(assertEnabledDisabled(env, "k in m", Map.of("m", "text", "k", 1L)))
        .isInstanceOf(Err.class);
  }

  @SuppressWarnings("IdentityHashMapUsage")
  @Test
  void identityMapsFindEqualKeys() {
    List<EnvOption> options =
        List.of(
            Library.StdLib(),
            declarations(
                Decls.newVar("m", Decls.newMapType(Decls.String, Decls.Int)),
                Decls.newVar("byInt", Decls.newMapType(Decls.Int, Decls.Int)),
                Decls.newVar("name", Decls.String)));
    Map<Object, Object> map = new IdentityHashMap<>();
    map.put(new String(new char[] {'a'}), 1L);
    Map<Object, Object> byInt = new IdentityHashMap<>();
    byInt.put(1_000_000, 1L);
    Map<String, Object> input = Map.of("m", map, "byInt", byInt, "name", "a");
    for (Env env :
        List.of(
            newCustomEnv(ProtoTypeRegistry.newExactAggregateRegistry(), options),
            newCustomEnv(ProtoTypeRegistry.newRegistry(), options))) {
      for (String expression :
          List.of(
              "'a' in m",
              "!('b' in m)",
              "m.a == 1",
              "m['a'] == 1",
              "m[name] == 1",
              "m == {'a': 1}",
              "['a'].all(k, k in m && m[k] == 1)",
              "1000000 in byInt",
              "byInt[1000000] == 1")) {
        assertThat(assertEnabledDisabled(env, expression, input))
            .as(expression)
            .isEqualTo(BoolT.True);
      }
    }
  }

  private static Val assertEnabledDisabled(Env env, String expression, Map<String, Object> input) {
    Ast ast = compile(env, expression);
    Val enabled = env.program(ast).eval(input).getVal();
    assertEquivalent(
        enabled, env.program(ast, evalOptions(OptDisableNativeEval)).eval(input).getVal());
    return enabled;
  }

  @Test
  void selectedMapEntriesOfAnotherTypeAreErrors() {
    Env env =
        newCustomEnv(
            ProtoTypeRegistry.newExactAggregateRegistry(),
            List.of(
                Library.StdLib(),
                declarations(
                    Decls.newVar("m", Decls.newMapType(Decls.String, Decls.Int)),
                    Decls.newVar("name", Decls.String))));
    Map<String, Object> input = Map.of("m", Map.of("a", "text"), "name", "a");
    for (String expression : List.of("m.a == 1", "m['a'] == 1", "m[name] == 1", "m.a")) {
      for (EvalOption[] options :
          new EvalOption[][] {
            {},
            {OptDisableNativeEval},
            {EvalOption.OptOptimize},
            {OptPartialEval},
            {EvalOption.OptTrackState}
          }) {
        assertThat(env.program(compile(env, expression), evalOptions(options)).eval(input).getVal())
            .as("%s with %s", expression, List.of(options))
            .isInstanceOf(Err.class)
            .asString()
            .contains("incompatible");
      }
    }
  }

  @Test
  void unknownPatternsOnFieldsNeedPartialEvaluation() {
    TestAllTypes message =
        TestAllTypes.newBuilder().addRepeatedInt64(7).putMapStringString("k", "v").build();
    Object input =
        partialVars(
            Map.of("msg", message),
            attributePattern("msg").qualString("repeated_int64"),
            attributePattern("msg").qualString("map_string_string"));
    for (Env env : List.of(exactEnv(), generalEnv())) {
      for (String expression :
          List.of(
              "7 in msg.repeated_int64",
              "size(msg.repeated_int64) == 1",
              "msg.map_string_string['k'] == 'v'")) {
        Ast ast = compile(env, expression);
        for (EvalOption[] options :
            new EvalOption[][] {
              {}, {OptDisableNativeEval}, {EvalOption.OptOptimize}, {EvalOption.OptTrackState}
            }) {
          assertThat(env.program(ast, evalOptions(options)).eval(input).getVal())
              .as("%s with %s", expression, List.of(options))
              .isEqualTo(BoolT.True);
        }
      }
    }
  }

  @Test
  void fieldsOfUnknownMessagesAreUnknown() {
    for (TypeRegistry registry :
        List.of(
            ProtoTypeRegistry.newExactAggregateRegistry(TestAllTypes.getDefaultInstance()),
            ProtoTypeRegistry.newRegistry(TestAllTypes.getDefaultInstance()))) {
      Env env =
          newCustomEnv(
              registry,
              List.of(
                  Library.StdLib(),
                  declarations(
                      Decls.newVar(
                          "msg",
                          Decls.newObjectType(TestAllTypes.getDescriptor().getFullName())))));
      for (String expression :
          List.of("msg.repeated_int64", "msg.map_string_string", "msg.repeated_int64[0]")) {
        Ast ast = env.compile(expression).getAst();
        for (EvalOption[] options :
            new EvalOption[][] {{}, {OptDisableNativeEval}, {OptTrackState}, {OptPartialEval}}) {
          assertThat(
                  env.program(ast, evalOptions(options))
                      .eval(Map.of("msg", UnknownT.unknownOf(77)))
                      .getVal())
              .describedAs(expression)
              .isEqualTo(UnknownT.unknownOf(77));
        }
      }
    }
  }

  @Test
  void rejectedListRepresentationsFailBeforeIndexBounds() {
    Env env =
        newCustomEnv(
            ProtoTypeRegistry.newExactAggregateRegistry(),
            List.of(
                Library.StdLib(),
                declarations(
                    Decls.newVar("xs", Decls.newListType(Decls.Int)),
                    Decls.newVar("ns", Decls.newListType(Decls.Null)))));
    Map<String, Object> input = Map.of("xs", new Val[] {IntT.intOf(1)}, "ns", new Val[] {null});
    for (String expression : List.of("xs[0]", "xs[5]", "ns[0]")) {
      Ast ast = compile(env, expression);
      Val established = env.program(ast, evalOptions(OptDisableNativeEval)).eval(input).getVal();
      assertThat(established).isInstanceOf(Err.class);
      assertEquivalent(env.program(ast).eval(input).getVal(), established);
    }
  }

  private static Env exactEnv() {
    TypeRegistry registry =
        ProtoTypeRegistry.newExactAggregateRegistry(TestAllTypes.getDefaultInstance());
    return newCustomEnv(
        registry,
        List.of(
            Library.StdLib(),
            declarations(
                Decls.newVar("msg", Decls.newObjectType(TYPE)),
                Decls.newVar("index", Decls.Int),
                Decls.newVar("expected", Decls.Int),
                Decls.newVar("key", Decls.String),
                Decls.newVar("suffix", Decls.String))));
  }

  private static Env generalEnv() {
    TypeRegistry registry = ProtoTypeRegistry.newRegistry(TestAllTypes.getDefaultInstance());
    return newCustomEnv(
        registry,
        List.of(
            Library.StdLib(),
            declarations(
                Decls.newVar("msg", Decls.newObjectType(TYPE)),
                Decls.newVar("expected", Decls.Int))));
  }

  private static Val assertThreeWayEquivalent(
      Env exact, Env general, String expression, Map<String, Object> input) {
    Ast exactAst = compile(exact, expression);
    Val nativeValue = exact.program(exactAst).eval(input).getVal();
    Val disabledValue =
        exact.program(exactAst, evalOptions(OptDisableNativeEval)).eval(input).getVal();
    Val generalValue = general.program(compile(general, expression)).eval(input).getVal();
    assertEquivalent(nativeValue, disabledValue);
    assertEquivalent(nativeValue, generalValue);
    return nativeValue;
  }

  private static Val assertPartialEquivalent(Env exact, String expression, Object input) {
    Ast ast = compile(exact, expression);
    Val nativeValue = exact.program(ast, evalOptions(OptPartialEval)).eval(input).getVal();
    Val disabledValue =
        exact.program(ast, evalOptions(OptPartialEval, OptDisableNativeEval)).eval(input).getVal();
    assertEquivalent(nativeValue, disabledValue);
    return nativeValue;
  }

  private static Ast compile(Env env, String expression) {
    Env.AstIssuesTuple compiled = env.compile(expression);
    assertThat(compiled.hasIssues()).as(compiled.getIssues().toString()).isFalse();
    return compiled.getAst();
  }

  private static void assertEquivalent(Val nativeValue, Val disabledValue) {
    assertThat(nativeValue.getClass()).isEqualTo(disabledValue.getClass());
    assertThat(nativeValue.type()).isEqualTo(disabledValue.type());
    assertThat(nativeValue.toString()).isEqualTo(disabledValue.toString());
    if (nativeValue instanceof Err nativeError && disabledValue instanceof Err disabledError) {
      assertThat(nativeError.hasCause()).isEqualTo(disabledError.hasCause());
      if (nativeError.hasCause()) {
        assertThat(nativeError.getCause().getClass())
            .isEqualTo(disabledError.getCause().getClass());
        assertThat(nativeError.getCause().getMessage())
            .isEqualTo(disabledError.getCause().getMessage());
      }
      return;
    }
    if (!(nativeValue instanceof UnknownT)) {
      assertThat(nativeValue.value()).isEqualTo(disabledValue.value());
    }
  }
}
