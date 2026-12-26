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
import static org.projectnessie.cel.common.types.Err.newErr;
import static org.projectnessie.cel.common.types.StringT.stringOf;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.projectnessie.cel.common.types.pb.DefaultTypeAdapter;
import org.projectnessie.cel.common.types.ref.BaseVal;
import org.projectnessie.cel.common.types.ref.Type;
import org.projectnessie.cel.common.types.ref.Val;
import org.projectnessie.cel.common.types.traits.Lister;
import org.projectnessie.cel.common.types.traits.Mapper;

/** Lists and maps of a host need not extend {@link ListT} or {@link MapT}. */
class CustomAggregatesTest {

  @Test
  void lists() {
    Val custom = new CustomList(list(1L, 2L));
    for (Val equal : List.of(list(1L, 2L), list(1.0, 2.0), new CustomList(list(1L, 2L)))) {
      assertThat(equal.equal(custom)).isSameAs(True);
      assertThat(custom.equal(equal)).isSameAs(True);
    }
    for (Val other : List.of(list(1L), list(1L, 3L), list(), stringOf("a"))) {
      assertThat(other.equal(custom)).isSameAs(False);
      assertThat(custom.equal(other)).isSameAs(False);
    }
    assertThat(list(list(1L, 2L)).equal(list(custom))).isSameAs(True);
    assertThat(list(custom).equal(list(list(1L, 2L)))).isSameAs(True);
  }

  @Test
  void maps() {
    Val custom = new CustomMap(map("a", 1L));
    for (Val equal : List.of(map("a", 1L), map("a", 1.0), new CustomMap(map("a", 1L)))) {
      assertThat(equal.equal(custom)).isSameAs(True);
      assertThat(custom.equal(equal)).isSameAs(True);
    }
    for (Val other : List.of(map("a", 2L), map("b", 1L), stringOf("a"))) {
      assertThat(other.equal(custom)).isSameAs(False);
      assertThat(custom.equal(other)).isSameAs(False);
    }
    assertThat(list(map("a", 1L)).equal(list(custom))).isSameAs(True);
  }

  @Test
  void errorsAndUnknowns() {
    for (Val operand : List.of(newErr("failed"), UnknownT.unknownOf(1L))) {
      assertThat(list(1L).equal(operand)).isSameAs(operand);
      assertThat(map("a", 1L).equal(operand)).isSameAs(operand);
    }
  }

  @Test
  void javaEquality() {
    // A list or map of a host defines its own hash code.
    assertThat(list(1L).equals(new CustomList(list(1L)))).isFalse();
    assertThat(map("a", 1L).equals(new CustomMap(map("a", 1L)))).isFalse();
    assertThat(list(1L)).isEqualTo(list(1L));
    assertThat(map("a", 1L)).isEqualTo(map("a", 1L));
  }

  private static Lister list(Object... elements) {
    return (Lister) DefaultTypeAdapter.Instance.nativeToValue(List.of(elements));
  }

  private static Mapper map(String key, Object value) {
    return (Mapper) DefaultTypeAdapter.Instance.nativeToValue(Map.of(key, value));
  }

  private static class CustomList extends BaseVal implements Lister {
    private final Lister elements;

    CustomList(Lister elements) {
      this.elements = elements;
    }

    @Override
    public Val equal(Val other) {
      return other instanceof Lister ? elements.equal(other) : False;
    }

    @Override
    public Val add(Val other) {
      return elements.add(other);
    }

    @Override
    public Val contains(Val value) {
      return elements.contains(value);
    }

    @Override
    public Val get(Val index) {
      return elements.get(index);
    }

    @Override
    public IteratorT iterator() {
      return elements.iterator();
    }

    @Override
    public Val size() {
      return elements.size();
    }

    @Override
    @SuppressWarnings("removal")
    public <T> T convertToNative(Class<T> typeDesc) {
      return elements.convertToNative(typeDesc);
    }

    @Override
    public Val convertToType(Type typeValue) {
      return elements.convertToType(typeValue);
    }

    @Override
    public Type type() {
      return ListT.ListType;
    }

    @Override
    public Object value() {
      return elements.value();
    }
  }

  private static class CustomMap extends BaseVal implements Mapper {
    private final Mapper entries;

    CustomMap(Mapper entries) {
      this.entries = entries;
    }

    @Override
    public Val equal(Val other) {
      return other instanceof Mapper ? entries.equal(other) : False;
    }

    @Override
    public Val find(Val key) {
      return entries.find(key);
    }

    @Override
    public Val contains(Val value) {
      return entries.contains(value);
    }

    @Override
    public Val get(Val index) {
      return entries.get(index);
    }

    @Override
    public IteratorT iterator() {
      return entries.iterator();
    }

    @Override
    public Val size() {
      return entries.size();
    }

    @Override
    @SuppressWarnings("removal")
    public <T> T convertToNative(Class<T> typeDesc) {
      return entries.convertToNative(typeDesc);
    }

    @Override
    public Val convertToType(Type typeValue) {
      return entries.convertToType(typeValue);
    }

    @Override
    public Type type() {
      return MapT.MapType;
    }

    @Override
    public Object value() {
      return entries.value();
    }
  }
}
