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
package org.projectnessie.cel.common.types.pb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.projectnessie.cel.common.types.BoolT.True;
import static org.projectnessie.cel.common.types.IntT.intOf;
import static org.projectnessie.cel.common.types.ListT.newValArrayList;
import static org.projectnessie.cel.common.types.UintT.uintOf;

import com.google.protobuf.Any;
import com.google.protobuf.Descriptors.FieldDescriptor;
import com.google.protobuf.DynamicMessage;
import com.google.protobuf.Message;
import com.google.protobuf.UInt32Value;
import dev.cel.expr.conformance.proto2.TestAllTypes;
import dev.cel.expr.conformance.proto2.TestAllTypesExtensions;
import dev.cel.expr.conformance.proto2.TestRequired;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.projectnessie.cel.Env;
import org.projectnessie.cel.EnvOption;
import org.projectnessie.cel.checker.Decls;
import org.projectnessie.cel.common.types.Err;
import org.projectnessie.cel.common.types.ref.TypeAdapterSupport;
import org.projectnessie.cel.common.types.ref.TypeRegistry;
import org.projectnessie.cel.common.types.ref.Val;
import org.projectnessie.cel.extension.ProtoLib;

/** Evaluates expressions with values that Protobuf represents differently than CEL. */
class ProtoValuesTest {

  private static final String PACKAGE = "cel.expr.conformance.proto2";

