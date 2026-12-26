/*
 * Copyright (C) 2022 The Authors of CEL-Java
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
package org.projectnessie.cel.extension;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.*;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.projectnessie.cel.Env;
import org.projectnessie.cel.EnvOption;
import org.projectnessie.cel.Library;
import org.projectnessie.cel.Program;
import org.projectnessie.cel.checker.Decls;
import org.projectnessie.cel.common.types.BoolT;
import org.projectnessie.cel.common.types.Err;
import org.projectnessie.cel.common.types.pb.ProtoTypeRegistry;
import org.projectnessie.cel.common.types.ref.Val;

public class StringsTest {

  @ParameterizedTest
  @MethodSource("testCases")
  public void testStrings(TestData testData) {
    testExpression(testData);
  }

  static Stream<TestData> testCases() {
    return Stream.of(
        new TestData("'tacocat'.charAt(3) == 'o'"),
        new TestData("'tacocat'.charAt(7) == ''"),
        new TestData("'©αT'.charAt(0) == '©' && '©αT'.charAt(1) == 'α' && '©αT'.charAt(2) == 'T'"),
        new TestData("'tacocat'.charAt(30) == ''", "String index out of range: 30"),
        new TestData("'tacocat'.indexOf('') == 0"),
        new TestData("'tacocat'.indexOf('ac') == 1"),
        new TestData("'tacocat'.indexOf('none') == -1"),
        new TestData("'tacocat'.indexOf('', 3) == 3"),
        new TestData("'tacocat'.indexOf('a', 3) == 5"),
        new TestData("'tacocat'.indexOf('at', 3) == 5"),
        new TestData("'ta©o©αT'.indexOf('©') == 2"),
        new TestData("'ta©o©αT'.indexOf('©', 3) == 4"),
        new TestData("'ta©o©αT'.indexOf('©αT', 3) == 4"),
        new TestData("'ta©o©αT'.indexOf('©α', 5) == -1"),
        new TestData("'tacocat'.lastIndexOf('') == 7"),
        new TestData("'tacocat'.lastIndexOf('at') == 5"),
        new TestData("'tacocat'.lastIndexOf('none') == -1"),
        new TestData("'tacocat'.lastIndexOf('', 3) == 3"),
        new TestData("'tacocat'.lastIndexOf('a', 3) == 1"),
        new TestData("'ta©o©αT'.lastIndexOf('©') == 4"),
        new TestData("'ta©o©αT'.lastIndexOf('©', 3) == 2"),
        new TestData("'ta©o©αT'.lastIndexOf('©α', 4) == 4"),
        new TestData("'TacoCat'.lowerAscii() == 'tacocat'"),
        new TestData("'TacoCÆt Xii'.lowerAscii() == 'tacocÆt xii'"),
        new TestData("'hello hello'.replace('he', 'we') == 'wello wello'"),
        new TestData("'hello hello'.replace('he', 'we', -1) == 'wello wello'"),
        new TestData("'hello hello'.replace('he', 'we', 1)  == 'wello hello'"),
        new TestData("'hello hello'.replace('he', 'we', 0) == 'hello hello'"),
        new TestData("\"12 days 12 hours\".replace(\"{0}\", \"2\") == \"12 days 12 hours\""),
        new TestData("\"{0} days {0} hours\".replace(\"{0}\", \"2\") == \"2 days 2 hours\""),
        new TestData(
            "\"{0} days {0} hours\".replace(\"{0}\", \"2\", 1).replace(\"{0}\", \"23\") == \"2 days 23 hours\""),
        new TestData("\"1 ©αT taco\".replace(\"αT\", \"o©α\") == \"1 ©o©α taco\""),
        new TestData("'hello hello hello'.split(' ') == ['hello', 'hello', 'hello']"),
        new TestData("\"hello world\".split(\" \") == [\"hello\", \"world\"]"),
        new TestData("\"hello world events!\".split(\" \", 0) == []"),
        new TestData("\"hello world events!\".split(\" \", 1) == [\"hello world events!\"]"),
        new TestData("\"hello world events!\".split(\" \", 2) == [\"hello\", \"world events!\"]"),
        new TestData("\"o©o©o©o\".split(\"©\", -1) == [\"o\", \"o\", \"o\", \"o\"]"),
        new TestData("\"tacocat\".substring(4) == \"cat\""),
        new TestData("\"tacocat\".substring(7) == \"\""),
        new TestData("\"tacocat\".substring(0, 4) == \"taco\""),
        new TestData("\"tacocat\".substring(4, 4) == \"\""),
        new TestData("'ta©o©αT'.substring(2, 6) == \"©o©α\""),
        new TestData("'ta©o©αT'.substring(7, 7) == \"\""),
        new TestData("'TacoCat'.upperAscii() == 'TACOCAT'"),
        new TestData("'TacoCÆt Xii'.upperAscii() == 'TACOCÆT XII'"),
        new TestData("\" \\f\\n\\r\\t\\vtext  \".trim() == \"text\""),
        new TestData("\"\u0085\u00a0\u1680text\".trim() == \"text\""),
        new TestData(
            "\"text\u2000\u2001\u2002\u2003\u2004\u2004\u2006\u2007\u2008\u2009\".trim() == \"text\""),
        new TestData("\"\u200atext\u2028\u2029\u202F\u205F\u3000\".trim() == \"text\""),
        // Trim test with whitespace-like characters not included.
        new TestData(
            "\"\u180etext\u200b\u200c\u200d\u2060\ufeff\".trim() == \"\u180etext\u200b\u200c\u200d\u2060\ufeff\""),

        // Join tests
        new TestData("['x', 'y'].join() == 'xy'"),
        new TestData("['x', 'y'].join('-') == 'x-y'"),
        new TestData("[].join() == ''"),
        new TestData("[].join('-') == ''"),
        new TestData("['x'].join() == 'x'"),
        new TestData("['x'].join('-') == 'x'"),
        new TestData("strings.quote(\"first\\nsecond\") == \"\\\"first\\\\nsecond\\\"\""),
        new TestData("strings.quote(\"printable unicode😀\") == \"\\\"printable unicode😀\\\"\""),
        new TestData("'Ta©oCαt'.reverse() == 'tαCo©aT'"),
        new TestData("\"%d %s %.0f\".format([1, \"two\", 2.5]) == \"1 two 2\""),
        new TestData("size(\"%.100f\".format([0.5])) == 102"),
        new TestData("size(\"%.00100e\".format([0.5])) == 106"),
        new TestData("\"%s\".format([2.0]) == '2'"),
        new TestData("\"%s\".format([-2.5]) == '-2.5'"),
        new TestData("\"%s\".format([0.1]) == '0.1'"),
        new TestData("\"%s\".format([-0.0]) == '-0'"),
        new TestData("\"%s\".format([1e21]) == '1000000000000000000000'"),
        new TestData("\"%s\".format([1.5e-7]) == '0.00000015'"),
        new TestData("\"%s\".format([100.0]) == '100'"),
        new TestData("\"%s\".format([[1.0, {'x': 1e3}]]) == '[1, {x: 1000}]'"),
        new TestData("\"%f\".format([18446744073709551615u]) == '18446744073709551616.000000'"),
        new TestData("\"%f\".format([9223372036854775807]) == '9223372036854775808.000000'"),
        new TestData("\"%.2f\".format([2.675]) == '2.67'"),
        new TestData("\"%.2f\".format([1.005]) == '1.00'"),
        new TestData("\"%.0f\".format([0.5]) == '0'"),
        new TestData("\"%.0f\".format([1.5]) == '2'"),
        new TestData("\"%.1f\".format([0.25]) == '0.2'"),
        new TestData("\"%f\".format([-0.0]) == '-0.000000'"),
        new TestData("\"%.2f\".format([-0.001]) == '-0.00'"),
        new TestData("\"%.20f\".format([0.1]) == '0.10000000000000000555'"),
        new TestData("\"%e\".format([18446744073709551615u]) == '1.844674e+19'"),
        new TestData("\"%.17e\".format([2007761364.0]) == '2.00776136400000000e+09'"),
        new TestData("\"%e\".format([0.0]) == '0.000000e+00'"),
        new TestData("\"%e\".format([-1234.5678]) == '-1.234568e+03'"),
        new TestData("\"%.0e\".format([2.5]) == '2e+00'"),
        new TestData("\"%.2e\".format([1.125]) == '1.12e+00'"),
        new TestData("\"%.2e\".format([1.005]) == '1.00e+00'"),
        new TestData("\"%.3e\".format([9.9996]) == '1.000e+01'"),
        new TestData("\"%e\".format([5e-324]) == '4.940656e-324'"),
        new TestData("\"%.2e\".format([-12]) == '-1.20e+01'"),
        new TestData("\"%x\".format([-30]) == '-1e'"),
        new TestData("\"%X\".format([-30]) == '-1E'"),
        new TestData("\"%b\".format([-5]) == '-101'"),
        new TestData("\"%o\".format([-9]) == '-11'"),
        new TestData("\"%x\".format([-9223372036854775807 - 1]) == '-8000000000000000'"),
        new TestData("\"%x\".format([18446744073709551615u]) == 'ffffffffffffffff'"),
        new TestData("\"%b\".format([5]) == '101'"),
        new TestData("\"%o\".format([18446744073709551615u]) == '1777777777777777777777'"),
        new TestData("\"%s\".format([{'a': 1, 'a b': 2, 'a!': 3}]) == '{a: 1, a b: 2, a!: 3}'"),
        new TestData("\"%s\".format([{'b': 1.0, 'a': 2.0}]) == '{a: 2, b: 1}'"),
        new TestData("\"%x\".format([\"Hello world!\"]) == \"48656c6c6f20776f726c6421\""),
        new TestData("\"%s\".format([[\"abc\", 3.14, null]]) == \"[abc, 3.14, null]\""),

        // Error test cases based on checked expression usage.
        new TestData("'tacocat'.indexOf('a', 30) == -1", "String index out of range: 30"),
        new TestData("'tacocat'.lastIndexOf('a', -1) == -1", "String index out of range: -1"),
        new TestData("'tacocat'.lastIndexOf('a', 30) == -1", "String index out of range: 30"),
        new TestData("\"tacocat\".substring(40) == \"cat\"", "String index out of range: 40"),
        new TestData("\"tacocat\".substring(-1) == \"cat\"", "String index out of range: -1"),
        new TestData("\"tacocat\".substring(1, 50) == \"cat\"", "String index out of range: 50"),
        new TestData("\"tacocat\".substring(49, 50) == \"cat\"", "String index out of range: 49"),
        new TestData(
            "\"tacocat\".substring(4, 3) == \"\"", "invalid substring range. start: 4, end: 3"),

        // Valid parse-only expressions which should generate runtime errors.
        new TestData("42.charAt(2) == \"\"", "no matching overload", true),
        new TestData("'hello'.charAt(true) == \"\"", "no matching overload", true),
        new TestData("24.indexOf('2') == 0", "no matching overload", true),
        new TestData("'hello'.indexOf(true) == 1", "no matching overload", true),
        new TestData("42.indexOf('4', 0) == 0", "no matching overload", true),
        new TestData("'42'.indexOf(4, 0) == 0", "no matching overload", true),
        new TestData("'42'.indexOf('4', '0') == 0", "no matching overload", true),
        new TestData("'42'.indexOf('4', 0, 1) == 0", "no matching overload", true),
        new TestData("24.lastIndexOf('2') == 0", "no matching overload", true),
        new TestData("'hello'.lastIndexOf(true) == 1", "no matching overload", true),
        new TestData("42.lastIndexOf('4', 0) == 0", "no matching overload", true),
        new TestData("'42'.lastIndexOf(4, 0) == 0", "no matching overload", true),
        new TestData("'42'.lastIndexOf('4', '0') == 0", "no matching overload", true),
        new TestData("'42'.lastIndexOf('4', 0, 1) == 0", "no matching overload", true),
        new TestData("42.replace(2, 1) == \"41\"", "no matching overload", true),
        new TestData("\"42\".replace(2, 1) == \"41\"", "no matching overload", true),
        new TestData("\"42\".replace(\"2\", 1) == \"41\"", "no matching overload", true),
        new TestData("42.replace(\"2\", \"1\", 1) == \"41\"", "no matching overload", true),
        new TestData("\"42\".replace(2, \"1\", 1) == \"41\"", "no matching overload", true),
        new TestData("\"42\".replace(\"2\", 1, 1) == \"41\"", "no matching overload", true),
        new TestData("\"42\".replace(\"2\", \"1\", \"1\") == \"41\"", "no matching overload", true),
        new TestData(
            "\"42\".replace(\"2\", \"1\", 1, false) == \"41\"", "no matching overload", true),
        new TestData("42.split(\"2\") == [\"4\"]", "no matching overload", true),
        new TestData("42.split(\"\") == [\"4\", \"2\"]", "no matching overload", true),
        new TestData("\"42\".split(2) == [\"4\"]", "no matching overload", true),
        new TestData("42.split(\"2\", \"1\") == [\"4\"]", "no matching overload", true),
        new TestData("\"42\".split(2, 1) == [\"4\"]", "no matching overload", true),
        new TestData("\"42\".split(\"2\", \"1\") == [\"4\"]", "no matching overload", true),
        new TestData("\"42\".split(\"2\", 1, 1) == [\"4\"]", "no matching overload", true),
        new TestData("'hello'.substring(1, 2, 3) == \"\"", "no matching overload", true),
        new TestData("30.substring(true, 3) == \"\"", "no matching overload", true),
        new TestData("\"tacocat\".substring(true, 3) == \"\"", "no matching overload", true),
        new TestData("\"tacocat\".substring(0, false) == \"\"", "no matching overload", true),
        new TestData(
            "\"%a\".format([1])",
            "could not parse formatting clause: unrecognized formatting clause \"a\""),
        new TestData(
            "\"%.101f\".format([0.1])",
            "could not parse formatting clause: precision exceeds the maximum of 100"),
        new TestData(
            "\"%.99999999999e\".format([0.1])",
            "could not parse formatting clause: precision exceeds the maximum of 100"),
        new TestData(
            "\"%.\u0661f\".format([0.1])",
            "could not parse formatting clause: malformed precision"));
  }

  @Test
  public void testReplaceN() {
    assertThat(StringsLib.replaceN("hello hello hello xyz hello", "hello", "hello", -1))
        .isEqualTo("hello hello hello xyz hello");
    assertThat(StringsLib.replaceN("hello hello hello xyz hello", "hello", "abcd", -1))
        .isEqualTo("abcd abcd abcd xyz abcd");
    assertThat(StringsLib.replaceN("hello hello hello xyz hello", "hello", "abcd", 0))
        .isEqualTo("hello hello hello xyz hello");
    assertThat(StringsLib.replaceN("hello hello hello xyz hello", "hello", "abcd", 1))
        .isEqualTo("abcd hello hello xyz hello");
    assertThat(StringsLib.replaceN("hello hello hello xyz hello", "hello", "abcd", 2))
        .isEqualTo("abcd abcd hello xyz hello");
    assertThat(StringsLib.replaceN("hello hello hello xyz hello ", "hello", "abcd", 4))
        .isEqualTo("abcd abcd abcd xyz abcd ");
    assertThat(StringsLib.replaceN("hello hello hello xyz hello ", "hello", "abcd", 100))
        .isEqualTo("abcd abcd abcd xyz abcd ");
    assertThat(StringsLib.replaceN("hello hello hello xyz hello ", "", "abcd", 2))
        .isEqualTo("abcdhabcdello hello hello xyz hello ");
  }

  @Test
  public void testSplitN() {
    assertThat(StringsLib.splitN("A B C D E", " ", 0)).isEqualTo(new String[] {});
    assertThat(StringsLib.splitN("A B C D E", " ", 1)).isEqualTo(new String[] {"A B C D E"});
    assertThat(StringsLib.splitN("A B C D E", " ", 2)).isEqualTo(new String[] {"A", "B C D E"});
    assertThat(StringsLib.splitN("A B C D E", " ", 3)).isEqualTo(new String[] {"A", "B", "C D E"});
    assertThat(StringsLib.splitN("A B C D E", " ", 4))
        .isEqualTo(new String[] {"A", "B", "C", "D E"});
    assertThat(StringsLib.splitN("A B C D E", " ", 5))
        .isEqualTo(new String[] {"A", "B", "C", "D", "E"});
    assertThat(StringsLib.splitN("A B C D E", " ", 100))
        .isEqualTo(new String[] {"A", "B", "C", "D", "E"});
    assertThat(StringsLib.splitN("A B C D E", " ", -100))
        .isEqualTo(new String[] {"A", "B", "C", "D", "E"});

    assertThat(StringsLib.splitN(" A B C ", " ", 5))
        .isEqualTo(new String[] {"", "A", "B", "C", ""});

    assertThat(StringsLib.splitN("", " ", 5)).isEqualTo(new String[] {""});
    // edge cases, sep is empty string
    assertThat(StringsLib.splitN("A B C", "", 2)).isEqualTo(new String[] {"A", " B C"});
    assertThat(StringsLib.splitN("A B C", "", 5)).isEqualTo(new String[] {"A", " ", "B", " ", "C"});
    assertThat(StringsLib.splitN("A B C", "", 100))
        .isEqualTo(new String[] {"A", " ", "B", " ", "C"});
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        // Indexes count code points.
        "'a😀b'.charAt(1) == '😀' && 'a😀b'.charAt(2) == 'b' && 'a😀b'.charAt(3) == ''",
        "'a😀b'.indexOf('b') == 2 && 'a😀b😀b'.indexOf('b', 3) == 4",
        "'a😀b'.indexOf('') == 0 && 'a😀b'.indexOf('', 2) == 2 && 'a😀b'.indexOf('', 3) == 3",
        "'a😀b'.lastIndexOf('b') == 2 && 'a😀b😀b'.lastIndexOf('b', 3) == 2",
        "'a😀b'.lastIndexOf('') == 3",
        "'a😀b'.substring(1) == '😀b' && 'a😀b'.substring(3) == ''",
        "'a😀b'.substring(1, 2) == '😀' && 'a😀b'.substring(0, 'a😀b'.size()) == 'a😀b'",
        // An empty string is found around code points.
        "'a😀b'.replace('', '-') == '-a-😀-b-'",
        "'a😀b'.replace('', '-', 2) == '-a-😀b' && 'a😀b'.replace('', '-', 4) == '-a-😀-b-'",
        "''.replace('', '-') == '-' && ''.replace('', '-', 1) == '-'",
        "'a😀b'.split('') == ['a', '😀', 'b'] && 'a😀b'.split('', 2) == ['a', '😀b']",
        "''.split('') == [] && ''.split('', 1) == [] && ''.split(',') == ['']",
        // Empty strings at the end are kept.
        "'a,b,,'.split(',') == ['a', 'b', '', ''] && ',,'.split(',') == ['', '', '']",
        "'a,b,,'.split(',', -1) == 'a,b,,'.split(',')",
        "'a,b,,'.split(',', 3) == ['a', 'b', ','] && 'ab'.split('b', 2) == ['a', '']",
        // Lists of all kinds can be joined.
        "['a', 'b'].map(x, x + 'x').join('-') == 'ax-bx'",
        "['a', 'b'].filter(x, x != 'a').join() == 'b'",
        "(['a'] + ['b', 'c']).join('-') == 'a-b-c'",
        "'a,b'.split(',').join('-') == 'a-b'",
        "[].join('-') == ''",
        "l.join('-') == 'a-b' && l.join() == 'ab'",
        "a.join('-') == 'a-b' && a.join() == 'ab'"
      })
  void codePointsAndLists(String expression) {
    assertThat(evalWithLists(expression)).isSameAs(BoolT.True);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "'a😀b'.charAt(4)",
        "'a😀b'.charAt(-1)",
        "'a😀b'.indexOf('a', 4)",
        "'a😀b'.lastIndexOf('a', 4)",
        "'a😀b'.substring(4)",
        "'a😀b'.substring(0, 4)",
        "'a😀b'.substring(2, 1)",
        "mixed.join()",
        "mixed.join('-')",
        "['a', string(1 / 0)].join('-')"
      })
  void codePointsAndListsErrors(String expression) {
    assertThat(evalWithLists(expression)).isInstanceOf(Err.class);
  }

  private static Val evalWithLists(String expression) {
    Env env =
        Env.newEnv(
            StringsLib.strings(),
            EnvOption.declarations(
                Decls.newVar("l", Decls.newListType(Decls.String)),
                Decls.newVar("a", Decls.newListType(Decls.String)),
                Decls.newVar("mixed", Decls.newListType(Decls.String))));
    Env.AstIssuesTuple compiled = env.compile(expression);
    assertThat(compiled.hasIssues()).describedAs("%s", compiled.getIssues()).isFalse();
    return env.program(compiled.getAst())
        .eval(
            Map.of(
                "l", List.of("a", "b"),
                "a", new String[] {"a", "b"},
                "mixed", List.of("a", 1L)))
        .getVal();
  }

  private static void testExpression(TestData testData) {
    Env env =
        Env.newCustomEnv(
            ProtoTypeRegistry.newRegistry(), Arrays.asList(Library.StdLib(), StringsLib.strings()));

    Env.AstIssuesTuple astIssue = env.parse(testData.expression);
    assertThat(astIssue.hasIssues()).isFalse();

    Env.AstIssuesTuple checked = env.check(astIssue.getAst());
    if (testData.isParseOnly()) {
      assertThat(checked.hasIssues()).isTrue();
      assertThat(checked.getIssues().toString()).contains(testData.getErr());
      return;
    } else {
      assertThat(checked.hasIssues()).isFalse();
    }

    Program program = env.program(astIssue.getAst());
    Program.EvalResult result = program.eval(new HashMap<>());

    if (testData.getErr() != null) {
      assertThat(result.getVal() instanceof Err).isTrue();
      assertThat(result.getVal()).extracting(Val::toString).isEqualTo(testData.getErr());
    } else {
      assertThat(result.getVal()).isEqualTo(BoolT.True);
    }
  }

  private static final class TestData {
    private final String expression;
    private final String err;
    private final boolean parseOnly;

    TestData(String expression) {
      this(expression, null);
    }

    TestData(String expression, String err) {
      this(expression, err, false);
    }

    TestData(String expression, String err, boolean parseOnly) {
      this.expression = expression;
      this.err = err;
      this.parseOnly = parseOnly;
    }

    public String getExpression() {
      return expression;
    }

    public String getErr() {
      return err;
    }

    public boolean isParseOnly() {
      return parseOnly;
    }

    @Override
    public String toString() {
      return expression;
    }
  }
}
