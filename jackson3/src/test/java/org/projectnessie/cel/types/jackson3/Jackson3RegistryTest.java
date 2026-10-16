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
package org.projectnessie.cel.types.jackson3;

import static java.util.Collections.emptyMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.projectnessie.cel.common.types.BoolT.False;
import static org.projectnessie.cel.common.types.BoolT.True;
import static org.projectnessie.cel.common.types.IntT.intOf;
import static org.projectnessie.cel.common.types.MapT.newMaybeWrappedMap;
import static org.projectnessie.cel.common.types.NullT.NullValue;
import static org.projectnessie.cel.common.types.StringT.stringOf;
import static org.projectnessie.cel.common.types.TimestampT.timestampOf;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.projectnessie.cel.Env;
import org.projectnessie.cel.EnvOption;
import org.projectnessie.cel.EvalOption;
import org.projectnessie.cel.Library;
import org.projectnessie.cel.OperationAbortedException;
import org.projectnessie.cel.Program;
import org.projectnessie.cel.ProgramOption;
import org.projectnessie.cel.checker.Decls;
import org.projectnessie.cel.common.types.BoolT;
import org.projectnessie.cel.common.types.Err;
import org.projectnessie.cel.common.types.IntT;
import org.projectnessie.cel.common.types.ObjectT;
import org.projectnessie.cel.common.types.ref.TypeEnum;
import org.projectnessie.cel.common.types.ref.TypeRegistry;
import org.projectnessie.cel.common.types.ref.Val;
import org.projectnessie.cel.types.jackson3.types.AnEnum;
import org.projectnessie.cel.types.jackson3.types.CollectionsObject;
import org.projectnessie.cel.types.jackson3.types.EnumWithConstantBody;
import org.projectnessie.cel.types.jackson3.types.MetaTest;
import org.projectnessie.cel.types.jackson3.types.RefVariantB;

