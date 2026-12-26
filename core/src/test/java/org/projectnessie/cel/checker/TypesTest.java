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
package org.projectnessie.cel.checker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.projectnessie.cel.checker.Mapping.newLimitedMapping;
import static org.projectnessie.cel.checker.Mapping.newMapping;

import com.google.api.expr.v1alpha1.Type;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.projectnessie.cel.Env;
import org.projectnessie.cel.Env.AstIssuesTuple;

public class TypesTest {

  private static final Type A = Decls.newTypeParamType("A");
  private static final Type B = Decls.newTypeParamType("B");

  @Test
  void failedAssignmentChangesNothing() {
    Mapping mapping = newMapping();
    assertThat(Types.isAssignable(mapping, Decls.Int, A)).isTrue();

    assertThat(
            Types.isAssignableList(
                mapping,
                List.of(Decls.newWrapperType(Decls.Int), Decls.String, Decls.String),
                List.of(A, B, A)))
        .isFalse();

    assertThat(mapping.find(A)).isEqualTo(Decls.Int);
    assertThat(mapping.find(B)).isNull();
    assertThat(Types.isAssignableList(mapping, List.of(Decls.Int, Decls.Bool), List.of(A, B)))
        .isTrue();
    assertThat(mapping.find(B)).isEqualTo(Decls.Bool);
  }

  @Test
  void onlyTypeParametersAreSubstituted() {
    Mapping mapping = newMapping();
    mapping.add(A, Decls.Int);

    Type message = Decls.newObjectType("A");
    assertThat(Types.substitute(mapping, message, false)).isEqualTo(message);
    assertThat(
            Types.substitute(
                mapping, Decls.newFunctionType(A, List.of(message, Decls.newMapType(A, B))), false))
        .isEqualTo(
            Decls.newFunctionType(Decls.Int, List.of(message, Decls.newMapType(Decls.Int, B))));
    assertThat(
            Types.substitute(
                mapping,
                Decls.newAbstractType("x", List.of(B, Decls.newTypeType(A), Decls.newListType(B))),
                true))
        .isEqualTo(
            Decls.newAbstractType(
                "x",
                List.of(Decls.Dyn, Decls.newTypeType(Decls.Int), Decls.newListType(Decls.Dyn))));
  }

  @Test
  void unchangedTypesAreNotCopied() {
    Type type = Decls.newMapType(Decls.String, Decls.newListType(A));
    assertThat(Types.substitute(newMapping(), type, false)).isSameAs(type);
  }

  @Test
  void typeSize() {
    Type type = Decls.Int;
    for (int size = 1; size < Mapping.MAX_TYPE_SIZE; size++) {
      type = Decls.newListType(type);
    }
    assertThat(Types.substitute(newLimitedMapping(), type, false)).isSameAs(type);

    Type tooLarge = Decls.newListType(type);
    assertThat(Types.substitute(newMapping(), tooLarge, false)).isSameAs(tooLarge);
    assertThatThrownBy(() -> Types.substitute(newLimitedMapping(), tooLarge, false))
        .isInstanceOf(Mapping.TypeSizeException.class);
  }

  /** The type of each of these expressions has twice the size of the type of its operand. */
  @ParameterizedTest
  @ValueSource(strings = {"[1]|.map(i, {i: i})", "[[]]|.map(i, {i: i})", "[1]|.map(i, [{i: [i]}])"})
  @Timeout(20)
  void exponentialTypes(String parts) {
    String start = parts.substring(0, parts.indexOf('|'));
    String step = parts.substring(parts.indexOf('|') + 1);
    assertThat(check(start + step.repeat(7)).hasIssues()).isFalse();
    for (int n : new int[] {10, 20, 60, 200}) {
      assertThat(check(start + step.repeat(n)).getIssues().toString())
          .startsWith("ERROR: <input>:1:")
          .contains("expression type size exceeds limit: 1000");
    }
  }

  /**
   * The checker must neither copy its state for each operator, nor the types of the expressions.
   */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "1 == 1|' && 1 == 1'|''",
        "1 in [1]|' && 1 in [1]'|''",
        "[[]].map(i, {i: i}).map(i, {i: i}).map(i, {i: i}).map(i, {i: i}).map(i, [i|', i'|'])'",
      })
  @Timeout(20)
  void longExpressions(String start, String repeated, String end) {
    assertThat(check(start + repeated.repeat(8_000) + end).hasIssues()).isFalse();
  }

  private static AstIssuesTuple check(String source) {
    Env env = Env.newEnv();
    AstIssuesTuple parsed = env.parse(source);
    assertThat(parsed.hasIssues()).describedAs("%s", parsed.getIssues()).isFalse();
    return env.check(parsed.getAst());
  }
}
