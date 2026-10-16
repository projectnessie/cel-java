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

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.projectnessie.cel.EnvOption.declarations;
import static org.projectnessie.cel.EvalOption.OptDisableNativeEval;
import static org.projectnessie.cel.EvalOption.OptOptimize;
import static org.projectnessie.cel.Library.StdLib;
import static org.projectnessie.cel.ProgramOption.evalOptions;
import static org.projectnessie.cel.checker.Decls.Double;
import static org.projectnessie.cel.checker.Decls.Int;
import static org.projectnessie.cel.checker.Decls.String;
import static org.projectnessie.cel.checker.Decls.Uint;
import static org.projectnessie.cel.checker.Decls.newListType;
import static org.projectnessie.cel.checker.Decls.newMapType;
import static org.projectnessie.cel.checker.Decls.newObjectType;
import static org.projectnessie.cel.checker.Decls.newVar;

import com.google.api.expr.v1alpha1.Type;
import com.google.protobuf.DynamicMessage;
import com.google.protobuf.Message;
import dev.cel.expr.conformance.proto3.TestAllTypes;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.projectnessie.cel.common.ULong;
import org.projectnessie.cel.common.types.Err;
import org.projectnessie.cel.common.types.pb.ProtoTypeRegistry;
import org.projectnessie.cel.common.types.ref.Val;

/**
 * Results of operations on lists and maps, with fixed expected values. Tests that only compare two
 * plans do not notice an error that both have.
 */
class AggregateResultsTest {
  private static final Type LISTS = newListType(newListType(Int));
  private static final ResourceLimits LIMITS =
      ResourceLimits.newBuilder().elapsedTimeLimit(Duration.ofDays(1)).build();
  private static final Type MESSAGE = newObjectType(TestAllTypes.getDescriptor().getFullName());

  static Stream<Arguments> protobufMaps() {
    TestAllTypes one = TestAllTypes.newBuilder().putMapInt32Int32(1, 1).build();
    TestAllTypes otherValue = TestAllTypes.newBuilder().putMapInt32Int32(1, 5).build();
    TestAllTypes more =
        TestAllTypes.newBuilder().putMapInt32Int32(1, 1).putMapInt32Int32(2, 2).build();
    TestAllTypes unsigned = TestAllTypes.newBuilder().putMapUint32Uint64(1, 1L).build();
    TestAllTypes text = TestAllTypes.newBuilder().putMapInt32String(1, "a").build();
    return Stream.of(
        // A key outside of the range of the field type is not the truncated key.
        arguments("a.map_int32_int32[1] == 1", Map.of("a", one), true),
        arguments("a.map_int32_int32[4294967297] == 1", Map.of("a", one), "no such key"),
        arguments("4294967297 in a.map_int32_int32", Map.of("a", one), false),
        arguments("a.map_uint32_uint64[1u] == 1u", Map.of("a", unsigned), true),
        arguments("a.map_uint32_uint64[4294967297u] == 1u", Map.of("a", unsigned), "no such key"),
        arguments("a.map_int32_string[1] == 'a'", Map.of("a", text), true),
        arguments("a.map_int32_int32 == b.map_int32_int32", Map.of("a", one, "b", one), true),
        arguments("a.map_int32_int32 == b.map_int32_int32", Map.of("a", one, "b", more), false),
        arguments("a.map_int32_int32 == b.map_int32_int32", Map.of("a", more, "b", one), false),
        arguments(
            "a.map_int32_int32 == b.map_int32_int32", Map.of("a", one, "b", otherValue), false));
  }

  @ParameterizedTest
  @MethodSource
  void protobufMaps(String expression, Map<String, Message> generated, Object expected)
      throws Exception {
    Map<String, Object> dynamic = new HashMap<>();
    for (Map.Entry<String, Message> message : generated.entrySet()) {
      dynamic.put(
          message.getKey(),
          DynamicMessage.parseFrom(
              TestAllTypes.getDescriptor(), message.getValue().toByteString()));
    }
    Map<String, Type> types = Map.of("a", MESSAGE, "b", MESSAGE);
    for (boolean exact : new boolean[] {false, true}) {
      assertResult(exact, types, expression, new HashMap<>(generated), expected);
      assertResult(exact, types, expression, dynamic, expected);
    }
  }

