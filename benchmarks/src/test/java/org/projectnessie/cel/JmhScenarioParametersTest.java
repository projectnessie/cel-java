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

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Setup;
import org.projectnessie.cel.benchmark.RealWorldWorkloads;
import org.projectnessie.cel.benchmark.RealWorldWorkloads.Scenario;

/**
 * Keeps the JMH {@code @Param} scenario lists in sync with {@link RealWorldWorkloads} and runs
 * every state's trial setup, which verifies each compared configuration against the expected
 * result.
 */
class JmhScenarioParametersTest {
  private static final List<Class<?>> STATES =
      List.of(
          RealWorldHostWorkloadBench.WorkloadState.class,
          RealWorldProtoWorkloadBench.WorkloadState.class,
          RealWorldJackson3WorkloadBench.WorkloadState.class,
          RealWorldLifecycleBench.HostState.class,
          RealWorldLifecycleBench.ProtoState.class,
          RealWorldLifecycleBench.Jackson3State.class,
          // Also a smoke test for the dev.cel comparison classpath.
          DevCelRealWorldComparisonBench.HostState.class,
          DevCelRealWorldComparisonBench.ProtoState.class);

  @Test
  void completeWorkloadBenchmarksCoverTheManifest() {
    assertThat(scenarioIds(RealWorldHostWorkloadBench.WorkloadState.class))
        .containsExactlyInAnyOrderElementsOf(ids(RealWorldWorkloads.hostScenarios()));
    assertThat(scenarioIds(RealWorldPairedWorkloadState.class))
        .containsExactlyInAnyOrderElementsOf(ids(RealWorldWorkloads.pairedScenarios()));
  }

  @Test
  void subsetBenchmarksUseManifestScenarios() {
    List<String> host = ids(RealWorldWorkloads.hostScenarios());
    List<String> paired = ids(RealWorldWorkloads.pairedScenarios());
    assertThat(scenarioIds(RealWorldLifecycleBench.HostState.class)).isSubsetOf(host);
    assertThat(scenarioIds(RealWorldLifecycleBench.PairedState.class)).isSubsetOf(paired);
    assertThat(scenarioIds(DevCelRealWorldComparisonBench.HostState.class)).isSubsetOf(host);
    assertThat(scenarioIds(DevCelRealWorldComparisonBench.ProtoState.class)).isSubsetOf(paired);
  }

  static Stream<Arguments> stateScenarios() {
    return STATES.stream()
        .flatMap(
            state ->
                scenarioIds(state).stream()
                    .map(id -> Arguments.of(state.getSimpleName(), state, id)));
  }

  @ParameterizedTest(name = "{0} {2}")
  @MethodSource("stateScenarios")
  void trialSetupSucceeds(String name, Class<?> stateClass, String scenarioId) throws Exception {
    Object state = stateClass.getConstructor().newInstance();
    scenarioField(stateClass).set(state, scenarioId);
    try {
      setupMethod(stateClass).invoke(state);
    } catch (InvocationTargetException e) {
      throw e.getCause() instanceof Exception cause ? cause : e;
    }
  }

  private static List<String> ids(List<Scenario> scenarios) {
    return scenarios.stream().map(Scenario::id).toList();
  }

  private static List<String> scenarioIds(Class<?> stateClass) {
    return List.of(scenarioField(stateClass).getAnnotation(Param.class).value());
  }

  private static Field scenarioField(Class<?> stateClass) {
    try {
      return stateClass.getField("scenarioId");
    } catch (NoSuchFieldException e) {
      throw new AssertionError(stateClass + " has no scenarioId parameter", e);
    }
  }

  private static Method setupMethod(Class<?> stateClass) {
    return Stream.of(stateClass.getMethods())
        .filter(method -> method.isAnnotationPresent(Setup.class))
        .findFirst()
        .orElseThrow(() -> new AssertionError(stateClass + " has no @Setup method"));
  }
}
