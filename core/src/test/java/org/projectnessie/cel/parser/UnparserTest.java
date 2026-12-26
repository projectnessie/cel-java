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
package org.projectnessie.cel.parser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.fail;

import com.google.api.expr.v1alpha1.Constant;
import com.google.api.expr.v1alpha1.Expr;
import com.google.api.expr.v1alpha1.SourceInfo;
import com.google.protobuf.ByteString;
import com.google.protobuf.NullValue;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.projectnessie.cel.Env;
import org.projectnessie.cel.common.Source;
import org.projectnessie.cel.common.operators.Operator;
import org.projectnessie.cel.parser.Parser.ParseResult;

class UnparserTest {
  @SuppressWarnings("unused")
  static String[][] unparseIdenticalSource() {
    return new String[][] {
      new String[] {"call_add", "a + b - c"},
      new String[] {"call_and", "a && b && c && d && e"},
      new String[] {"call_and_or", "a || b && (c || d) && e"},
      new String[] {"call_cond", "a ? b : c"},
      new String[] {"call_index", "a[1][\"b\"]"},
      new String[] {"call_index_eq", "x[\"a\"].single_int32 == 23"},
      new String[] {"call_mul", "a * (b / c) % 0"},
      new String[] {"call_mul_add", "a + b * c"},
      new String[] {"call_mul_add_nested", "(a + b) * c / (d - e)"},
      new String[] {"call_mul_nested", "a * b / c % 0"},
      new String[] {"call_not", "!true"},
      new String[] {"call_neg", "-num"},
      new String[] {"call_or", "a || b || c || d || e"},
      new String[] {"call_neg_mult", "-(1 * 2)"},
      new String[] {"call_neg_add", "-(1 + 2)"},
      new String[] {"calc_distr_paren", "(1 + 2) * 3"},
      new String[] {"calc_distr_noparen", "1 + 2 * 3"},
      new String[] {"cond_tern_simple", "(x > 5) ? (x - 5) : 0"},
      new String[] {"cond_tern_neg_expr", "-((x > 5) ? (x - 5) : 0)"},
      new String[] {"cond_tern_neg_term", "-x ? (x - 5) : 0"},
      new String[] {"func_global", "size(a ? (b ? c : d) : e)"},
      new String[] {"func_member", "a.hello(\"world\")"},
      new String[] {"func_no_arg", "zero()"},
      new String[] {"func_one_arg", "one(\"a\")"},
      new String[] {"func_two_args", "and(d, 32u)"},
      new String[] {"func_var_args", "max(a, b, 100)"},
      new String[] {"func_neq", "x != \"a\""},
      new String[] {"func_in", "a in b"},
      new String[] {"list_empty", "[]"},
      new String[] {"list_one", "[1]"},
      new String[] {"list_many", "[\"hello, world\", \"goodbye, world\", \"sure, why not?\"]"},
      new String[] {"lit_bytes", "b\"\\xc3\\x83\\xc2\\xbf\""},
      new String[] {"lit_double", "-42.101"},
      new String[] {"lit_false", "false"},
      new String[] {"lit_int", "-405069"},
      new String[] {"lit_null", "null"},
      new String[] {"lit_string", "\"hello:\\t'world'\""},
      new String[] {"lit_true", "true"},
      new String[] {"lit_uint", "42u"},
      new String[] {"ident", "my_ident"},
      new String[] {"macro_has", "has(hello.world)"},
      new String[] {"map_empty", "{}"},
      new String[] {"map_lit_key", "{\"a\": a.b.c, b\"b\": bytes(a.b.c)}"},
      new String[] {"map_expr_key", "{a: a, b: a.b, c: a.b.c, a ? b : c: false, a || b: true}"},
      new String[] {"msg_empty", "v1alpha1.Expr{}"},
      new String[] {
        "msg_fields", "v1alpha1.Expr{id: 1, call_expr: v1alpha1.Call_Expr{function: \"name\"}}"
      },
      new String[] {"select", "a.b.c"},
      new String[] {"idx_idx_sel", "a[b][c].name"},
      new String[] {"sel_expr_target", "(a + b).name"},
      new String[] {"sel_cond_target", "(a ? b : c).name"},
      new String[] {"idx_cond_target", "(a ? b : c)[0]"},
      new String[] {"cond_conj", "(a1 && a2) ? b : c"},
      new String[] {"cond_disj_conj", "a ? (b1 || b2) : (c1 && c2)"},
      new String[] {"call_cond_target", "(a ? b : c).method(d)"},
      new String[] {"cond_flat", "false && !true || false"},
      new String[] {"cond_paren", "false && (!true || false)"},
      new String[] {"cond_cond", "(false && !true || false) ? 2 : 3"},
      new String[] {"cond_binop", "(x < 5) ? x : 5"},
      new String[] {"cond_binop_binop", "(x > 5) ? (x - 5) : 0"},
      new String[] {"cond_cond_binop", "(x > 5) ? ((x > 10) ? (x - 10) : 5) : 0"},
      // new String[]{"comp_all",           "[1, 2, 3].all(x, x > 0)"},
      // new String[]{"comp_exists",        "[1, 2, 3].exists(x, x > 0)"},
      // new String[]{"comp_map",           "[1, 2, 3].map(x, x >= 2, x * 4)"},
      // new String[]{"comp_exists_one",    "[1, 2, 3].exists_one(x, x >= 2)"},
    };
  }

