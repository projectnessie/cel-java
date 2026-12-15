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
package org.projectnessie.cel.types.jackson;

import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.projectnessie.cel.common.types.StringT.stringOf;

import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.SerializationConfig;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.BeanSerializerModifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.projectnessie.cel.checker.Decls;
import org.projectnessie.cel.common.types.ObjectT;
import org.projectnessie.cel.common.types.ref.FieldType;
import org.projectnessie.cel.common.types.ref.TypeRegistry;
import org.projectnessie.cel.tools.Script;
import org.projectnessie.cel.tools.ScriptHost;

class JacksonConfiguredRecursiveDiscoveryTest {
  private static final String UNSERIALIZABLE = "unserializable test type";

  @Test
  void configuredMapperIsSnapshottedAndPreservedByCopiesAndExactMode() {
    ObjectMapper caller =
        new ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
    JacksonRegistry registry = (JacksonRegistry) JacksonRegistry.newRegistry(caller);

    assertThat(registry.objectMapper).isNotSameAs(caller);
    caller.setPropertyNamingStrategy(PropertyNamingStrategies.KEBAB_CASE);

    registry.register(NamedBean.class);
    assertField(registry, NamedBean.class, "first_name");
    assertThat(registry.findFieldType(NamedBean.class.getName(), "first-name")).isNull();

    TypeRegistry copy = registry.copy();
    assertField(copy, NamedBean.class, "first_name");

    TypeRegistry exact =
        JacksonRegistry.newExactAggregateRegistry(
            new ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE));
    exact.register(NamedBean.class);
    assertField(exact, NamedBean.class, "first_name");
    assertField(exact.copy(), NamedBean.class, "first_name");
  }

  @Test
  void configuredMapperUsesMixInsVisibilityAndModules() {
    ObjectMapper mixInMapper = new ObjectMapper();
    mixInMapper.addMixIn(MixInBean.class, RenameMixIn.class);
    TypeRegistry mixInRegistry = JacksonRegistry.newRegistry(mixInMapper);
    mixInRegistry.register(MixInBean.class);
    assertField(mixInRegistry, MixInBean.class, "mixed_name");
    assertThat(mixInRegistry.findFieldType(MixInBean.class.getName(), "value")).isNull();

    ObjectMapper visibilityMapper =
        new ObjectMapper()
            .setVisibility(PropertyAccessor.ALL, Visibility.NONE)
            .setVisibility(PropertyAccessor.FIELD, Visibility.ANY);
    TypeRegistry visibilityRegistry = JacksonRegistry.newRegistry(visibilityMapper);
    visibilityRegistry.register(PrivateFieldBean.class);
    assertField(visibilityRegistry, PrivateFieldBean.class, "privateValue");

    SimpleModule module =
        new SimpleModule().setMixInAnnotation(ModuleBean.class, ModuleRenameMixIn.class);
    ObjectMapper moduleMapper = new ObjectMapper().registerModule(module);
    TypeRegistry moduleRegistry = JacksonRegistry.newRegistry(moduleMapper);
    moduleRegistry.register(ModuleBean.class);
    assertField(moduleRegistry, ModuleBean.class, "from_module");
    assertField(moduleRegistry.copy(), ModuleBean.class, "from_module");
  }

  @Test
  void directAndMutualRecursionAreCompleteAndUsable() throws Exception {
    TypeRegistry registry = JacksonRegistry.newRegistry();
    registry.register(RecursiveNode.class);

    FieldType next = assertField(registry, RecursiveNode.class, "next");
    assertThat(next.type.getMessageType()).isEqualTo(RecursiveNode.class.getName());

    registry.register(MutualA.class);
    assertThat(assertField(registry, MutualA.class, "b").type.getMessageType())
        .isEqualTo(MutualB.class.getName());
    assertThat(assertField(registry, MutualB.class, "a").type.getMessageType())
        .isEqualTo(MutualA.class.getName());

    RecursiveNode node = new RecursiveNode();
    node.name = "root";
    node.next = node;
    ObjectT value = (ObjectT) registry.nativeToValue(node);
    ObjectT cyclicNext = (ObjectT) value.get(stringOf("next"));
    assertThat(cyclicNext.get(stringOf("name"))).isEqualTo(stringOf("root"));

    Script script =
        ScriptHost.newBuilder()
            .registry(JacksonRegistry.newRegistry())
            .build()
            .buildScript("node.next.next.name == 'root'")
            .withDeclarations(
                Decls.newVar("node", Decls.newObjectType(RecursiveNode.class.getName())))
            .withTypes(RecursiveNode.class)
            .build();
    assertThat(script.executeWithActivation(Boolean.class, singletonMap("node", node))).isTrue();

    for (TypeRegistry recursiveRegistry :
        List.of(JacksonRegistry.newExactAggregateRegistry(), registry.copy())) {
      recursiveRegistry.register(RecursiveNode.class);
      assertThat(assertField(recursiveRegistry, RecursiveNode.class, "next").type.getMessageType())
          .isEqualTo(RecursiveNode.class.getName());
    }
  }

  @Test
  void concurrentFirstRecursiveDiscoveryPublishesTheCompleteGraph() throws Exception {
    TypeRegistry registry = JacksonRegistry.newRegistry();
    ExecutorService executor = Executors.newFixedThreadPool(8);
    try {
      CountDownLatch ready = new CountDownLatch(8);
      CountDownLatch start = new CountDownLatch(1);
      List<Future<?>> futures = new ArrayList<>();
      for (int i = 0; i < 8; i++) {
        futures.add(
            executor.submit(
                () -> {
                  ready.countDown();
                  assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                  registry.register(MutualA.class);
                  return null;
                }));
      }

      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      for (Future<?> future : futures) {
        future.get(10, TimeUnit.SECONDS);
      }
    } finally {
      executor.shutdownNow();
    }

    assertField(registry, MutualA.class, "b");
    assertField(registry, MutualB.class, "a");
  }

  @Test
  void failedDiscoveryRollsBackTheWholeNewGraphAndCanRetry() {
    TypeRegistry registry = newFailingRegistry();

    assertRegistrationFails(registry, FailingRecursiveRoot.class);
    assertThat(registry.findType(FailingRecursiveRoot.class.getName())).isNull();
    assertThat(registry.findType(RollbackNested.class.getName())).isNull();

    assertRegistrationFails(registry, FailingRecursiveRoot.class);
    assertThat(registry.findType(FailingRecursiveRoot.class.getName())).isNull();
    assertThat(registry.findType(RollbackNested.class.getName())).isNull();
  }

  @Test
  void failedDiscoveryRollsBackDiscoveredEnums() {
    String rolledBack = RollbackEnum.class.getName().replace('$', '.') + ".ROLLED_BACK";
    TypeRegistry registry = newFailingRegistry();

    assertRegistrationFails(registry, FailingWithEnum.class);
    assertThat(registry.findIdent(rolledBack)).isNull();

    registry.register(RollbackEnum.class);
    assertThat(registry.findIdent(rolledBack)).isNotNull();
  }

  @Test
  void enumsAreNotVisibleDuringDiscovery() {
    String constant = RollbackEnum.class.getName().replace('$', '.') + ".ROLLED_BACK";
    AtomicReference<TypeRegistry> registry = new AtomicReference<>();
    List<Boolean> visible = new ArrayList<>();
    registry.set(newFailingRegistry(() -> visible.add(registry.get().findIdent(constant) != null)));

    assertRegistrationFails(registry.get(), FailingWithEnum.class);

    assertThat(visible).isNotEmpty().doesNotContain(true);
  }

  @Test
  void abstractEnumTypeIsRejectedDescriptively() {
    TypeRegistry registry = JacksonRegistry.newRegistry();
    assertThatThrownBy(() -> registry.register(Enum.class))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("'java.lang.Enum' is not a concrete Java enum type");
  }

  @Test
  void mapperSubclassesWithoutCopyAreUsedDirectly() {
    ObjectMapper mapper = new SubclassMapper();
    mapper.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
    assertThatThrownBy(mapper::copy).isInstanceOf(IllegalStateException.class);

    for (TypeRegistry registry :
        List.of(
            JacksonRegistry.newRegistry(mapper),
            JacksonRegistry.newExactAggregateRegistry(mapper))) {
      registry.register(NamedBean.class);
      assertField(registry, NamedBean.class, "first_name");
      assertField(registry.copy(), NamedBean.class, "first_name");
    }
  }

  @Test
  void failedDiscoveryRetainsPreexistingNestedTypes() {
    TypeRegistry registry = newFailingRegistry();
    registry.register(StableNested.class);

    assertRegistrationFails(registry, FailingWithStableNested.class);
    assertThat(registry.findType(FailingWithStableNested.class.getName())).isNull();
    assertField(registry, StableNested.class, "value");
  }

  @Test
  void configuredFactoriesRejectNull() {
    assertThatThrownBy(() -> JacksonRegistry.newRegistry(null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("objectMapper");
    assertThatThrownBy(() -> JacksonRegistry.newExactAggregateRegistry(null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("objectMapper");
  }

  private static FieldType assertField(
      TypeRegistry registry, Class<?> messageType, String fieldName) {
    assertThat(registry.findType(messageType.getName())).isNotNull();
    FieldType fieldType = registry.findFieldType(messageType.getName(), fieldName);
    assertThat(fieldType).isNotNull();
    return fieldType;
  }

  private static TypeRegistry newFailingRegistry() {
    return newFailingRegistry(() -> {});
  }

  private static TypeRegistry newFailingRegistry(Runnable beforeFailure) {
    SimpleModule module =
        new SimpleModule()
            .setSerializerModifier(
                new BeanSerializerModifier() {
                  @Override
                  public JsonSerializer<?> modifySerializer(
                      SerializationConfig config,
                      BeanDescription beanDesc,
                      JsonSerializer<?> serializer) {
                    if (beanDesc.getBeanClass() == Unserializable.class) {
                      beforeFailure.run();
                      throw new IllegalArgumentException(UNSERIALIZABLE);
                    }
                    return serializer;
                  }
                });
    return JacksonRegistry.newRegistry(new ObjectMapper().registerModule(module));
  }

  private static void assertRegistrationFails(TypeRegistry registry, Class<?> type) {
    assertThatThrownBy(() -> registry.register(type)).hasStackTraceContaining(UNSERIALIZABLE);
  }

  static final class NamedBean {
    public String firstName;
  }

  static final class MixInBean {
    public String getValue() {
      return "value";
    }
  }

  abstract static class RenameMixIn {
    @JsonProperty("mixed_name")
    abstract String getValue();
  }

  static final class PrivateFieldBean {
    private String privateValue;
  }

  static final class ModuleBean {
    public String getValue() {
      return "value";
    }
  }

  abstract static class ModuleRenameMixIn {
    @JsonProperty("from_module")
    abstract String getValue();
  }

  static final class RecursiveNode {
    public String name;
    public RecursiveNode next;
  }

  static final class MutualA {
    public MutualB b;
  }

  static final class MutualB {
    public MutualA a;
  }

  @JsonPropertyOrder({"nested", "unsupported"})
  static final class FailingRecursiveRoot {
    public RollbackNested nested;
    public Unserializable unsupported;
  }

  static final class RollbackNested {
    public FailingRecursiveRoot parent;
  }

  @JsonPropertyOrder({"nested", "unsupported"})
  static final class FailingWithStableNested {
    public StableNested nested;
    public Unserializable unsupported;
  }

  @JsonPropertyOrder({"kind", "unsupported"})
  static final class FailingWithEnum {
    public RollbackEnum kind;
    public Unserializable unsupported;
  }

  enum RollbackEnum {
    ROLLED_BACK
  }

  static final class SubclassMapper extends ObjectMapper {}

  static final class StableNested {
    public String value;
  }

  // Not final, so the serializer is looked up only when discovery reaches the property.
  static class Unserializable {
    public String value;
  }
}
