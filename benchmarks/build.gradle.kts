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

plugins {
  `java-library`
  alias(libs.plugins.jmh)
  id("cel-conventions")
}

dependencies {
  implementation(project(":cel-core"))
  implementation(project(":cel-jackson3"))
  // Protobuf 4, the runtime the dev.cel comparison library is built against.
  implementation(project(":cel-generated-pb"))
  implementation(testFixtures(project(":cel-generated-pb")))
  implementation(libs.protobuf.java)

  testImplementation(platform(libs.junit.bom))
  testImplementation(libs.bundles.junit.testing)
  // Lets tests run every JMH state's trial setup, including the dev.cel comparison.
  testImplementation(sourceSets["jmh"].output)
  testImplementation(libs.jmh.core)
  testImplementation(libs.cel.expr.java)
  testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine")
  testRuntimeOnly("org.junit.platform:junit-platform-launcher")

  jmhImplementation(libs.jmh.core)
  jmhAnnotationProcessor(libs.jmh.generator.annprocess)
  jmhImplementation(libs.cel.expr.java)
}

jmh {
  jmhVersion.set(libs.versions.jmh.get())
  // Tests depend on the JMH classes (see JmhScenarioParametersTest), not the other way around.
  includeTests.set(false)
}
