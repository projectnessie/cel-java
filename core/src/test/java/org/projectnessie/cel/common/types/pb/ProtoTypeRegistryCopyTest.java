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

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.projectnessie.cel.common.types.BoolT.True;
import static org.projectnessie.cel.common.types.IntT.intOf;

import com.google.protobuf.Descriptors.Descriptor;
import com.google.protobuf.Descriptors.DescriptorValidationException;
import com.google.protobuf.Descriptors.FileDescriptor;
import com.google.protobuf.DynamicMessage;
import com.google.protobuf.Int64Value;
import com.google.protobuf.Message;
import com.google.protobuf.Timestamp;
import dev.cel.expr.conformance.proto3.NestedTestAllTypes;
import dev.cel.expr.conformance.proto3.TestAllTypes;
import dev.cel.expr.conformance.proto3.TestAllTypes.NestedMessage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.projectnessie.cel.Env;
import org.projectnessie.cel.EnvOption;
import org.projectnessie.cel.Library;
import org.projectnessie.cel.checker.Decls;
import org.projectnessie.cel.common.types.ref.FieldType;
import org.projectnessie.cel.common.types.ref.Val;

class ProtoTypeRegistryCopyTest {
  private static final String TYPE_NAME = TestAllTypes.getDescriptor().getFullName();

  @Test
  void dbCopySharesDescriptionsUntilEitherSideRebindsARepresentation() {
    Db original = Db.newDb();
    FileDescription originalFile = original.registerMessage(TestAllTypes.getDefaultInstance());
    PbTypeDescription originalType = original.describeType(TYPE_NAME);

    Db copy = original.copy();
    assertThat(copy.describeType(TYPE_NAME)).isSameAs(originalType);
    // Registering the same representation again does not copy.
    assertThat(copy.registerMessage(TestAllTypes.getDefaultInstance())).isSameAs(originalFile);

    // Rebinding in the copy replaces the shared description in the copy only, under every alias.
    FileDescription copiedFile =
        copy.registerMessage(DynamicMessage.getDefaultInstance(TestAllTypes.getDescriptor()));
    PbTypeDescription copiedType = copy.describeType(TYPE_NAME);
    assertThat(copiedFile).isNotSameAs(originalFile);
    assertThat(copiedFile.getTypeDescription(TYPE_NAME)).isSameAs(copiedType);
    assertThat(copy.registerDescriptor(TestAllTypes.getDescriptor().getFile()))
        .isSameAs(copiedFile);
    assertThat(copy.fileDescriptions().stream().anyMatch(file -> file == copiedFile)).isTrue();
    assertThat(copy.fileDescriptions().stream().anyMatch(file -> file == originalFile)).isFalse();
    assertThat(copiedType.reflectType()).isEqualTo(DynamicMessage.class);
    assertThat(original.describeType(TYPE_NAME)).isSameAs(originalType);
    assertThat(originalType.reflectType()).isEqualTo(TestAllTypes.class);

    // The original no longer owns the description it shares with a second copy either.
    Db second = original.copy();
    original.registerMessage(DynamicMessage.getDefaultInstance(TestAllTypes.getDescriptor()));
    assertThat(original.describeType(TYPE_NAME)).isNotSameAs(originalType);
    assertThat(second.describeType(TYPE_NAME)).isSameAs(originalType);
    assertThat(originalType.reflectType()).isEqualTo(TestAllTypes.class);
  }

