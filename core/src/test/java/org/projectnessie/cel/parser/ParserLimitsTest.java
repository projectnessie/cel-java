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
package org.projectnessie.cel.parser;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.projectnessie.cel.Env;
import org.projectnessie.cel.Env.AstIssuesTuple;
import org.projectnessie.cel.common.Source;
import org.projectnessie.cel.parser.Parser.ParseResult;

public class ParserLimitsTest {

  private static final int LIMIT = 250;

  /** Start, middle, and end of an expression. Start and end are repeated. */
  static Stream<String[]> nestedExpressions() {
    return Stream.of(
        new String[] {"(", "1", ")"},
        new String[] {"[", "1", "]"},
        new String[] {"[1, ", "1", "]"},
        new String[] {"[", "1", ", 1]"},
        new String[] {"[?", "1", "]"},
        new String[] {"f(", "1", ")"},
        new String[] {"f(1, ", "1", ")"},
        new String[] {"{1: ", "1", "}"},
        new String[] {"{1: 1, 1: ", "1", "}"},
        new String[] {"M{a: 1, a: ", "1", "}"},
        new String[] {"x[", "1", "]"},
        new String[] {"true ? 1 : ", "1", ""},
        // Chains, which the parser reads without recursion
        new String[] {"", "1", " + 1"},
        new String[] {"", "1", " * 1"},
        new String[] {"", "1", " == 1"},
        new String[] {"", "x", ".a"},
        new String[] {"", "x", ".?a"},
        new String[] {"", "x", "[0]"},
        new String[] {"", "x", ".f(1)"},
        new String[] {"", "x", ".map(i, 1)"});
  }

  @ParameterizedTest
  @MethodSource("nestedExpressions")
  void nesting(String start, String middle, String end) {
    assertThat(parse(start, middle, end, 200).hasErrors()).isFalse();
    for (int n : new int[] {LIMIT, 1_000, 5_000}) {
      assertThat(parse(start, middle, end, n).getErrors().toDisplayString())
          .isEqualTo("ERROR: <input>:-1:0: expression recursion limit exceeded: 250");
    }
  }

  private static ParseResult parse(String start, String middle, String end, int n) {
    return Parser.parseAllMacros(Source.newTextSource(start.repeat(n) + middle + end.repeat(n)));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "a + b + c + d",
        "a.b.c.d",
        "a[0][0][0]",
        "a < (b * c)",
        "[a.b.c]",
        "(a + b).d",
        "[a, b].c.d",
        "a && b && c && d && e && f"
      })
  void maxRecursionDepth(String source) {
    assertThat(parse(source, 4).hasErrors()).isFalse();
    if (!source.contains("&&")) {
      assertThat(parse(source, 3).getErrors().toDisplayString())
          .isEqualTo("ERROR: <input>:-1:0: expression recursion limit exceeded: 3");
    }
  }

  private static ParseResult parse(String source, int maxRecursionDepth) {
    return Parser.parse(
        Options.builder().maxRecursionDepth(maxRecursionDepth).build(),
        Source.newTextSource(source));
  }

  /** Neither the checker nor the evaluation needs more stack than the parser permits. */
  @ParameterizedTest
  @ValueSource(strings = {"map", "filter", "exists", "all", "exists_one"})
  void nestedMacros(String macro) {
    boolean map = macro.equals("map");
    String start = "[1]." + macro + "(i, ";
    // The result of a filter needs a comparison, which is another level.
    boolean filter = macro.equals("filter");
    int n = filter ? 120 : 240;
    String source = start.repeat(n) + (map ? "i" : "true") + (filter ? ") == [1]" : ")").repeat(n);
    AstIssuesTuple parsed = Env.newEnv().parse(source);
    assertThat(parsed.hasIssues()).describedAs("%s", parsed.getIssues()).isFalse();
    AstIssuesTuple checked = Env.newEnv().check(parsed.getAst());
    assertThat(checked.hasIssues()).describedAs("%s", checked.getIssues()).isFalse();
    assertThat(Env.newEnv().program(checked.getAst()).eval(Map.of()).getVal()).isNotNull();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "[1, -]|5",
        "[1, (]|5",
        "f(1, a.)|7",
        "{1: 2, 3}|8",
        "{1: 2, 3: }|10",
        "M{a: 1, b}|9",
        "f(1, )|3",
        "[1, , 2]|4"
      })
  void errorAfterComma(String source, int column) {
    assertThat(Parser.parseAllMacros(Source.newTextSource(source)).getErrors().toDisplayString())
        .startsWith("ERROR: <input>:1:" + (column + 1) + ": ");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"[1, 2, ]", "{1: 2, 3: 4, }", "M{a: 1, b: 2, }", "[1, ?a]", "{1: 2, ?3: 4}"})
  void comma(String source) {
    assertThat(Parser.parseAllMacros(Source.newTextSource(source)).hasErrors()).isFalse();
  }
}