  @ParameterizedTest
  @MethodSource("unparseIdenticalSource")
  void unparseIdentical(String name, String in) {
    Parser parser = new Parser(Options.builder().build());

    ParseResult p = parser.parse(Source.newTextSource(in));
    if (p.hasErrors()) {
      fail(p.getErrors().toDisplayString());
    }

    String out = Unparser.unparse(p.getExpr(), p.getSourceInfo());
    assertThat(out).isEqualTo(in);

    ParseResult p2 = parser.parse(Source.newTextSource(out));
    if (p2.hasErrors()) {
      fail(p2.getErrors().toDisplayString());
    }

    Expr before = p.getExpr();
    Expr after = p2.getExpr();
    assertThat(before).isEqualTo(after);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "(-x).neg()",
        "(!x).neg()",
        "(-1).neg()",
        "(-1.5)[0]",
        "(-x)[0]",
        "(-x).a",
        "-x.a",
        "-x.neg()",
        "1.neg()",
        "-(-x)",
        "!(-x)",
        "-(-1)",
        "-(1)",
        "a - -1",
        "has((b ? m : n).a)",
        "has((a + b).a)",
        "h.`a-b`",
        "h.`in`.`true`.package",
        "h.`a b`[0].`c.d`",
        "has(h.`a-b`)",
        "Msg{`a-b`: 1}",
        "[?x, 1, ?y]",
        "{?\"a\": x, \"b\": y}",
        "Msg{?a: x, b: y}",
        "m.?a",
        "m.?a.b",
        "m.?`a-b`",
        "m[?0]",
        "(a + b).?c[?-1]",
        "b\"\\\\\"",
        "b\"\\\\n\"",
        "b\"\\n\"",
        "b\"\\\"\\x7f\\xff\"",
        "\"\\\\n\\n\\\"'`\"",
        "\"\uD83D\uDE00\""
      })
  void unparseIdentical(String in) {
    unparseIdentical(in, in);
  }

  @ParameterizedTest
  @ValueSource(
      doubles = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -0.0, 1e300})
  void doubles(double value) {
    Expr expr = Expr.newBuilder().setConstExpr(Constant.newBuilder().setDoubleValue(value)).build();
    String out = Unparser.unparse(expr, SourceInfo.getDefaultInstance());
    Env env = Env.newEnv();
    assertThat(env.program(env.compile(out).getAst()).eval(Map.of()).getVal().value())
        .describedAs(out)
        .isEqualTo(value);
  }

  @Test
  void fieldNameWithoutQuotes() {
    Expr expr =
        Expr.newBuilder()
            .setSelectExpr(Expr.Select.newBuilder().setOperand(ident("a")).setField("b`c"))
            .build();
    assertThatThrownBy(() -> Unparser.unparse(expr, SourceInfo.getDefaultInstance()))
        .hasMessageContaining("b`c");
  }

  /** Parsing the source of any tree must result in the same tree. */
  @Test
  void randomTrees() {
    Parser parser = new Parser(Options.builder().macros(Macro.AllMacros).build());
    Random random = new Random(20261226);
    for (int i = 0; i < 20_000; i++) {
      Expr expr = randomExpr(random, 4, "");
      String out = Unparser.unparse(expr, SourceInfo.getDefaultInstance());
      ParseResult result = parser.parse(Source.newTextSource(out));
      assertThat(result.hasErrors())
          .describedAs("%s: %s", out, result.getErrors().toDisplayString())
          .isFalse();
      assertThat(withoutIds(result.getExpr())).describedAs(out).isEqualTo(expr);
    }
  }

  private static final String[] FIELDS = {"a", "b_1", "a-b", "in", "null", "a b", "x.y", "9"};
  private static final Operator[] BINARY = {
    Operator.Add, Operator.Subtract, Operator.Multiply, Operator.Divide, Operator.Modulo,
    Operator.Equals, Operator.NotEquals, Operator.Less, Operator.LessEquals, Operator.Greater,
    Operator.GreaterEquals, Operator.In, Operator.LogicalAnd, Operator.LogicalOr, Operator.Index,
    Operator.OptionalIndex
  };

  private static Expr randomExpr(Random random, int depth, String parentFunction) {
    if (depth == 0 || random.nextInt(4) == 0) {
      return random.nextInt(3) == 0 ? ident(random.nextBoolean() ? "x" : "y") : randomConst(random);
    }
    String field = FIELDS[random.nextInt(FIELDS.length)];
    Expr.Builder expr = Expr.newBuilder();
    switch (random.nextInt(9)) {
      case 0, 1, 2 -> {
        String function = BINARY[random.nextInt(BINARY.length)].id;
        if (function.equals(parentFunction) && function.matches("_(&&|\\|\\|)_")) {
          // The parser rearranges chains of logical operators.
          return randomExpr(random, depth, parentFunction);
        }
        return call(
            function,
            randomExpr(random, depth - 1, function),
            randomExpr(random, depth - 1, function));
      }
      case 3 -> {
        return call(
            random.nextBoolean() ? Operator.LogicalNot.id : Operator.Negate.id,
            randomExpr(random, depth - 1, ""));
      }
      case 4 -> {
        return call(
            Operator.Conditional.id,
            randomExpr(random, depth - 1, ""),
            randomExpr(random, depth - 1, ""),
            randomExpr(random, depth - 1, ""));
      }
      case 5 -> {
        if (random.nextInt(3) == 0) {
          return call(
              Operator.OptionalSelect.id,
              randomExpr(random, depth - 1, ""),
              Expr.newBuilder().setConstExpr(Constant.newBuilder().setStringValue(field)).build());
        }
        expr.setSelectExpr(
            Expr.Select.newBuilder()
                .setOperand(randomExpr(random, depth - 1, ""))
                .setField(field)
                .setTestOnly(random.nextBoolean()));
      }
      case 6 -> {
        Expr.Call.Builder call = Expr.Call.newBuilder().setFunction("f");
        if (random.nextBoolean()) {
          call.setTarget(randomExpr(random, depth - 1, ""));
        }
        for (int i = random.nextInt(3); i > 0; i--) {
          call.addArgs(randomExpr(random, depth - 1, ""));
        }
        expr.setCallExpr(call);
      }
      case 7 -> {
        Expr.CreateList.Builder list = Expr.CreateList.newBuilder();
        for (int i = 0, n = random.nextInt(3); i < n; i++) {
          list.addElements(randomExpr(random, depth - 1, ""));
          if (random.nextInt(4) == 0) {
            list.addOptionalIndices(i);
          }
        }
        expr.setListExpr(list);
      }
      default -> {
        Expr.CreateStruct.Builder struct = Expr.CreateStruct.newBuilder();
        boolean message = random.nextBoolean();
        if (message) {
          struct.setMessageName("p.Msg");
        }
        for (int i = random.nextInt(3); i > 0; i--) {
          Expr.CreateStruct.Entry.Builder entry =
              Expr.CreateStruct.Entry.newBuilder()
                  .setValue(randomExpr(random, depth - 1, ""))
                  .setOptionalEntry(random.nextInt(4) == 0);
          if (message) {
            entry.setFieldKey(field);
          } else {
            entry.setMapKey(randomExpr(random, depth - 1, ""));
          }
          struct.addEntries(entry);
        }
        expr.setStructExpr(struct);
      }
    }
    return expr.build();
  }

  private static Expr randomConst(Random random) {
    Constant.Builder constant = Constant.newBuilder();
    switch (random.nextInt(7)) {
      case 0 -> constant.setBoolValue(random.nextBoolean());
      case 1 -> constant.setInt64Value(random.nextInt(5) - 2);
      case 2 -> constant.setUint64Value(random.nextInt(3) - 1);
      case 3 -> constant.setDoubleValue((random.nextInt(5) - 2) / 4.0);
      case 4 -> constant.setNullValue(NullValue.NULL_VALUE);
      case 5 -> constant.setStringValue(randomText(random));
      default -> constant.setBytesValue(ByteString.copyFromUtf8(randomText(random)));
    }
    return Expr.newBuilder().setConstExpr(constant).build();
  }

  private static String randomText(Random random) {
    int[] codePoints = {
      '\\', '"', '\'', '`', '\n', '\r', '\t', 0, 7, 127, 'n', 'x', 0xe4, 0x378, 0x1f600
    };
    StringBuilder text = new StringBuilder();
    for (int i = random.nextInt(5); i > 0; i--) {
      text.appendCodePoint(codePoints[random.nextInt(codePoints.length)]);
    }
    return text.toString();
  }

  private static Expr ident(String name) {
    return Expr.newBuilder().setIdentExpr(Expr.Ident.newBuilder().setName(name)).build();
  }

  private static Expr call(String function, Expr... args) {
    return Expr.newBuilder()
        .setCallExpr(Expr.Call.newBuilder().setFunction(function).addAllArgs(List.of(args)))
        .build();
  }

  private static Expr withoutIds(Expr expr) {
    Expr.Builder copy = expr.toBuilder().clearId();
    switch (expr.getExprKindCase()) {
      case CALL_EXPR -> {
        if (expr.getCallExpr().hasTarget()) {
          copy.getCallExprBuilder().setTarget(withoutIds(expr.getCallExpr().getTarget()));
        }
        for (int i = 0; i < expr.getCallExpr().getArgsCount(); i++) {
          copy.getCallExprBuilder().setArgs(i, withoutIds(expr.getCallExpr().getArgs(i)));
        }
      }
      case SELECT_EXPR ->
          copy.getSelectExprBuilder().setOperand(withoutIds(expr.getSelectExpr().getOperand()));
      case LIST_EXPR -> {
        for (int i = 0; i < expr.getListExpr().getElementsCount(); i++) {
          copy.getListExprBuilder().setElements(i, withoutIds(expr.getListExpr().getElements(i)));
        }
      }
      case STRUCT_EXPR -> {
        for (Expr.CreateStruct.Entry.Builder entry :
            copy.getStructExprBuilder().getEntriesBuilderList()) {
          entry.clearId().setValue(withoutIds(entry.getValue()));
          if (entry.hasMapKey()) {
            entry.setMapKey(withoutIds(entry.getMapKey()));
          }
        }
      }
      default -> {}
    }
    return copy.build();
  }

  @SuppressWarnings("unused")
  static Object[] unparseEquivalentSource() {
    return new Object[][] {
      new Object[] {"call_add", new String[] {"a+b-c", "a + b - c"}},
      new Object[] {"call_cond", new String[] {"a ? b          : c", "a ? b : c"}},
      new Object[] {"call_index", new String[] {"a[  1  ][\"b\"]", "a[1][\"b\"]"}},
      new Object[] {
        "call_or_and", new String[] {"(false && !true) || false", "false && !true || false"}
      },
      new Object[] {"call_not_not", new String[] {"!!true", "true"}},
      new Object[] {"lit_quote_bytes", new String[] {"b'aaa\"\\'bbb'", "b\"aaa\\\"'bbb\""}},
      new Object[] {
        "lit_quote_bytes2",
        new String[] {"b\"\\141\\141\\141\\042\\047\\142\\142\\142\"", "b\"aaa\\\"'bbb\""}
      },
      new Object[] {"select", new String[] {"a . b . c", "a.b.c"}},
      new Object[] {
        "lit_unprintable",
        new String[] {
          "b'\\000\\001\\002\\003\\004\\005\\006\\007\\010\\032\\033\\034\\035\\036\\037\\040abcdef012345'",
          "b\"\\x00\\x01\\x02\\x03\\x04\\x05\\x06\\a\\b\\x1a\\x1b\\x1c\\x1d\\x1e\\x1f abcdef012345\""
        }
      }
    };
  }

  @ParameterizedTest
  @MethodSource("unparseEquivalentSource")
  void unparseEquivalent(String name, String[] in) {
    Parser parser = new Parser(Options.builder().build());

    ParseResult p = parser.parse(Source.newTextSource(in[0]));
    if (p.hasErrors()) {
      fail(p.getErrors().toDisplayString());
    }
    String out = Unparser.unparse(p.getExpr(), p.getSourceInfo());
    assertThat(out).isEqualTo(in[1]);

    ParseResult p2 = parser.parse(Source.newTextSource(out));
    if (p2.hasErrors()) {
      fail(p2.getErrors().toDisplayString());
    }
    Expr before = p.getExpr();
    Expr after = p2.getExpr();
    assertThat(before).isEqualTo(after);
  }
}