  static Stream<Arguments> exactContract() {
    return Stream.of(
        arguments("size(ld) == 1", Map.of("ld", new long[] {1L}), "exact aggregate"),
        arguments("mi[1] == 'a'", Map.of("mi", Map.of(1L, "a", 1, "b")), "repeated key"));
  }

  @ParameterizedTest
  @MethodSource
  void exactContract(String expression, Map<String, Object> input, Object expected) {
    assertResult(
        true,
        Map.of("ld", newListType(Double), "mi", newMapType(Int, String)),
        expression,
        input,
        expected);
  }

  static Stream<Arguments> lists() {
    int[] ints = {1, 2, 3};
    int[] longer = {1, 2, 3, 4};
    int[] different = {1, 9, 3};
    return Stream.of(
        arguments("[u, 2u][0] == 1u", Map.of("u", ULong.valueOf(1L)), true),
        arguments("[u, 2u][1] == 2u", Map.of("u", ULong.valueOf(1L)), true),
        arguments("a == b", Map.of("a", ints, "b", ints.clone()), true),
        arguments("a == b", Map.of("a", ints, "b", longer), false),
        arguments("a == b", Map.of("a", longer, "b", ints), false),
        arguments("a != b", Map.of("a", ints, "b", longer), true),
        arguments("a == b", Map.of("a", ints, "b", different), false));
  }

  @ParameterizedTest
  @MethodSource
  void lists(String expression, Map<String, Object> input, Object expected) {
    Map<String, Type> types = Map.of("u", Uint, "a", newListType(Int), "b", newListType(Int));
    assertResult(false, types, expression, input, expected);
    assertResult(true, types, expression, input, expected);
  }

  static Stream<Arguments> maps() {
    Map<String, Long> one = Map.of("a", 1L);
    Map<String, Long> two = Map.of("a", 1L, "b", 2L);
    return Stream.of(
        arguments("m == n", Map.of("m", two, "n", Map.of("b", 2L, "a", 1L)), true),
        arguments("m == n", Map.of("m", one, "n", two), false),
        arguments("m == n", Map.of("m", two, "n", one), false),
        arguments("m != n", Map.of("m", one, "n", two), true),
        arguments("m == n", Map.of("m", one, "n", Map.of("a", 2L)), false),
        arguments("m == n", Map.of("m", one, "n", Map.of("b", 1L)), false));
  }

  @ParameterizedTest
  @MethodSource
  void maps(String expression, Map<String, Object> input, Object expected) {
    Map<String, Type> types = Map.of("m", newMapType(String, Int), "n", newMapType(String, Int));
    assertResult(false, types, expression, input, expected);
    assertResult(true, types, expression, input, expected);
  }

  static Stream<Arguments> loops() {
    ULong two = ULong.valueOf(2L);
    ULong nine = ULong.valueOf(9L);
    double[] doubles = LongStream.range(0, 25).asDoubleStream().toArray();
    List<Map<String, Long>> maps = List.of(Map.of("a", 1L), Map.of("a", 2L));
    return Stream.of(
        arguments(true, "lu.map(x, x)[1] == 2u", Map.of("lu", new long[] {1, 2, 3}), true),
        arguments(true, "lu.map(x, x)[2] == 3u", Map.of("lu", new long[] {1, 2, 3}), true),
        arguments(
            true, "lu.exists(x, x == u)", Map.of("lu", new long[] {1, 2, 3}, "u", nine), false),
        arguments(true, "lu.exists(x, x == u)", Map.of("lu", new Long[] {1L, 2L}, "u", two), true),
        arguments(true, "lm.exists(q, {'z': q}.z.a == 2)", Map.of("lm", maps), true),
        arguments(false, "lm.exists(q, {'z': q}.z.a == 2)", Map.of("lm", maps), true),
        // A predicate can read the accumulator of the macro.
        arguments(false, "li.exists(x, __result__)", Map.of("li", new long[] {1, 2}), false),
        arguments(
            false, "li.exists_one(x, __result__ == 0)", Map.of("li", new long[] {1, 2}), true),
        // The general registry accepts values of another type.
        arguments(false, "li.map(x, x).exists(y, y == 2)", Map.of("li", doubles), true),
        arguments(false, "li.map(x, x != 99, x).exists(y, y == 2)", Map.of("li", doubles), true),
        arguments(false, "li.map(x, x != 99, x).exists(y, y == 24)", Map.of("li", doubles), true));
  }

