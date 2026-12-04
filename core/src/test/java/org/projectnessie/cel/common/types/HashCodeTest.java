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
package org.projectnessie.cel.common.types;

import static org.assertj.core.api.Assertions.assertThat;
import static org.projectnessie.cel.common.types.BoolT.False;
import static org.projectnessie.cel.common.types.BoolT.True;
import static org.projectnessie.cel.common.types.DoubleT.doubleOf;
import static org.projectnessie.cel.common.types.DurationT.durationOf;
import static org.projectnessie.cel.common.types.IntT.intOf;
import static org.projectnessie.cel.common.types.OptionalT.OptionalType;
import static org.projectnessie.cel.common.types.StringT.stringOf;
import static org.projectnessie.cel.common.types.TimestampT.timestampOf;
import static org.projectnessie.cel.common.types.UintT.uintOf;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.projectnessie.cel.common.types.ref.Type;
import org.projectnessie.cel.common.types.ref.TypeDescription;
import org.projectnessie.cel.common.types.ref.Val;

/**
 * The hash codes of values must keep their previous {@link Objects#hash} values: CEL map and set
 * iteration order depends on them.
 */
class HashCodeTest {

  @Test
  void bool() {
    for (BoolT value : new BoolT[] {True, False}) {
      assertThat(value.hashCode()).isEqualTo(Objects.hash(value.value().hashCode(), value.value()));
    }
  }

  @Test
  void duration() {
    for (DurationT value : new DurationT[] {durationOf("0s"), durationOf("-1.5s")}) {
      assertThat(value.hashCode()).isEqualTo(Objects.hash(value.value().hashCode(), value.value()));
      assertThat(value.hashCode())
          .isEqualTo(durationOf((java.time.Duration) value.value()).hashCode());
    }
  }

  @Test
  void timestamp() {
    for (TimestampT value :
        new TimestampT[] {
          timestampOf("1970-01-01T00:00:00Z"), timestampOf("2026-12-04T10:11:12Z")
        }) {
      assertThat(value.hashCode()).isEqualTo(Objects.hash(value.value().hashCode(), value.value()));
    }
  }

  @Test
  void optional() {
    assertThat(OptionalT.none().hashCode()).isEqualTo(Objects.hash(OptionalType));
    for (Val value : new Val[] {intOf(42), stringOf("x"), True}) {
      assertThat(OptionalT.of(value).hashCode()).isEqualTo(Objects.hash(OptionalType, value));
      assertThat(OptionalT.of(value).hashCode()).isEqualTo(OptionalT.of(value).hashCode());
    }
  }

  @Test
  void object() {
    TestObject withNulls = new TestObject("v", null, null);
    assertThat(withNulls.hashCode()).isEqualTo(Objects.hash("v".hashCode(), "v", null, null));
    TestObject full = new TestObject(42L, null, TypeT.TypeType);
    assertThat(full.hashCode())
        .isEqualTo(Objects.hash(Long.valueOf(42L).hashCode(), 42L, null, TypeT.TypeType));
  }

  /** {@link HashMap} orders keys with equal hash codes if their class is comparable to itself. */
  @Test
  void stringOrderIsConsistentWithEquality() {
    List<StringT> values =
        List.of(stringOf(""), stringOf("Aa"), stringOf("BB"), stringOf("Aa"), stringOf("b"));
    for (StringT left : values) {
      for (StringT right : values) {
        int order = left.compareTo(right);
        assertThat(order == 0).describedAs("%s, %s", left, right).isEqualTo(left.equals(right));
        assertThat(intOf(Integer.signum(order))).isEqualTo(left.compare(right));
      }
    }
    assertThat(StringT.class.getGenericInterfaces())
        .extracting(Object::toString)
        .contains("java.lang.Comparable<" + StringT.class.getName() + ">");
  }

  /**
   * Equal numbers of different types must find each other, also among many keys with the same hash
   * code. {@link HashMap} would miss them if the number types were {@link Comparable}.
   */
  @Test
  void equalNumbersOfDifferentTypesAreTheSameKey() {
    int hash = intOf(1L << 40).hashCode();
    List<Long> numbers = new ArrayList<>();
    for (int high = 0x42700000; numbers.size() < 40; high++) {
      double number = Double.longBitsToDouble(((long) high << 32) | ((high ^ hash) & 0xffffffffL));
      if ((long) number == number) {
        numbers.add((long) number);
      }
    }
    Map<Val, Long> map = new HashMap<>();
    for (long number : numbers) {
      Val key = map.size() % 2 == 0 ? intOf(number) : uintOf(number);
      assertThat(key.hashCode()).isEqualTo(hash);
      map.put(key, number);
    }

    for (long number : numbers) {
      assertThat(map.get(intOf(number))).isEqualTo(number);
      assertThat(map.get(uintOf(number))).isEqualTo(number);
      assertThat(map.get(doubleOf(number))).isEqualTo(number);
    }
  }

  private static final class TestObject extends ObjectT {
    TestObject(Object value, TypeDescription typeDesc, Type typeValue) {
      super(null, value, typeDesc, typeValue);
    }

    @Override
    public Val isSet(Val field) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Val get(Val index) {
      throw new UnsupportedOperationException();
    }

    @Override
    @SuppressWarnings("removal")
    public <T> T convertToNative(Class<T> typeDesc) {
      throw new UnsupportedOperationException();
    }
  }
}