class Jackson3RegistryTest {
  @Test
  void registeredObjectsConvertWithoutTheRegistryLock() throws Exception {
    TypeRegistry registry = Jackson3Registry.newRegistry();
    registry.register(CollectionsObject.class);
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      // Hold the monitor that type discovery synchronizes on, as a concurrent discovery would.
      Future<?> holder =
          executor.submit(
              () -> {
                synchronized (registry) {
                  locked.countDown();
                  release.await();
                }
                return null;
              });
      assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

      Future<Val> converted =
          executor.submit(() -> registry.nativeToValue(new CollectionsObject()));

      assertThat(converted.get(10, TimeUnit.SECONDS)).isInstanceOf(ObjectT.class);
      release.countDown();
      holder.get(10, TimeUnit.SECONDS);
    } finally {
      release.countDown();
      executor.shutdownNow();
    }
  }

  @Test
  void nessieBranch() {
    TypeRegistry reg = Jackson3Registry.newRegistry();

    RefVariantB refVariantB = RefVariantB.of("main", "cafebabe123412341234123412341234");

    Val branchVal = reg.nativeToValue(refVariantB);
    assertThat(branchVal).isInstanceOf(ObjectT.class);
    assertThat(branchVal.type().typeEnum()).isSameAs(TypeEnum.Object);
    assertThat(branchVal.type().typeName()).isEqualTo(refVariantB.getClass().getName());

    ObjectT branchObj = (ObjectT) branchVal;
    assertThat(branchObj.isSet(stringOf("foo")))
        .isInstanceOf(Err.class)
        .asString()
        .isEqualTo("no such field 'foo'");
    assertThat(branchObj.isSet(stringOf("name"))).isEqualTo(True);
    assertThat(branchObj.isSet(stringOf("hash"))).isEqualTo(True);
    assertThat(branchObj.get(stringOf("foo")))
        .isInstanceOf(Err.class)
        .asString()
        .isEqualTo("no such field 'foo'");
    assertThat(branchObj.get(stringOf("name"))).isEqualTo(stringOf("main"));
    assertThat(branchObj.get(stringOf("hash")))
        .isEqualTo(stringOf("cafebabe123412341234123412341234"));
  }

  @Test
  void nessieCommitMetaFull() {
    TypeRegistry reg = Jackson3Registry.newRegistry();

    Instant now = Instant.now();
    Instant nowMinus5 = now.minus(5, ChronoUnit.MINUTES);

    MetaTest cm =
        MetaTest.builder()
            .commitTime(now)
            .authorTime(nowMinus5)
            .committer("committer@projectnessie.org")
            .author("author@projectnessie.org")
            .hash("beeffeed123412341234123412341234")
            .message("Feed of beef")
            .signedOffBy("signed-off@projectnessie.org")
            .putProperties("prop-1", "value-1")
            .putProperties("prop-2", "value-2")
            .build();
    Val cmVal = reg.nativeToValue(cm);
    assertThat(cmVal).isInstanceOf(ObjectT.class);
    assertThat(cmVal.type().typeEnum()).isSameAs(TypeEnum.Object);
    assertThat(cmVal.type().typeName()).isEqualTo(cm.getClass().getName());
    assertThat(cmVal.type().typeEnum()).isSameAs(TypeEnum.Object);
    ObjectT cmObj = (ObjectT) cmVal;
    assertThat(cmObj.isSet(stringOf("foo")))
        .isInstanceOf(Err.class)
        .asString()
        .isEqualTo("no such field 'foo'");
    assertThat(cmObj.isSet(stringOf("commitTime"))).isEqualTo(True);
    assertThat(cmObj.isSet(stringOf("authorTime"))).isEqualTo(True);
    assertThat(cmObj.isSet(stringOf("committer"))).isEqualTo(True);
    assertThat(cmObj.isSet(stringOf("author"))).isEqualTo(True);
    assertThat(cmObj.isSet(stringOf("hash"))).isEqualTo(True);
    assertThat(cmObj.isSet(stringOf("message"))).isEqualTo(True);
    assertThat(cmObj.isSet(stringOf("signedOffBy"))).isEqualTo(True);
    assertThat(cmObj.isSet(stringOf("properties"))).isEqualTo(True);
    Map<String, String> expectMap = new HashMap<>();
    expectMap.put("prop-1", "value-1");
    expectMap.put("prop-2", "value-2");
    assertThat(cmObj.get(stringOf("foo")))
        .isInstanceOf(Err.class)
        .asString()
        .isEqualTo("no such field 'foo'");
    assertThat(cmObj.get(stringOf("commitTime"))).isEqualTo(timestampOf(now));
    assertThat(cmObj.get(stringOf("authorTime"))).isEqualTo(timestampOf(nowMinus5));
    assertThat(cmObj.get(stringOf("committer"))).isEqualTo(stringOf("committer@projectnessie.org"));
    assertThat(cmObj.get(stringOf("author"))).isEqualTo(stringOf("author@projectnessie.org"));
    assertThat(cmObj.get(stringOf("hash"))).isEqualTo(stringOf("beeffeed123412341234123412341234"));
    assertThat(cmObj.get(stringOf("message"))).isEqualTo(stringOf("Feed of beef"));
    assertThat(cmObj.get(stringOf("signedOffBy")))
        .isEqualTo(stringOf("signed-off@projectnessie.org"));
    assertThat(cmObj.get(stringOf("properties"))).isEqualTo(newMaybeWrappedMap(reg, expectMap));
  }

  @Test
  void nessieCommitMetaPart() {
    TypeRegistry reg = Jackson3Registry.newRegistry();

    Instant now = Instant.now();

    MetaTest cm =
        MetaTest.builder()
            .commitTime(now)
            .committer("committer@projectnessie.org")
            .hash("beeffeed123412341234123412341234")
            .message("Feed of beef")
            .build();
    Val cmVal = reg.nativeToValue(cm);
    assertThat(cmVal).isInstanceOf(ObjectT.class);
    assertThat(cmVal.type().typeEnum()).isSameAs(TypeEnum.Object);
    assertThat(cmVal.type().typeName()).isEqualTo(cm.getClass().getName());
    assertThat(cmVal.type().typeEnum()).isSameAs(TypeEnum.Object);
    ObjectT cmObj = (ObjectT) cmVal;
    assertThat(cmObj.isSet(stringOf("foo")))
        .isInstanceOf(Err.class)
        .asString()
        .isEqualTo("no such field 'foo'");
    assertThat(cmObj.isSet(stringOf("commitTime"))).isEqualTo(True);
    assertThat(cmObj.isSet(stringOf("authorTime"))).isEqualTo(False);
    assertThat(cmObj.isSet(stringOf("committer"))).isEqualTo(True);
    assertThat(cmObj.isSet(stringOf("author"))).isEqualTo(False);
    assertThat(cmObj.isSet(stringOf("hash"))).isEqualTo(True);
    assertThat(cmObj.isSet(stringOf("message"))).isEqualTo(True);
    assertThat(cmObj.isSet(stringOf("signedOffBy"))).isEqualTo(False);
    assertThat(cmObj.isSet(stringOf("properties"))).isEqualTo(True); // just empty
    assertThat(cmObj.get(stringOf("foo")))
        .isInstanceOf(Err.class)
        .asString()
        .isEqualTo("no such field 'foo'");
    assertThat(cmObj.get(stringOf("commitTime"))).isEqualTo(timestampOf(now));
    assertThat(cmObj.get(stringOf("authorTime"))).isEqualTo(NullValue);
    assertThat(cmObj.get(stringOf("committer"))).isEqualTo(stringOf("committer@projectnessie.org"));
    assertThat(cmObj.get(stringOf("author"))).isEqualTo(NullValue);
    assertThat(cmObj.get(stringOf("hash"))).isEqualTo(stringOf("beeffeed123412341234123412341234"));
    assertThat(cmObj.get(stringOf("message"))).isEqualTo(stringOf("Feed of beef"));
    assertThat(cmObj.get(stringOf("signedOffBy"))).isEqualTo(NullValue);
    assertThat(cmObj.get(stringOf("properties"))).isEqualTo(newMaybeWrappedMap(reg, emptyMap()));
  }

  @Test
  void copy() {
    Jackson3Registry reg = (Jackson3Registry) Jackson3Registry.newRegistry();
    reg.register(CollectionsObject.class);
    reg.register(AnEnum.class);

    Jackson3Registry copy = (Jackson3Registry) reg.copy();
    assertThat(copy).isNotSameAs(reg);
    assertThat(copy.findType(CollectionsObject.class.getName())).isNotNull();
    assertThat(copy.findIdent(AnEnum.class.getName() + "." + AnEnum.ENUM_VALUE_2.name()))
        .isNotNull();

    copy.register(MetaTest.class);
    assertThat(copy.findType(MetaTest.class.getName())).isNotNull();
    assertThat(reg.findType(MetaTest.class.getName())).isNull();

    RefVariantB refVariantB = RefVariantB.of("main", "cafebabe123412341234123412341234");
    reg.nativeToValue(refVariantB);
    assertThat(reg.findType(refVariantB.getClass().getName())).isNotNull();
    assertThat(copy.findType(refVariantB.getClass().getName())).isNull();
  }

  @Test
  void registerStandaloneEnum() {
    TypeRegistry registry = Jackson3Registry.newRegistry();
    registry.register(AnEnum.class);

    String enumValueName = AnEnum.class.getName() + "." + AnEnum.ENUM_VALUE_2.name();
    assertThat(registry.findIdent(enumValueName)).isEqualTo(intOf(AnEnum.ENUM_VALUE_2.ordinal()));
    assertThat(registry.enumValue(enumValueName)).isEqualTo(intOf(AnEnum.ENUM_VALUE_2.ordinal()));
    assertThat(registry.nativeToValue(AnEnum.ENUM_VALUE_2))
        .isEqualTo(intOf(AnEnum.ENUM_VALUE_2.ordinal()));

    TypeRegistry exactRegistry = Jackson3Registry.newExactAggregateRegistry();
    exactRegistry.register(EnumWithConstantBody.SPECIAL);
    String constantBodyValueName =
        EnumWithConstantBody.class.getName() + "." + EnumWithConstantBody.SPECIAL.name();
    assertThat(exactRegistry.findIdent(constantBodyValueName))
        .isEqualTo(intOf(EnumWithConstantBody.SPECIAL.ordinal()));
    assertThat(exactRegistry.nativeToValue(EnumWithConstantBody.SPECIAL))
        .isEqualTo(intOf(EnumWithConstantBody.SPECIAL.ordinal()));
  }

  @Test
  void registerType() {
    TypeRegistry reg = Jackson3Registry.newRegistry();
    assertThatThrownBy(() -> reg.registerType(IntT.IntType))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void concurrentFirstTypeDiscovery() throws Exception {
    Jackson3Registry reg = (Jackson3Registry) Jackson3Registry.newRegistry();
    RefVariantB refVariantB = RefVariantB.of("main", "cafebabe123412341234123412341234");
    ExecutorService executor = Executors.newFixedThreadPool(16);
    try {
      CountDownLatch ready = new CountDownLatch(16);
      CountDownLatch start = new CountDownLatch(1);
      List<Future<Val>> futures = new ArrayList<>();
      for (int i = 0; i < 16; i++) {
        futures.add(
            executor.submit(
                () -> {
                  ready.countDown();
                  assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                  return reg.nativeToValue(refVariantB);
                }));
      }

      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      start.countDown();

      for (Future<Val> future : futures) {
        assertThat(future.get(10, TimeUnit.SECONDS)).isInstanceOf(ObjectT.class);
      }
      assertThat(reg.findType(refVariantB.getClass().getName())).isNotNull();
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void concurrentFirstEnumDiscovery() throws Exception {
    Jackson3Registry reg = (Jackson3Registry) Jackson3Registry.newRegistry();
    ExecutorService executor = Executors.newFixedThreadPool(16);
    try {
      CountDownLatch ready = new CountDownLatch(16);
      CountDownLatch start = new CountDownLatch(1);
      List<Future<JacksonEnumDescription>> futures = new ArrayList<>();
      for (int i = 0; i < 16; i++) {
        futures.add(
            executor.submit(
                () -> {
                  ready.countDown();
                  assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                  return reg.enumDescription(AnEnum.class);
                }));
      }

      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      start.countDown();

      JacksonEnumDescription first = futures.get(0).get(10, TimeUnit.SECONDS);
      for (Future<JacksonEnumDescription> future : futures) {
        assertThat(future.get(10, TimeUnit.SECONDS)).isSameAs(first);
      }
      assertThat(reg.findIdent(AnEnum.class.getName() + "." + AnEnum.ENUM_VALUE_2.name()))
          .isNotNull();
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void selectsFieldsOfObjectsInOptionals() {
    for (TypeRegistry registry : registries()) {
      OptionalBeans input = new OptionalBeans();
      input.bean = Optional.of(new Item());
      input.beans = List.of(Optional.of(new Item()));
      input.beansByName = Map.of("a", Optional.of(new Item()));
      for (String expression :
          List.of(
              "x.bean.name == 'v'",
              "has(x.bean.name)",
              "x.bean.numbers[0] == 1",
              "x.beans[0].name == 'v'",
              "x.beans.all(b, b.name == 'v')",
              "x.beansByName.a.name == 'v'",
              "x.beansByName['a'].numbers[0] == 1",
              "dyn(x.bean).name == 'v'")) {
        assertEveryPlan(registry, OptionalBeans.class, expression, input, BoolT.True);
      }
      input.bean = Optional.empty();
      assertEveryPlan(registry, OptionalBeans.class, "x.bean == null", input, BoolT.True);
      assertEveryPlan(
          registry, OptionalBeans.class, "x.bean.name == 'v' || true", input, BoolT.True);
    }
  }

  @Test
  void resolvesStandardTypeNames() {
    for (TypeRegistry registry : registries()) {
      for (String expression :
          List.of(
              "type(1) == int",
              "type(1u) == uint",
              "type(true) == bool",
              "type(1.0) == double",
              "type('') == string",
              "type(b'') == bytes",
              "type([]) == list",
              "type({}) == map",
              "type(int) == type",
              "type(null) == null_type",
              "type(x.name) in [int, string]")) {
        assertEveryPlan(registry, Item.class, expression, new Item(), BoolT.True);
      }
      assertThat(registry.findIdent("no_such_type")).isNull();
    }
  }

  @Test
  void objectsThatJacksonCannotDescribeAreErrors() {
    for (TypeRegistry registry : registries()) {
      AnyValues input = new AnyValues();
      input.values = List.of(1, new Conflicting());
      assertThat(registry.nativeToValue(new Conflicting()))
          .isInstanceOf(Err.class)
          .asString()
          .contains(Conflicting.class.getName());
      for (String expression :
          List.of("5 in x.values || true", "x.values.exists(v, v == 'a') || true")) {
        assertEveryPlan(registry, AnyValues.class, expression, input, BoolT.True);
      }
    }
  }

  @Test
  void abortsAndJvmErrorsInsideGettersAreNotErrors() {
    for (TypeRegistry registry : registries()) {
      Env env =
          Env.newCustomEnv(
              registry,
              List.of(
                  Library.StdLib(),
                  EnvOption.types(FailingGetters.class),
                  EnvOption.declarations(
                      Decls.newVar("x", Decls.newObjectType(FailingGetters.class.getName())))));
      for (EvalOption option :
          List.of(
              EvalOption.OptOptimize, EvalOption.OptDisableNativeEval, EvalOption.OptTrackState)) {
        for (String expression :
            List.of("x.aborted || true", "[x].exists(y, y.aborted) || true", "dyn(x).aborted")) {
          Program program =
              env.program(env.compile(expression).getAst(), ProgramOption.evalOptions(option));
          assertThatThrownBy(() -> program.eval(Map.of("x", new FailingGetters())))
              .as("%s with %s", expression, option)
              .isInstanceOf(OperationAbortedException.class);
        }
        Program program =
            env.program(
                env.compile("x.assertion || true").getAst(), ProgramOption.evalOptions(option));
        assertThatThrownBy(() -> program.eval(Map.of("x", new FailingGetters())))
            .as("%s", option)
            .isInstanceOf(AssertionError.class)
            .hasMessage("failed");
        // Other exceptions are CEL errors.
        assertThat(
                env.program(
                        env.compile("x.exception || true").getAst(),
                        ProgramOption.evalOptions(option))
                    .eval(Map.of("x", new FailingGetters()))
                    .getVal())
            .isEqualTo(BoolT.True);
      }
    }
  }

  private static List<TypeRegistry> registries() {
    return List.of(Jackson3Registry.newRegistry(), Jackson3Registry.newExactAggregateRegistry());
  }

  private static void assertEveryPlan(
      TypeRegistry registry, Class<?> type, String expression, Object input, Val expected) {
    Env env =
        Env.newCustomEnv(
            registry,
            List.of(
                Library.StdLib(),
                EnvOption.types(type),
                EnvOption.declarations(Decls.newVar("x", Decls.newObjectType(type.getName())))));
    var compiled = env.compile(expression);
    assertThat(compiled.hasIssues()).as(compiled.getIssues().toString()).isFalse();
    for (EvalOption option :
        List.of(
            EvalOption.OptOptimize,
            EvalOption.OptDisableNativeEval,
            EvalOption.OptPartialEval,
            EvalOption.OptTrackState,
            EvalOption.OptExhaustiveEval)) {
      assertThat(
              env.program(compiled.getAst(), ProgramOption.evalOptions(option))
                  .eval(Map.of("x", input))
                  .getVal())
          .as("%s with %s and %s", expression, option, registry.getClass().getSimpleName())
          .isEqualTo(expected);
    }
  }

  public static final class Item {
    public String name = "v";
    public List<Long> numbers = List.of(1L);
  }

  public static final class OptionalBeans {
    public Optional<Item> bean;
    public List<Optional<Item>> beans;
    public Map<String, Optional<Item>> beansByName;
  }

  public static final class AnyValues {
    public List<Object> values;
  }

  public static final class Conflicting {
    @JsonProperty("same")
    public String getOne() {
      return "1";
    }

    @JsonProperty("same")
    public String getTwo() {
      return "2";
    }
  }

  public static final class FailingGetters {
    public boolean isAborted() {
      Env env = Env.newEnv();
      var evaluation = env.program(env.compile("true").getAst()).evalCancelable(Map.of());
      evaluation.cancel();
      return evaluation.eval().getVal() == BoolT.True;
    }

    public boolean isAssertion() {
      throw new AssertionError("failed");
    }

    public boolean isException() {
      throw new IllegalStateException("failed");
    }
  }
}