  @Test
  void repeatedGeneratedRegistrationRetainsDefaultBindingAndFieldCache() {
    ProtoTypeRegistry registry = ProtoTypeRegistry.newEmptyRegistry();
    TestAllTypes populated = TestAllTypes.newBuilder().setSingleInt32(41).build();
    registry.registerMessage(populated);
    FieldType initialField = registry.findFieldType(TYPE_NAME, "single_int32");

    registry.registerMessage(TestAllTypes.newBuilder().setSingleInt32(42).build());

    assertThat(registry.findFieldType(TYPE_NAME, "single_int32")).isSameAs(initialField);
    Val value = registry.newValue(TYPE_NAME, Map.of());
    assertThat(value.value()).isEqualTo(TestAllTypes.getDefaultInstance());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void generatedToCopyToDynamicKeepsOriginalBinding(boolean exact) {
    ProtoTypeRegistry original = registry(exact);
    original.registerMessage(TestAllTypes.getDefaultInstance());

    ProtoTypeRegistry copy = original.copy();
    copy.registerMessage(DynamicMessage.getDefaultInstance(TestAllTypes.getDescriptor()));

    assertRepresentation(original, TestAllTypes.class);
    assertRepresentation(copy, DynamicMessage.class);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void dynamicToCopyToGeneratedKeepsOriginalBinding(boolean exact) {
    ProtoTypeRegistry original = registry(exact);
    original.registerMessage(DynamicMessage.getDefaultInstance(TestAllTypes.getDescriptor()));

    ProtoTypeRegistry copy = original.copy();
    copy.registerMessage(TestAllTypes.getDefaultInstance());

    assertRepresentation(original, DynamicMessage.class);
    assertRepresentation(copy, TestAllTypes.class);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void copiedRegistriesCanBindRepresentationsConcurrently(boolean exact) throws Exception {
    ProtoTypeRegistry original = registry(exact);
    original.registerDescriptor(TestAllTypes.getDescriptor().getFile());
    ProtoTypeRegistry copy = original.copy();
    CyclicBarrier start = new CyclicBarrier(2);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<?> generated =
          executor.submit(
              () -> {
                await(start);
                original.registerMessage(TestAllTypes.getDefaultInstance());
              });
      Future<?> dynamic =
          executor.submit(
              () -> {
                await(start);
                copy.registerMessage(
                    DynamicMessage.getDefaultInstance(TestAllTypes.getDescriptor()));
              });

      generated.get(10, SECONDS);
      dynamic.get(10, SECONDS);
    } finally {
      executor.shutdownNow();
      assertThat(executor.awaitTermination(10, SECONDS)).isTrue();
    }

    assertRepresentation(original, TestAllTypes.class);
    assertRepresentation(copy, DynamicMessage.class);
  }

  private static ProtoTypeRegistry registry(boolean exact) {
    return exact
        ? (ProtoTypeRegistry) ProtoTypeRegistry.newExactAggregateRegistry()
        : ProtoTypeRegistry.newEmptyRegistry();
  }

  @ParameterizedTest
  @CsvSource({"dynamic, generated", "generated, dynamic", "dynamic, ''", "generated, ''"})
  void messagesFromTwoDescriptorPools(String first, String second) throws Exception {
    TestAllTypes generated =
        TestAllTypes.newBuilder()
            .setSingleInt64(7)
            .setSingleInt64Wrapper(Int64Value.of(5))
            .setSingleTimestamp(Timestamp.newBuilder().setSeconds(9))
            .setSingleNestedMessage(NestedMessage.newBuilder().setBb(3))
            .addRepeatedNestedMessage(NestedMessage.newBuilder().setBb(4))
            .putMapInt64NestedType(
                1,
                NestedTestAllTypes.newBuilder()
                    .setPayload(TestAllTypes.newBuilder().setSingleInt32(6))
                    .build())
            .build();
    Descriptor otherPool =
        rebuild(TestAllTypes.getDescriptor().getFile(), new HashMap<>())
            .findMessageTypeByName("TestAllTypes");
    assertThat(otherPool).isNotSameAs(TestAllTypes.getDescriptor());
    Message dynamic = DynamicMessage.parseFrom(otherPool, generated.toByteString());

    ProtoTypeRegistry registry = ProtoTypeRegistry.newRegistry();
    for (String representation : List.of(first, second)) {
      if (!representation.isEmpty()) {
        registry.registerMessage(representation.equals("generated") ? generated : dynamic);
      }
    }
    Env env =
        Env.newCustomEnv(
            registry,
            List.of(
                Library.StdLib(),
                EnvOption.container("cel.expr.conformance.proto3"),
                EnvOption.declarations(
                    Decls.newVar("m", Decls.newObjectType(otherPool.getFullName())))));

    for (String expression :
        List.of(
            "m.single_int64 == 7",
            "m.single_int64_wrapper == 5",
            "m.single_timestamp == timestamp(9)",
            "m.single_nested_message.bb == 3",
            "m.repeated_nested_message[0].bb == 4",
            "m.map_int64_nested_type[1].payload.single_int32 == 6",
            "TestAllTypes{single_int64: 7}.single_int64 == 7",
            "TestAllTypes{single_int64_wrapper: 5}.single_int64_wrapper == 5",
            "TestAllTypes{single_timestamp: timestamp(9)}.single_timestamp == timestamp(9)",
            "TestAllTypes{standalone_enum: TestAllTypes.NestedEnum.BAZ}.standalone_enum == 2",
            "TestAllTypes{repeated_int64: [1, 2]}.repeated_int64 == [1, 2]",
            "TestAllTypes{map_string_string: {'a': 'b'}}.map_string_string['a'] == 'b'",
            "TestAllTypes{single_nested_message: TestAllTypes.NestedMessage{bb: 3}}"
                + ".single_nested_message.bb == 3",
            // Nested messages of the input can have other descriptors than the literal.
            "TestAllTypes{single_nested_message: m.single_nested_message}"
                + " == TestAllTypes{single_nested_message: TestAllTypes.NestedMessage{bb: 3}}",
            "TestAllTypes{repeated_nested_message: m.repeated_nested_message}"
                + ".repeated_nested_message[0].bb == 4",
            "TestAllTypes{map_int64_nested_type: m.map_int64_nested_type}"
                + ".map_int64_nested_type[1].payload.single_int32 == 6",
            "TestAllTypes{map_int64_nested_type: {2: m.map_int64_nested_type[1]}}"
                + ".map_int64_nested_type[2].payload.single_int32 == 6")) {
      Env.AstIssuesTuple compiled = env.compile(expression);
      assertThat(compiled.hasIssues()).describedAs("%s", compiled.getIssues()).isFalse();
      for (Message input : List.of(generated, dynamic)) {
        assertThat(env.program(compiled.getAst()).eval(Map.of("m", input)).getVal())
            .describedAs("%s with a %s", expression, input.getClass().getSimpleName())
            .isSameAs(True);
      }
    }
  }

  private static FileDescriptor rebuild(FileDescriptor file, Map<String, FileDescriptor> rebuilt)
      throws DescriptorValidationException {
    FileDescriptor existing = rebuilt.get(file.getFullName());
    if (existing != null) {
      return existing;
    }
    List<FileDescriptor> dependencies = new ArrayList<>();
    for (FileDescriptor dependency : file.getDependencies()) {
      dependencies.add(rebuild(dependency, rebuilt));
    }
    FileDescriptor result =
        FileDescriptor.buildFrom(file.toProto(), dependencies.toArray(new FileDescriptor[0]));
    rebuilt.put(file.getFullName(), result);
    return result;
  }

  private static void assertRepresentation(
      ProtoTypeRegistry registry, Class<? extends Message> representation) {
    Val value = registry.newValue(TYPE_NAME, Map.of("single_int32", intOf(42)));
    assertThat(value.value()).isInstanceOf(representation);

    FieldType field = registry.findFieldType(TYPE_NAME, "single_int32");
    assertThat(field.getFrom.getFrom(value.value())).isEqualTo(42);
  }

  private static void await(CyclicBarrier barrier) {
    try {
      barrier.await(10, SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError(e);
    } catch (BrokenBarrierException | TimeoutException e) {
      throw new AssertionError(e);
    }
  }
}
