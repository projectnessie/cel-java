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
package org.projectnessie.cel.tools;

import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.projectnessie.cel.common.types.Err.newErr;
import static org.projectnessie.cel.common.types.StringT.stringOf;

import com.google.api.expr.v1alpha1.Constant;
import com.google.api.expr.v1alpha1.Decl;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.projectnessie.cel.EnvOption;
import org.projectnessie.cel.Library;
import org.projectnessie.cel.ProgramOption;
import org.projectnessie.cel.RegexEngine;
import org.projectnessie.cel.checker.Decls;
import org.projectnessie.cel.common.types.IntT;
import org.projectnessie.cel.common.types.ListT;
import org.projectnessie.cel.common.types.MapT;
import org.projectnessie.cel.common.types.Overloads;
import org.projectnessie.cel.common.types.StringT;
import org.projectnessie.cel.common.types.UnknownT;
import org.projectnessie.cel.common.types.pb.ProtoTypeRegistry;
import org.projectnessie.cel.common.types.ref.TypeRegistry;
import org.projectnessie.cel.common.types.ref.Val;
import org.projectnessie.cel.interpreter.ActivationFunction;
import org.projectnessie.cel.interpreter.functions.Overload;
import org.projectnessie.cel.toolstests.Dummy;

@SuppressWarnings("deprecation")
class ScriptHostTest {
  private static final String AUTHORIZATION_EXPRESSION =
      "resource.service == \"storage.googleapis.com\""
          + " && resource.type == \"storage.googleapis.com/Object\""
          + " && resource.name.startsWith(\"projects/_/buckets/example/objects/reports/\")"
          + " && request.time < timestamp(\"2026-08-01T00:00:00Z\")";

  @Test
  void checkedPlanningPreservesCrossTypeListMembership() throws Exception {
    for (String expression : List.of("dyn(1.0) in [1]", "dyn(1) in [1.0]", "dyn(1u) in [1]")) {
      Script optimized = ScriptHost.newBuilder().build().buildScript(expression).build();
      Script unoptimized =
          ScriptHost.newBuilder().disableOptimize().build().buildScript(expression).build();
      assertThat(optimized.execute(Boolean.class, Map.of())).isTrue();
      assertThat(unoptimized.execute(Boolean.class, Map.of())).isTrue();
    }
    Script mismatch = ScriptHost.newBuilder().build().buildScript("dyn('1') in [1]").build();
    assertThat(mismatch.execute(Boolean.class, Map.of())).isFalse();
  }

  @Test
  void foldedMembershipErrorsAreHandledAtEvaluationTime() throws Exception {
    ScriptHost host = ScriptHost.newBuilder().build();
    String membership = "{'k': 1} in [{'k': 1, string(b'k'): 2}]";
    Script skipped = host.buildScript("true || (" + membership + ")").build();
    assertThat(skipped.execute(Boolean.class, Map.of())).isTrue();

    Script evaluated = host.buildScript(membership).build();
    assertThatThrownBy(() -> evaluated.execute(Boolean.class, Map.of()))
        .isInstanceOf(ScriptExecutionException.class)
        .hasMessageContaining("repeated key");
  }

  @Test
  void basic() throws Exception {
    ScriptHost scriptHost = ScriptHost.newBuilder().build();

    // create the script, will be parsed and checked
    Script script =
        scriptHost
            .buildScript("x + ' ' + y")
            // Variable declarations - we need `x` and `y` in this example
            .withDeclarations(Decls.newVar("x", Decls.String), Decls.newVar("y", Decls.String))
            .build();

    Map<String, Object> arguments = new HashMap<>();
    arguments.put("x", "hello");
    arguments.put("y", "world");

    String result = script.executeWithActivation(String.class, arguments);

    assertThat(result).isEqualTo("hello world");
  }

  @Test
  void function() throws Exception {
    ScriptHost scriptHost = ScriptHost.newBuilder().build();

    // create the script, will be parsed and checked
    Script script =
        scriptHost
            .buildScript("x + ' ' + y")
            // Variable declarations - we need `x` and `y` in this example
            .withDeclarations(Decls.newVar("x", Decls.String), Decls.newVar("y", Decls.String))
            .build();

    String result =
        script.executeWithActivation(
            String.class,
            arg -> {
              if ("x".equals(arg)) {
                return "hello";
              } else if ("y".equals(arg)) {
                return "world";
              } else {
                return ActivationFunction.ABSENT;
              }
            });

    assertThat(result).isEqualTo("hello world");
  }

