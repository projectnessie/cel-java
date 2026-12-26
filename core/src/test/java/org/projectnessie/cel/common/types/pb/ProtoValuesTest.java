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
import static org.projectnessie.cel.common.types.BoolT.False;
import static org.projectnessie.cel.common.types.BoolT.True;
import static org.projectnessie.cel.common.types.IntT.intOf;
import static org.projectnessie.cel.common.types.ListT.newValArrayList;
import static org.projectnessie.cel.common.types.UintT.uintOf;

import com.google.protobuf.Any;
import com.google.protobuf.ByteString;
import com.google.protobuf.DescriptorProtos.DescriptorProto;
import com.google.protobuf.DescriptorProtos.FieldDescriptorProto;
import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.google.protobuf.Descriptors.Descriptor;
import com.google.protobuf.Descriptors.DescriptorValidationException;
import com.google.protobuf.Descriptors.FieldDescriptor;
import com.google.protobuf.Descriptors.FileDescriptor;
import com.google.protobuf.DoubleValue;
import com.google.protobuf.Duration;
import com.google.protobuf.DynamicMessage;
import com.google.protobuf.Empty;
import com.google.protobuf.FieldMask;
import com.google.protobuf.Int64Value;
import com.google.protobuf.ListValue;
import com.google.protobuf.Message;
import com.google.protobuf.StringValue;
import com.google.protobuf.Struct;
import com.google.protobuf.Timestamp;
import com.google.protobuf.UInt32Value;
import com.google.protobuf.UInt64Value;
import com.google.protobuf.UnknownFieldSet;
import com.google.protobuf.Value;
import dev.cel.expr.conformance.proto2.TestAllTypes;
import dev.cel.expr.conformance.proto2.TestAllTypesExtensions;
import dev.cel.expr.conformance.proto2.TestRequired;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.projectnessie.cel.Env;
import org.projectnessie.cel.EnvOption;
import org.projectnessie.cel.checker.Decls;
import org.projectnessie.cel.common.types.Err;
import org.projectnessie.cel.common.types.MapT;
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
        "m.single_any == 3000000000u",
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

  @Test
  void defaultTypeAdapter() {
    // It knows only the types of Protobuf itself.
    for (Message message :
        List.of(
            Empty.getDefaultInstance(),
            Any.pack(FieldMask.getDefaultInstance()),
            TestAllTypes.getDefaultInstance())) {
      assertThat(DefaultTypeAdapter.Instance.nativeToValue(message)).isInstanceOf(Err.class);
    }
    assertThat(DefaultTypeAdapter.Instance.nativeToValue(Any.pack(Any.pack(Int64Value.of(3)))))
        .isEqualTo(intOf(3));
    assertThat(DefaultTypeAdapter.Instance.nativeToValue(Struct.getDefaultInstance()).type())
        .isSameAs(MapT.MapType);
  }

  @Test
  void anyPayloads() {
    TestAllTypes payload =
        TestAllTypes.newBuilder().setSingleInt64(7).setSingleString("in").build();
    Map<Message, String> expected =
        Map.ofEntries(
            Map.entry(StringValue.of("hello"), "'hello'"),
            Map.entry(Int64Value.of(5), "5"),
            Map.entry(UInt32Value.of(-1), "4294967295u"),
            Map.entry(UInt64Value.of(-1), "18446744073709551615u"),
            Map.entry(DoubleValue.of(0), "0.0"),
            Map.entry(Timestamp.newBuilder().setSeconds(5).build(), "timestamp(5)"),
            Map.entry(Duration.newBuilder().setSeconds(5).build(), "duration('5s')"),
            Map.entry(Value.newBuilder().setBoolValue(true).build(), "true"),
            Map.entry(
                Struct.newBuilder()
                    .putFields("k", Value.newBuilder().setNumberValue(1).build())
                    .build(),
                "{'k': 1.0}"),
            Map.entry(
                ListValue.newBuilder().addValues(Value.newBuilder().setStringValue("q")).build(),
                "['q']"),
            Map.entry(payload, "TestAllTypes{single_int64: 7, single_string: 'in'}"),
            Map.entry(
                TestAllTypes.NestedMessage.newBuilder().setBb(3).build(),
                "TestAllTypes.NestedMessage{bb: 3}"));
    expected.forEach(
        (message, literal) -> {
          for (Any any : List.of(Any.pack(message), Any.pack(Any.pack(Any.pack(message))))) {
            TestAllTypes m =
                TestAllTypes.newBuilder()
                    .setSingleAny(any)
                    .addRepeatedAny(any)
                    .putMapStringAny("a", any)
                    .build();
            assertForAllRepresentations("m.single_any == " + literal, m, True);
            assertForAllRepresentations("m.repeated_any == [" + literal + "]", m, True);
            assertForAllRepresentations("m.repeated_any.exists(x, x == " + literal + ")", m, True);
            assertForAllRepresentations("m.map_string_any['a'] == " + literal, m, True);
            assertForAllRepresentations("[m][0].single_any == " + literal, m, True);
            assertForAllRepresentations("type(m.single_any) == type(" + literal + ")", m, True);
          }
        });
    TestAllTypes m = TestAllTypes.newBuilder().setSingleAny(Any.pack(payload)).build();
    assertForAllRepresentations(
        "m.single_any.single_int64 == 7 && has(m.single_any.single_int64)"
            + " && !has(m.single_any.single_int32)",
        m,
        True);
  }

  @Test
  void anyTypeUrls() {
    for (String prefix : List.of("", "/", "type.googleapis.com/", "example.com/a/b/")) {
      Any any =
          Any.newBuilder()
              .setTypeUrl(prefix + "google.protobuf.Int64Value")
              .setValue(Int64Value.of(5).toByteString())
              .build();
      TestAllTypes m = TestAllTypes.newBuilder().setSingleAny(any).build();
      assertForAllRepresentations("m.single_any == 5", m, True);
    }
  }

  @Test
  void invalidAnys() {
    Any nested = Any.pack(Int64Value.of(1));
    for (int i = 0; i < 200; i++) {
      nested = Any.pack(nested);
    }
    ByteString invalid = ByteString.copyFrom(new byte[] {(byte) 0xff});
    for (Any any :
        List.of(
            nested,
            Any.newBuilder().setTypeUrl("x/google.protobuf.Int64Value").setValue(invalid).build(),
            Any.newBuilder().setTypeUrl("x/" + PACKAGE + ".TestAllTypes").setValue(invalid).build(),
            Any.newBuilder().setTypeUrl("x/unknown.Type").build(),
            Any.newBuilder().setTypeUrl("x/").build(),
            Any.newBuilder().setTypeUrl("x/" + PACKAGE + ".TestRequired").build())) {
      TestAllTypes m =
          TestAllTypes.newBuilder()
              .setSingleAny(any)
              .addRepeatedAny(any)
              .putMapStringAny("a", any)
              .build();
      for (String expression :
          List.of(
              "m.single_any",
              "m.single_any == 1",
              "m.repeated_any[0]",
              "m.repeated_any.exists(x, x == 1)",
              "m.map_string_any.exists(k, m.map_string_any[k] == 1)",
              "[m][0].single_any")) {
        for (TypeRegistry types : List.of(generatedTypes(), descriptorTypes())) {
          for (Message message : List.of(m, dynamic(m))) {
            assertThat(eval(types, expression, message))
                .describedAs(expression)
                .isInstanceOf(Err.class);
          }
        }
      }
    }
  }

  @Test
  void missingRequiredFields() throws Exception {
    // The message is from the host, and has a value for one of two fields.
    TestRequired partial = TestRequired.newBuilder().buildPartial();
    DynamicMessage dynamic =
        DynamicMessage.newBuilder(partial.getDescriptorForType()).buildPartial();
    for (Message message : List.of(partial, dynamic)) {
      for (TypeRegistry types : List.of(generatedTypes(), descriptorTypes())) {
        for (String expression :
            List.of(
                "!has(m.required_int32)", "!has([m][0].required_int32)", "m.required_int32 == 0")) {
          assertThat(eval(types, expression, message)).describedAs(expression).isSameAs(True);
        }
      }
    }

    FileDescriptor file = requiredFile();
    Descriptor type = file.findMessageTypeByName("Req");
    DynamicMessage withName =
        DynamicMessage.newBuilder(type)
            .setField(type.findFieldByName("name"), "admin")
            .buildPartial();
    ProtoTypeRegistry types = ProtoTypeRegistry.newRegistry();
    types.registerDescriptor(file);
    for (String expression :
        List.of(
            "m.name == 'admin'",
            "[m][0].name == 'admin'",
            "dyn(m).name == 'admin'",
            "[m].exists(x, x.name == 'admin')")) {
      assertThat(eval(types, expression, withName)).describedAs(expression).isSameAs(True);
    }
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = ';',
      value = {
        // The fields in the payload are serialized in another order.
        "any-order; true",
        "any-nan; false",
        "any-prefix; true",
        "any-unknown-type; true",
        "any-unknown-type-other; false",
        "nan; false",
        "nested-nan; false",
        "zeros; true",
        "zero-unset; false",
        "map; true",
        "map-other-key; false",
        "map-other-value; false",
        "map-nan; false",
        "list-size; false",
        "unknown-field; true",
        "unknown-field-other; false",
        "enum; true",
        "extension; true",
        "extension-other; false"
      })
  void equality(String name, boolean expected) {
    Message[] pair = equalityPair(name);
    Val result = expected ? True : False;
    Val inverse = expected ? False : True;
    for (TypeRegistry types : List.of(generatedTypes(), descriptorTypes())) {
      for (Message left : List.of(pair[0], dynamic(pair[0]))) {
        for (Message right : List.of(pair[1], dynamic(pair[1]))) {
          assertThat(eval(types, "m == n", left, right)).isSameAs(result);
          assertThat(eval(types, "n == m", left, right)).isSameAs(result);
          assertThat(eval(types, "m != n", left, right)).isSameAs(inverse);
          assertThat(eval(types, "[m] == [n]", left, right)).isSameAs(result);
          assertThat(eval(types, "m in [n]", left, right)).isSameAs(result);
        }
      }
    }
  }

  private static Message[] equalityPair(String name) {
    TestAllTypes.Builder a = TestAllTypes.newBuilder();
    TestAllTypes.Builder b = TestAllTypes.newBuilder();
    ByteString int64 = TestAllTypes.newBuilder().setSingleInt64(7).build().toByteString();
    ByteString string = TestAllTypes.newBuilder().setSingleString("s").build().toByteString();
    String url = "type.googleapis.com/" + PACKAGE + ".TestAllTypes";
    switch (name) {
      case "any-order" -> {
        a.setSingleAny(any(url, int64.concat(string)));
        b.setSingleAny(any(url, string.concat(int64)));
      }
      case "any-prefix" -> {
        a.setSingleAny(any(url, int64));
        b.setSingleAny(any("example.com/" + PACKAGE + ".TestAllTypes", int64));
      }
      case "any-nan" -> {
        a.setSingleAny(Any.pack(DoubleValue.of(Double.NaN)));
        b.setSingleAny(Any.pack(DoubleValue.of(Double.NaN)));
      }
      case "any-unknown-type" -> {
        a.setSingleAny(any("x/unknown.Type", int64));
        b.setSingleAny(any("x/unknown.Type", int64));
      }
      case "any-unknown-type-other" -> {
        a.setSingleAny(any("x/unknown.Type", int64));
        b.setSingleAny(any("x/unknown.Type", string));
      }
      case "nan" -> {
        a.setSingleDouble(Double.NaN);
        b.setSingleDouble(Double.NaN);
      }
      case "nested-nan" -> {
        a.addRepeatedFloat(Float.NaN);
        b.addRepeatedFloat(Float.NaN);
      }
      case "zeros" -> {
        a.setSingleDouble(0.0).setSingleFloat(-0.0f);
        b.setSingleDouble(-0.0).setSingleFloat(0.0f);
      }
      case "zero-unset" -> a.setSingleInt32(0);
      case "map" -> {
        a.putMapStringInt64("a", 1).putMapStringInt64("b", 2).putMapUint32Uint32(-1, -1);
        b.putMapUint32Uint32(-1, -1).putMapStringInt64("b", 2).putMapStringInt64("a", 1);
      }
      case "map-other-key" -> {
        a.putMapStringInt64("a", 1);
        b.putMapStringInt64("b", 1);
      }
      case "map-other-value" -> {
        a.putMapStringInt64("a", 1);
        b.putMapStringInt64("a", 2);
      }
      case "map-nan" -> {
        a.putMapStringDouble("a", Double.NaN);
        b.putMapStringDouble("a", Double.NaN);
      }
      case "list-size" -> {
        a.addRepeatedInt32(1);
        b.addRepeatedInt32(1).addRepeatedInt32(1);
      }
      case "unknown-field" -> {
        a.setUnknownFields(StringValue.of("x").toBuilder().getUnknownFields());
        a.mergeUnknownFields(unknownField(1));
        b.mergeUnknownFields(unknownField(1));
      }
      case "unknown-field-other" -> {
        a.mergeUnknownFields(unknownField(1));
        b.mergeUnknownFields(unknownField(2));
      }
      case "enum" -> {
        a.setStandaloneEnum(TestAllTypes.NestedEnum.BAR);
        b.setStandaloneEnum(TestAllTypes.NestedEnum.BAR);
      }
      case "extension" -> {
        a.setExtension(TestAllTypesExtensions.int32Ext, 1);
        b.setExtension(TestAllTypesExtensions.int32Ext, 1);
      }
      case "extension-other" -> {
        a.setExtension(TestAllTypesExtensions.int32Ext, 1);
        b.setExtension(TestAllTypesExtensions.int32Ext, 2);
      }
      default -> throw new IllegalArgumentException(name);
    }
    return new Message[] {a.build(), b.build()};
  }

  /** Two pools have different descriptors for the same types. */
  @Test
  void messagesFromAnotherPool() throws Exception {
    FileDescriptor registered = extensionFile();
    FileDescriptor other = extensionFile();
    ProtoTypeRegistry types = ProtoTypeRegistry.newRegistry();
    types.registerDescriptor(registered);

    for (FileDescriptor file : List.of(registered, other)) {
      Descriptor type = file.findMessageTypeByName("Extended");
      DynamicMessage unset = DynamicMessage.getDefaultInstance(type);
      DynamicMessage set =
          DynamicMessage.newBuilder(type)
              .setField(file.findExtensionByName("extra"), "actual")
              .build();
      assertThat(eval(types, "proto.hasExt(m, 'test.extra')", unset)).isSameAs(False);
      assertThat(eval(types, "proto.getExt(m, 'test.extra') == 'default'", unset)).isSameAs(True);
      assertThat(eval(types, "proto.hasExt([m][0], 'test.extra')", unset)).isSameAs(False);
      assertThat(eval(types, "proto.getExt([m][0], 'test.extra') == 'default'", unset))
          .isSameAs(True);
      assertThat(eval(types, "proto.getExt(m, 'test.many') == []", unset)).isSameAs(True);
      assertThat(eval(types, "proto.hasExt(m, 'test.extra')", set)).isSameAs(True);
      assertThat(eval(types, "proto.getExt(m, 'test.extra') == 'actual'", set)).isSameAs(True);
    }

    Descriptor type = registered.findMessageTypeByName("Extended");
    Descriptor otherType = other.findMessageTypeByName("Extended");
    Message left =
        DynamicMessage.newBuilder(type).setField(type.findFieldByName("name"), "x").build();
    Message right =
        DynamicMessage.newBuilder(otherType)
            .setField(otherType.findFieldByName("name"), "x")
            .build();
    assertThat(eval(types, "m == n", left, right)).isSameAs(True);
  }

  private static UnknownFieldSet unknownField(long value) {
    return UnknownFieldSet.newBuilder()
        .addField(100_000, UnknownFieldSet.Field.newBuilder().addVarint(value).build())
        .build();
  }

  private static Any any(String typeUrl, ByteString value) {
    return Any.newBuilder().setTypeUrl(typeUrl).setValue(value).build();
  }

  private static FileDescriptor extensionFile() throws DescriptorValidationException {
    var label = FieldDescriptorProto.Label.LABEL_OPTIONAL;
    var string = FieldDescriptorProto.Type.TYPE_STRING;
    return FileDescriptor.buildFrom(
        FileDescriptorProto.newBuilder()
            .setName("extended.proto")
            .setPackage("test")
            .addMessageType(
                DescriptorProto.newBuilder()
                    .setName("Extended")
                    .addField(field("name", 1, label, string))
                    .addExtensionRange(
                        DescriptorProto.ExtensionRange.newBuilder().setStart(100).setEnd(200)))
            .addExtension(
                field("extra", 100, label, string)
                    .setExtendee(".test.Extended")
                    .setDefaultValue("default"))
            .addExtension(
                field("many", 101, FieldDescriptorProto.Label.LABEL_REPEATED, string)
                    .setExtendee(".test.Extended"))
            .build(),
        new FileDescriptor[0]);
  }

  private static FileDescriptor requiredFile() throws DescriptorValidationException {
    return FileDescriptor.buildFrom(
        FileDescriptorProto.newBuilder()
            .setName("required.proto")
            .setPackage("test")
            .addMessageType(
                DescriptorProto.newBuilder()
                    .setName("Req")
                    .addField(
                        field(
                            "id",
                            1,
                            FieldDescriptorProto.Label.LABEL_REQUIRED,
                            FieldDescriptorProto.Type.TYPE_INT32))
                    .addField(
                        field(
                            "name",
                            2,
                            FieldDescriptorProto.Label.LABEL_OPTIONAL,
                            FieldDescriptorProto.Type.TYPE_STRING)))
            .build(),
        new FileDescriptor[0]);
  }

  private static FieldDescriptorProto.Builder field(
      String name, int number, FieldDescriptorProto.Label label, FieldDescriptorProto.Type type) {
    return FieldDescriptorProto.newBuilder()
        .setName(name)
        .setNumber(number)
        .setLabel(label)
        .setType(type);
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