  @ParameterizedTest
  @ValueSource(
      strings = {
        "m.single_uint32_wrapper == 3000000000u && m.single_uint32_wrapper < 4000000000u",
        "m.repeated_uint32_wrapper == [3000000000u]",
        "m.map_string_uint32_wrapper == {'a': 3000000000u}",
        "m.single_uint32 == 3000000000u && m.repeated_fixed32 == [4294967295u]",
        "TestAllTypes{single_uint32_wrapper: 4294967295u}.single_uint32_wrapper == 4294967295u",
        "TestAllTypes{single_uint32: 4294967295u}.single_uint32 == 4294967295u",
        "TestAllTypes{single_fixed32: 4294967295u}.single_fixed32 == 4294967295u",
        "TestAllTypes{repeated_uint32: [1u, 4294967295u]}.repeated_uint32 == [1u, 4294967295u]",
        "TestAllTypes{repeated_fixed32: [4294967295u]}.repeated_fixed32 == [4294967295u]",
        "TestAllTypes{single_uint32: dyn(5)}.single_uint32 == 5u",
        "google.protobuf.UInt32Value{value: 4294967295u} == 4294967295u"
      })
  void largeUint32Values(String expression) {
    TestAllTypes message =
        TestAllTypes.newBuilder()
            .setSingleUint32((int) 3_000_000_000L)
            .addRepeatedFixed32(-1)
            .setSingleUint32Wrapper(UInt32Value.of((int) 3_000_000_000L))
            .addRepeatedUint32Wrapper(UInt32Value.of((int) 3_000_000_000L))
            .putMapStringUint32Wrapper("a", UInt32Value.of((int) 3_000_000_000L))
            .setSingleAny(Any.pack(UInt32Value.of((int) 3_000_000_000L)))
            .build();
    assertForAllRepresentations(expression, message, True);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "TestAllTypes{single_uint32: 4294967296u}",
        "TestAllTypes{single_uint32: 18446744073709551615u}",
        "TestAllTypes{single_fixed32: 18446744073709551615u}",
        "TestAllTypes{repeated_uint32: [1u, 18446744073709551615u]}",
        "TestAllTypes{single_uint32: dyn(-1)}",
        "TestAllTypes{single_int32: dyn(18446744073709551615u)}",
        "TestAllTypes{standalone_enum: 4294967297}",
        "TestAllTypes{repeated_nested_enum: [1, 4294967297]}",
        "TestAllTypes{repeated_nested_enum: [2147483648]}",
        "TestAllTypes{map_string_enum: {'a': 4294967297}}",
        "google.protobuf.UInt32Value{value: 18446744073709551615u}",
        // A required field is missing.
        "TestRequired{}",
        "has(TestRequired{}.required_int32)",
        "[TestRequired{}]"
      })
  void invalidMessageLiterals(String expression) {
    for (TypeRegistry types : List.of(generatedTypes(), descriptorTypes())) {
      assertThat(eval(types, expression, TestAllTypes.getDefaultInstance()))
          .isInstanceOf(Err.class);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "TestAllTypes{map_string_struct: {'a': {'b': 1.0}}}.map_string_struct['a'].b == 1.0",
        "TestAllTypes{map_string_list_value: {'a': [1.0]}}.map_string_list_value['a'] == [1.0]",
        "TestAllTypes{repeated_struct: [{'b': 1.0}]}.repeated_struct[0].b == 1.0",
        "TestAllTypes{repeated_list_value: [[1.0], []]}.repeated_list_value == [[1.0], []]",
        "TestRequired{required_int32: 0}.required_int32 == 0"
      })
  void messageLiterals(String expression) {
    assertThat(eval(generatedTypes(), expression, TestAllTypes.getDefaultInstance()))
        .isSameAs(True);
  }

  @Test
  void uintToJavaInt() {
    TypeRegistry types = generatedTypes();
    for (long tooLarge : new long[] {-1L, Integer.MIN_VALUE, 1L << 31, Long.MIN_VALUE}) {
      Val uint = uintOf(tooLarge);
      assertThatThrownBy(() -> types.valueToNative(uint, Integer.class))
          .hasMessageContaining(Long.toUnsignedString(tooLarge));
      assertThatThrownBy(() -> TypeAdapterSupport.valueToInt(uint))
          .hasMessageContaining(Long.toUnsignedString(tooLarge));
      assertThatThrownBy(
              () -> types.valueToNative(newValArrayList(types, new Val[] {uint}), int[].class))
          .hasMessageContaining(Long.toUnsignedString(tooLarge));
    }
    assertThat(TypeAdapterSupport.valueToInt(uintOf(Integer.MAX_VALUE)))
        .isEqualTo(Integer.MAX_VALUE);
    assertThat(TypeAdapterSupport.valueToInt(intOf(Integer.MIN_VALUE)))
        .isEqualTo(Integer.MIN_VALUE);
    assertThatThrownBy(() -> TypeAdapterSupport.valueToInt(intOf(1L << 31)))
        .hasMessageContaining("2147483648");
  }

  private static TypeRegistry generatedTypes() {
    return ProtoTypeRegistry.newRegistry(
        TestAllTypes.getDefaultInstance(), TestRequired.getDefaultInstance());
  }

  private static TypeRegistry descriptorTypes() {
    ProtoTypeRegistry types = ProtoTypeRegistry.newRegistry();
    types.registerDescriptor(TestAllTypes.getDescriptor().getFile());
    types.registerDescriptor(TestAllTypesExtensions.getDescriptor().getFile());
    return types;
  }

  private static DynamicMessage dynamic(Message message) {
    DynamicMessage.Builder copy = DynamicMessage.newBuilder(message.getDescriptorForType());
    for (Map.Entry<FieldDescriptor, Object> field : message.getAllFields().entrySet()) {
      copy.setField(field.getKey(), dynamicValue(field.getValue()));
    }
    return copy.setUnknownFields(message.getUnknownFields()).build();
  }

  private static Object dynamicValue(Object value) {
    if (value instanceof List<?> list) {
      List<Object> copy = new ArrayList<>();
      list.forEach(element -> copy.add(dynamicValue(element)));
      return copy;
    }
    return value instanceof Message message ? dynamic(message) : value;
  }

  private static void assertForAllRepresentations(
      String expression, Message message, Val expected) {
    for (TypeRegistry types : List.of(generatedTypes(), descriptorTypes())) {
      for (Message m : List.of(message, dynamic(message))) {
        assertThat(eval(types, expression, m))
            .describedAs("%s with %s", expression, m.getClass().getSimpleName())
            .isSameAs(expected);
      }
    }
  }

  private static Val eval(TypeRegistry types, String expression, Message m) {
    return eval(types, expression, m, m);
  }

  private static Val eval(TypeRegistry types, String expression, Message m, Message n) {
    Env env =
        Env.newEnv(
            EnvOption.customTypeAdapter(types),
            EnvOption.customTypeProvider(types),
            EnvOption.container(PACKAGE),
            ProtoLib.proto(),
            EnvOption.declarations(
                Decls.newVar("m", Decls.newObjectType(m.getDescriptorForType().getFullName())),
                Decls.newVar("n", Decls.newObjectType(n.getDescriptorForType().getFullName()))));
    Env.AstIssuesTuple compiled = env.compile(expression);
    assertThat(compiled.hasIssues())
        .describedAs("%s: %s", expression, compiled.getIssues())
        .isFalse();
    return env.program(compiled.getAst()).eval(Map.of("m", m, "n", n)).getVal();
  }
}