  @Test
  void executeValReturnsCelNativeResult() throws Exception {
    ScriptHost scriptHost = ScriptHost.newBuilder().build();

    Script listScript = scriptHost.buildScript("[1, 2, 3]").build();
    Val list = listScript.executeWithActivation(Val.class, Collections.emptyMap());
    assertThat(list).isInstanceOf(ListT.class);
    assertThat((Object[]) list.value()).containsExactly(1L, 2L, 3L);

    Script mapScript = scriptHost.buildScript("{\"a\": 1, \"b\": 2}").build();
    Val map = mapScript.executeWithActivation(Val.class, Collections.emptyMap());
    assertThat(map).isInstanceOf(MapT.class);
    Map<String, Long> expectedMap = new HashMap<>();
    expectedMap.put("a", 1L);
    expectedMap.put("b", 2L);
    assertThat(map.value()).isEqualTo(expectedMap);
  }

  @Test
  void executeObjectStillConvertsToNativeResult() throws Exception {
    Script script = ScriptHost.newBuilder().build().buildScript("[1, 2, 3]").build();

    Object result = script.executeWithActivation(Object.class, Collections.emptyMap());

    assertThat(result).isEqualTo(Arrays.asList(1L, 2L, 3L));
  }

  @Test
  void optimizationFoldsConstantConversionAtBuildWhileDisableOptimizeDefersIt() throws Exception {
    AtomicInteger optimizedCalls = new AtomicInteger();
    Script optimized =
        ScriptHost.newBuilder()
            .build()
            .buildScript("int(\"ignored\")")
            .withLibraries(new CountingStringToIntLibrary(optimizedCalls))
            .build();

    assertThat(optimizedCalls).hasValue(1);
    assertThat(optimized.executeWithActivation(Integer.class, Collections.emptyMap()))
        .isEqualTo(42);
    assertThat(optimized.executeWithActivation(Integer.class, Collections.emptyMap()))
        .isEqualTo(42);
    assertThat(optimizedCalls).hasValue(1);

    AtomicInteger unoptimizedCalls = new AtomicInteger();
    Script unoptimized =
        ScriptHost.newBuilder()
            .disableOptimize()
            .build()
            .buildScript("int(\"ignored\")")
            .withLibraries(new CountingStringToIntLibrary(unoptimizedCalls))
            .build();

    assertThat(unoptimizedCalls).hasValue(0);
    assertThat(unoptimized.executeWithActivation(Integer.class, Collections.emptyMap()))
        .isEqualTo(42);
    assertThat(unoptimized.executeWithActivation(Integer.class, Collections.emptyMap()))
        .isEqualTo(42);
    assertThat(unoptimizedCalls).hasValue(2);
  }

  @Test
  void selectsRegexEngineForAllScripts() throws Exception {
    Script javaScript =
        ScriptHost.newBuilder().build().buildScript("'ab'.matches('a(?=b)')").build();
    assertThat(javaScript.execute(Boolean.class, Map.of())).isTrue();

    ScriptHost re2Host = ScriptHost.newBuilder().regexEngine(RegexEngine.RE2).build();
    Script portable = re2Host.buildScript("'abc'.matches('b')").build();
    Script javaOnly = re2Host.buildScript("'ab'.matches('a(?=b)')").build();

    assertThat(portable.execute(Boolean.class, Map.of())).isTrue();
    assertThatThrownBy(() -> javaOnly.execute(Boolean.class, Map.of()))
        .isInstanceOf(ScriptExecutionException.class);
  }

  @Test
  void keepsTheRegexEngineOfALibrary() throws Exception {
    Script library =
        ScriptHost.newBuilder()
            .build()
            .buildScript("'ab'.matches('a(?=b)')")
            .withLibraries(new RegexEngineLibrary())
            .build();
    assertThatThrownBy(() -> library.execute(Boolean.class, Map.of()))
        .isInstanceOf(ScriptExecutionException.class);

    Script host =
        ScriptHost.newBuilder()
            .regexEngine(RegexEngine.JAVA)
            .build()
            .buildScript("'ab'.matches('a(?=b)')")
            .withLibraries(new RegexEngineLibrary())
            .build();
    assertThat(host.execute(Boolean.class, Map.of())).isTrue();
  }

