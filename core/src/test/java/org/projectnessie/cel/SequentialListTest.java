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
import static org.projectnessie.cel.EnvOption.container;
import static org.projectnessie.cel.EnvOption.declarations;
import static org.projectnessie.cel.EnvOption.types;
import static org.projectnessie.cel.EvalOption.OptDisableNativeEval;
import static org.projectnessie.cel.EvalOption.OptExhaustiveEval;
import static org.projectnessie.cel.EvalOption.OptTrackState;
import static org.projectnessie.cel.Library.StdLib;
import static org.projectnessie.cel.ProgramOption.evalOptions;
import static org.projectnessie.cel.checker.Decls.Int;
import static org.projectnessie.cel.checker.Decls.Uint;
import static org.projectnessie.cel.checker.Decls.newListType;
import static org.projectnessie.cel.checker.Decls.newVar;

import dev.cel.expr.conformance.proto3.TestAllTypes;
import java.util.Collection;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.LongStream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.projectnessie.cel.common.ULong;
import org.projectnessie.cel.common.types.pb.ProtoTypeRegistry;
import org.projectnessie.cel.common.types.ref.TypeRegistry;
import org.projectnessie.cel.common.types.ref.Val;
import org.projectnessie.cel.extension.MathLib;
import org.projectnessie.cel.extension.StringsLib;

/** A list without random access is read with its iterator, so that a pass takes linear time. */
class SequentialListTest {
  private static final int SIZE = 100;

  @ParameterizedTest
  @ValueSource(
      strings = {
        "xs.all(x, x >= 0)",
        "xs.exists_one(x, x == 5)",
        "size(xs.map(x, x + 1)) == 100",
        "size(xs.filter(x, x > 1)) == 98",
        "!(-1 in xs)",
        "xs == ys",
        "!(xs != ys)",
        "[xs] == [ys]",
        "xs + ys == ys + xs",
        "size(xs + [1]) == 101",
        "size([1] + xs) == 101",
        "size(us + us) == 200",
        "!(-1 in xs + xs)",
        "(xs + xs).all(x, x >= 0)",
        "size([xs, ys].map(l, l + [1])) == 2",
        "math.greatest(xs) == 99",
        "'%s'.format([xs]).startsWith('[0, 1, ')",
        "TestAllTypes{repeated_int64: xs}.repeated_int64 == ys",
        "TestAllTypes{repeated_uint32: us}.repeated_uint32 == us"
      })
  void everyPassUsesTheIterator(String expression) {
    AtomicInteger gets = new AtomicInteger();
    Map<String, Object> input =
        Map.of(
            "xs", new CountingList(gets, LongStream.range(0, SIZE).boxed().toList()),
            "ys", new CountingList(gets, LongStream.range(0, SIZE).boxed().toList()),
            "us",
                new CountingList(
                    gets, LongStream.range(0, SIZE).mapToObj(ULong::valueOf).toList()));
    for (TypeRegistry registry :
        List.of(ProtoTypeRegistry.newRegistry(), ProtoTypeRegistry.newExactAggregateRegistry())) {
      var env = env(registry);
      var checked = env.compile(expression);
      assertThat(checked.hasIssues()).as(() -> checked.getIssues().toString()).isFalse();
      for (var options :
          List.of(
              evalOptions(),
              evalOptions(OptDisableNativeEval),
              evalOptions(OptTrackState),
              evalOptions(OptExhaustiveEval))) {
        gets.set(0);
        Val result = env.program(checked.getAst(), options).eval(input).getVal();
        assertThat(result.value()).as(result::toString).isEqualTo(true);
        assertThat(gets).hasValue(0);
      }
    }
  }

  @ParameterizedTest
  @ValueSource(classes = {List.class, long[].class, com.google.protobuf.Value.class})
  void conversionUsesTheIterator(Class<?> target) {
    AtomicInteger gets = new AtomicInteger();
    var xs = new CountingList(gets, LongStream.range(0, SIZE).boxed().toList());
    var env = env(ProtoTypeRegistry.newRegistry());
    Val result = env.program(env.compile("xs").getAst()).eval(Map.of("xs", xs)).getVal();

    assertThat(env.getTypeAdapter().valueToNative(result, target)).isNotNull();
    assertThat(result.hashCode()).isEqualTo(result.hashCode());
    assertThat(gets).hasValue(0);
  }

  private static Env env(TypeRegistry registry) {
    return Env.newCustomEnv(
        registry,
        List.of(
            StdLib(),
            StringsLib.strings(),
            MathLib.math(),
            container("cel.expr.conformance.proto3"),
            types(TestAllTypes.getDefaultInstance()),
            declarations(
                newVar("xs", newListType(Int)),
                newVar("ys", newListType(Int)),
                newVar("us", newListType(Uint)))));
  }

  private static final class CountingList extends LinkedList<Object> {
    private final AtomicInteger gets;

    CountingList(AtomicInteger gets, Collection<?> values) {
      super(values);
      this.gets = gets;
    }

    @Override
    public Object get(int index) {
      gets.incrementAndGet();
      return super.get(index);
    }
  }
}