  @ParameterizedTest
  @MethodSource
  void loops(boolean exact, String expression, Map<String, Object> input, Object expected) {
    Map<String, Type> types =
        Map.of(
            "u",
            Uint,
            "lu",
            newListType(Uint),
            "li",
            newListType(Int),
            "lm",
            newListType(newMapType(String, Int)));
    assertResult(exact, types, expression, input, expected);
  }

  static Stream<Arguments> concatenatedLists() {
    Object[] array = {List.of(1L, 2L), List.of(3L, 4L)};
    Collection<Object> collection = new ArrayDeque<>(List.of(array));
    long[] unsigned = {1, 2, 3};
    return Stream.of(
        arguments("(ll + ll)[1] == [3, 4]", Map.of("ll", array), true),
        arguments("(ll + ll)[1] == [3, 4]", Map.of("ll", collection), true),
        arguments("(ll + ll)[2] == [1, 2]", Map.of("ll", array), true),
        arguments("(ll + ll)[3] == [3, 4]", Map.of("ll", collection), true),
        arguments("(lm + lm).exists(q, q.a == 2)", Map.of("lm", List.of(Map.of("a", 2L))), true),
        arguments("u in (lu + lu)", Map.of("lu", unsigned, "u", ULong.valueOf(9L)), false),
        arguments("u in (lu + lu)", Map.of("lu", unsigned, "u", ULong.valueOf(3L)), true));
  }

  @ParameterizedTest
  @MethodSource
  void concatenatedLists(String expression, Map<String, Object> input, Object expected) {
    Map<String, Type> types =
        Map.of(
            "u",
            Uint,
            "lu",
            newListType(Uint),
            "ll",
            LISTS,
            "lm",
            newListType(newMapType(String, Int)));
    assertResult(true, types, expression, input, expected);
  }

  /** {@code expected} is the result, or a part of the message of the expected error. */
  private static void assertResult(
      boolean exact,
      Map<String, Type> types,
      String expression,
      Map<String, Object> input,
      Object expected) {
    TestAllTypes message = TestAllTypes.getDefaultInstance();
    Env env =
        Env.newCustomEnv(
            exact
                ? ProtoTypeRegistry.newExactAggregateRegistry(message)
                : ProtoTypeRegistry.newRegistry(message),
            List.of(
                StdLib(),
                declarations(
                    types.entrySet().stream()
                        .map(variable -> newVar(variable.getKey(), variable.getValue()))
                        .toList())));
    Env.AstIssuesTuple checked = env.compile(expression);
    assertThat(checked.hasIssues()).as(expression).isFalse();
    for (EvalOption[] options :
        new EvalOption[][] {
          {}, {OptOptimize}, {OptDisableNativeEval}, {OptOptimize, OptDisableNativeEval}
        }) {
      Program program = env.program(checked.getAst(), evalOptions(options));
      assertValue(program.eval(input).getVal(), expected, expression, exact, options);
      assertValue(
          program.evalCancelable(input, LIMITS).eval().getVal(),
          expected,
          expression,
          exact,
          options);
    }
  }

  private static void assertValue(
      Val value, Object expected, String expression, boolean exact, EvalOption... options) {
    if (expected instanceof String message) {
      assertThat(value)
          .as("%s, exact: %s, options: %s", expression, exact, List.of(options))
          .isInstanceOf(Err.class);
      assertThat(value.toString()).as(expression).contains(message);
    } else {
      assertThat(value.value())
          .as("%s, exact: %s, options: %s", expression, exact, List.of(options))
          .isEqualTo(expected);
    }
  }
}