  @Test
  void rejectsNullRegexEngine() {
    assertThatThrownBy(() -> ScriptHost.newBuilder().regexEngine(null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("regexEngine");
  }

  @Test
  void execFail() throws Exception {
    ScriptHost scriptHost = ScriptHost.newBuilder().build();

    // create the script, will be parsed and checked
    Script script = scriptHost.buildScript("1/0 != 0").build();

    assertThatThrownBy(
            () -> script.executeWithActivation(String.class, singletonMap("x", "hello world")))
        .isInstanceOf(ScriptExecutionException.class)
        .hasMessage("divide by zero");
  }

  @Test
  void badSyntax() {
    ScriptHost scriptHost = ScriptHost.newBuilder().build();

    assertThatThrownBy(() -> scriptHost.buildScript("-.,").build())
        .isInstanceOf(ScriptCreateException.class)
        .hasMessageContaining("Found string \",\"")
        .hasMessageContaining("Was expecting: IDENTIFIER");
  }

  @Test
  void skippedConversionErrorsOfDeclaredConstantsDoNotFailBuild() throws Exception {
    Decl bad =
        Decls.newConst("bad", Decls.String, Constant.newBuilder().setStringValue("oops").build());
    for (ScriptHost scriptHost :
        List.of(
            ScriptHost.newBuilder().build(), ScriptHost.newBuilder().disableOptimize().build())) {
      Script script = scriptHost.buildScript("true || int(bad) == 0").withDeclarations(bad).build();
      assertThat(script.execute(Boolean.class, Map.of())).isTrue();
    }
  }

  @Test
  void checkFailure() {
    ScriptHost scriptHost = ScriptHost.newBuilder().build();

    assertThatThrownBy(() -> scriptHost.buildScript("x").build())
        .isInstanceOf(ScriptCreateException.class)
        .hasMessageStartingWith(
            "check failed: ERROR: <input>:1:1: undeclared reference to 'x' (in container '')");
  }

  @Test
  void library() throws Exception {
    class MyLib implements Library {
      @Override
      public List<EnvOption> getCompileOptions() {
        return Collections.singletonList(
            EnvOption.declarations(
                Decls.newFunction(
                    "foo", Decls.newOverload("foo_void", Collections.emptyList(), Decls.Int))));
      }

      @Override
      public List<ProgramOption> getProgramOptions() {
        return Collections.singletonList(
            ProgramOption.functions(Overload.function("foo", e -> IntT.intOf(42))));
      }
    }

    ScriptHost scriptHost = ScriptHost.newBuilder().build();

    Script script = scriptHost.buildScript("foo()").withLibraries(new MyLib()).build();

    assertThat(script.executeWithActivation(Integer.class, Collections.emptyMap())).isEqualTo(42);
  }

  @Test
  void readmeExample() throws Exception {
    ScriptHost scriptHost = ScriptHost.newBuilder().build();

    Script script =
        scriptHost
            .buildScript("inp.Property1 == checkName")
            .withDeclarations(
                Decls.newVar(
                    "inp", Decls.newObjectType(Dummy.MyPojo.getDescriptor().getFullName())),
                Decls.newVar("checkName", Decls.String))
            .withTypes(Dummy.MyPojo.getDefaultInstance())
            .build();

    Dummy.MyPojo pojo = Dummy.MyPojo.newBuilder().setProperty1("test").build();

    String checkName = "test";

    Map<String, Object> arguments = new HashMap<>();
    arguments.put("inp", pojo);
    arguments.put("checkName", checkName);

    assertThat(script.executeWithActivation(Boolean.class, arguments)).isTrue();
  }

  @Test
  void suppliedRegistryIsSnapshottedAndBuilderTypesAccumulateIdempotently() throws Exception {
    ProtoTypeRegistry supplied = ProtoTypeRegistry.newEmptyRegistry();
    ScriptHost host = ScriptHost.newBuilder().registry(supplied).build();
    String messageType = Dummy.MyPojo.getDescriptor().getFullName();

    for (int i = 0; i < 3; i++) {
      Script script =
          host.buildScript("inp.Property1")
              .withDeclarations(Decls.newVar("inp", Decls.newObjectType(messageType)))
              .withTypes(Dummy.MyPojo.getDefaultInstance())
              .build();
      assertThat(
              script.executeWithActivation(
                  String.class,
                  Map.of("inp", Dummy.MyPojo.newBuilder().setProperty1("value").build())))
          .isEqualTo("value");
    }

    assertThat(supplied.findType(messageType)).isNull();

    Script scriptWithoutRepeatedType =
        host.buildScript("inp.Property1")
            .withDeclarations(Decls.newVar("inp", Decls.newObjectType(messageType)))
            .build();
    assertThat(
            scriptWithoutRepeatedType.executeWithActivation(
                String.class,
                Map.of("inp", Dummy.MyPojo.newBuilder().setProperty1("accumulated").build())))
        .isEqualTo("accumulated");
  }

  @Test
  void repeatedProtoTypesAreIdempotentForGeneralAndExactRegistries() throws Exception {
    for (TypeRegistry registry :
        List.of(ProtoTypeRegistry.newRegistry(), ProtoTypeRegistry.newExactAggregateRegistry())) {
      ScriptHost host = ScriptHost.newBuilder().registry(registry).build();
      for (int i = 0; i < 3; i++) {
        Script script =
            host.buildScript("inp.Property1")
                .withDeclarations(
                    Decls.newVar(
                        "inp", Decls.newObjectType(Dummy.MyPojo.getDescriptor().getFullName())))
                .withTypes(Dummy.MyPojo.getDefaultInstance())
                .build();
        assertThat(
                script.executeWithActivation(
                    String.class,
                    Map.of("inp", Dummy.MyPojo.newBuilder().setProperty1("value").build())))
            .isEqualTo("value");
      }
    }
  }

  @Test
  void authorizationExpressionExample() throws Exception {
    Script script = authorizationScript();

    assertThat(grants(script, authorizationArguments("storage.googleapis.com"))).isTrue();
    assertThat(grants(script, authorizationArguments("compute.googleapis.com"))).isFalse();
  }

  @Test
  void authorizationExpressionCompileOnceEvaluateMany() throws Exception {
    Script script = authorizationScript();

    assertThat(
            grants(
                script,
                authorizationArguments(
                    "storage.googleapis.com",
                    "storage.googleapis.com/Object",
                    "projects/_/buckets/example/objects/reports/q1.csv",
                    Instant.parse("2026-07-31T23:59:59Z"))))
        .isTrue();
    assertThat(
            grants(
                script,
                authorizationArguments(
                    "compute.googleapis.com",
                    "storage.googleapis.com/Object",
                    "projects/_/buckets/example/objects/reports/q1.csv",
                    Instant.parse("2026-07-31T23:59:59Z"))))
        .isFalse();
    assertThat(
            grants(
                script,
                authorizationArguments(
                    "storage.googleapis.com",
                    "storage.googleapis.com/Bucket",
                    "projects/_/buckets/example/objects/reports/q1.csv",
                    Instant.parse("2026-07-31T23:59:59Z"))))
        .isFalse();
    assertThat(
            grants(
                script,
                authorizationArguments(
                    "storage.googleapis.com",
                    "storage.googleapis.com/Object",
                    "projects/_/buckets/example/objects/private/q1.csv",
                    Instant.parse("2026-07-31T23:59:59Z"))))
        .isFalse();
    assertThat(
            grants(
                script,
                authorizationArguments(
                    "storage.googleapis.com",
                    "storage.googleapis.com/Object",
                    "projects/_/buckets/example/objects/reports/q1.csv",
                    Instant.parse("2026-08-01T00:00:00Z"))))
        .isFalse();
  }

  @Test
  void authorizationExpressionRejectsNonBooleanResult() throws Exception {
    Script script = ScriptHost.newBuilder().build().buildScript("\"not a decision\"").build();

    assertThat(grants(script, Collections.emptyMap())).isFalse();
  }

  @Test
  void authorizationExpressionRuntimeErrorIsNonGranting() throws Exception {
    Script script = authorizationScript();
    Map<String, Object> arguments = authorizationArguments("storage.googleapis.com");
    arguments.remove("resource.name");

    assertThatThrownBy(() -> script.executeWithActivation(Boolean.class, arguments))
        .isInstanceOf(ScriptExecutionException.class);
    assertThat(grants(script, arguments)).isFalse();
  }

  @Test
  void authorizationExpressionCheckFailureIsDeterministic() {
    assertThatThrownBy(
            () ->
                ScriptHost.newBuilder()
                    .build()
                    .buildScript("resource.name == missing")
                    .withDeclarations(Decls.newVar("resource.name", Decls.String))
                    .build())
        .isInstanceOf(ScriptCreateException.class)
        .hasMessageStartingWith("check failed:");
  }

  @Test
  void customGlobalFunctionLibrary() throws Exception {
    Script script =
        ScriptHost.newBuilder()
            .build()
            .buildScript("getAttribute(\"environment\", \"unknown\") == \"prod\"")
            .withLibraries(new AttributeLibrary("prod"))
            .build();

    assertThat(grants(script, Collections.emptyMap())).isTrue();

    Script defaultScript =
        ScriptHost.newBuilder()
            .build()
            .buildScript("getAttribute(\"missing\", \"unknown\") == \"prod\"")
            .withLibraries(new AttributeLibrary("prod"))
            .build();

    assertThat(grants(defaultScript, Collections.emptyMap())).isFalse();
  }

  @Test
  void customGlobalFunctionErrorIsNonGranting() throws Exception {
    Script script =
        ScriptHost.newBuilder()
            .build()
            .buildScript("getAttribute(\"error\", \"unknown\") == \"prod\"")
            .withLibraries(new AttributeLibrary("prod"))
            .build();

    assertThatThrownBy(() -> script.executeWithActivation(Boolean.class, Collections.emptyMap()))
        .isInstanceOf(ScriptExecutionException.class)
        .hasMessageContaining("forced getAttribute error");
    assertThat(grants(script, Collections.emptyMap())).isFalse();
  }

  @Test
  void unknownResultIsReturnedOnlyAsCelValue() throws Exception {
    Script script =
        ScriptHost.newBuilder()
            .build()
            .buildScript("x")
            .withDeclarations(Decls.newVar("x", Decls.Int))
            .build();
    Map<String, Object> arguments = Collections.singletonMap("x", UnknownT.unknownOf(7));

    assertThat(script.executeWithActivation(Val.class, arguments)).isEqualTo(UnknownT.unknownOf(7));
    assertThat(script.executeWithActivation(Object.class, arguments))
        .isEqualTo(UnknownT.unknownOf(7));
    assertThatThrownBy(() -> script.executeWithActivation(Long.class, arguments))
        .isInstanceOf(ScriptExecutionException.class)
        .hasMessage(
            "script returned unknown unknown{7}, but expected result type is java.lang.Long");
  }

  @Test
  void customReceiverFunctionLibrary() throws Exception {
    Script script =
        ScriptHost.newBuilder()
            .build()
            .buildScript(
                "resource.name.extractAfter(\"projects/_/buckets/example/objects/\")"
                    + " == \"reports/q1.csv\"")
            .withDeclarations(Decls.newVar("resource.name", Decls.String))
            .withLibraries(new ExtractAfterLibrary())
            .build();

    assertThat(
            grants(
                script,
                Collections.singletonMap(
                    "resource.name", "projects/_/buckets/example/objects/reports/q1.csv")))
        .isTrue();
    assertThat(
            grants(
                script,
                Collections.singletonMap(
                    "resource.name", "projects/_/buckets/example/objects/private/q1.csv")))
        .isFalse();
  }

  @Test
  void customReceiverFunctionErrorIsNonGranting() throws Exception {
    Script script =
        ScriptHost.newBuilder()
            .build()
            .buildScript("resource.name.extractAfter(\"error\") == \"reports/q1.csv\"")
            .withDeclarations(Decls.newVar("resource.name", Decls.String))
            .withLibraries(new ExtractAfterLibrary())
            .build();

    assertThat(
            grants(
                script,
                Collections.singletonMap(
                    "resource.name", "projects/_/buckets/example/objects/reports/q1.csv")))
        .isFalse();
    assertThatThrownBy(
            () ->
                script.executeWithActivation(
                    Boolean.class,
                    Collections.singletonMap(
                        "resource.name", "projects/_/buckets/example/objects/reports/q1.csv")))
        .isInstanceOf(ScriptExecutionException.class)
        .hasMessageContaining("forced extractAfter error");
  }

  private static Script authorizationScript() throws ScriptCreateException {
    return ScriptHost.newBuilder()
        .build()
        .buildScript(AUTHORIZATION_EXPRESSION)
        .withDeclarations(
            Decls.newVar("resource.service", Decls.String),
            Decls.newVar("resource.type", Decls.String),
            Decls.newVar("resource.name", Decls.String),
            Decls.newVar("request.time", Decls.Timestamp))
        .build();
  }

  private static Map<String, Object> authorizationArguments(String service) {
    return authorizationArguments(
        service,
        "storage.googleapis.com/Object",
        "projects/_/buckets/example/objects/reports/q1.csv",
        Instant.parse("2026-07-31T23:59:59Z"));
  }

  private static Map<String, Object> authorizationArguments(
      String service, String type, String name, Instant requestTime) {
    Map<String, Object> arguments = new HashMap<>();
    arguments.put("resource.service", service);
    arguments.put("resource.type", type);
    arguments.put("resource.name", name);
    arguments.put("request.time", requestTime);
    return arguments;
  }

  private static boolean grants(Script script, Map<String, Object> arguments) {
    try {
      return Boolean.TRUE.equals(script.executeWithActivation(Boolean.class, arguments));
    } catch (ScriptException | RuntimeException e) {
      return false;
    }
  }

  private static final class CountingStringToIntLibrary implements Library {
    private final AtomicInteger calls;

    private CountingStringToIntLibrary(AtomicInteger calls) {
      this.calls = calls;
    }

    @Override
    public List<EnvOption> getCompileOptions() {
      return Collections.emptyList();
    }

    @Override
    public List<ProgramOption> getProgramOptions() {
      return Collections.singletonList(
          ProgramOption.functions(
              Overload.unary(
                  Overloads.StringToInt,
                  ignored -> {
                    calls.incrementAndGet();
                    return IntT.intOf(42);
                  })));
    }
  }

  private static final class AttributeLibrary implements Library {
    private final String environment;

    private AttributeLibrary(String environment) {
      this.environment = environment;
    }

    @Override
    public List<EnvOption> getCompileOptions() {
      return Collections.singletonList(
          EnvOption.declarations(
              Decls.newFunction(
                  "getAttribute",
                  Decls.newOverload(
                      "get_attribute_string_string",
                      Arrays.asList(Decls.String, Decls.String),
                      Decls.String))));
    }

    @Override
    public List<ProgramOption> getProgramOptions() {
      return Collections.singletonList(
          ProgramOption.functions(
              Overload.binary(
                  "getAttribute",
                  (keyVal, defaultVal) -> {
                    if (!(keyVal instanceof StringT) || !(defaultVal instanceof StringT)) {
                      return newErr("invalid arguments to getAttribute");
                    }
                    String key = keyVal.value().toString();
                    if ("error".equals(key)) {
                      return newErr("forced getAttribute error");
                    }
                    if ("environment".equals(key)) {
                      return stringOf(environment);
                    }
                    return defaultVal;
                  })));
    }
  }

  private static final class ExtractAfterLibrary implements Library {
    @Override
    public List<EnvOption> getCompileOptions() {
      return Collections.singletonList(
          EnvOption.declarations(
              Decls.newFunction(
                  "extractAfter",
                  Decls.newInstanceOverload(
                      "string_extract_after_string",
                      Arrays.asList(Decls.String, Decls.String),
                      Decls.String))));
    }

    @Override
    public List<ProgramOption> getProgramOptions() {
      return Collections.singletonList(
          ProgramOption.functions(
              Overload.binary(
                  "extractAfter",
                  (valueVal, prefixVal) -> {
                    if (!(valueVal instanceof StringT) || !(prefixVal instanceof StringT)) {
                      return newErr("invalid arguments to extractAfter");
                    }
                    String value = valueVal.value().toString();
                    String prefix = prefixVal.value().toString();
                    if ("error".equals(prefix)) {
                      return newErr("forced extractAfter error");
                    }
                    if (value.startsWith(prefix)) {
                      return stringOf(value.substring(prefix.length()));
                    }
                    return stringOf("");
                  })));
    }
  }

  private static final class RegexEngineLibrary implements Library {
    @Override
    public List<EnvOption> getCompileOptions() {
      return List.of();
    }

    @Override
    public List<ProgramOption> getProgramOptions() {
      return List.of(ProgramOption.regexEngine(RegexEngine.RE2));
    }
  }
}
