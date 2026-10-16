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
package org.projectnessie.cel;

import static java.lang.String.format;
import static java.util.Arrays.asList;
import static java.util.Collections.emptyList;
import static java.util.Collections.emptyMap;
import static java.util.Collections.singletonList;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.projectnessie.cel.CEL.astToCheckedExpr;
import static org.projectnessie.cel.CEL.astToParsedExpr;
import static org.projectnessie.cel.CEL.astToString;
import static org.projectnessie.cel.CEL.attributePattern;
import static org.projectnessie.cel.CEL.checkedExprToAst;
import static org.projectnessie.cel.CEL.estimateCost;
import static org.projectnessie.cel.CEL.noVars;
import static org.projectnessie.cel.CEL.parsedExprToAst;
import static org.projectnessie.cel.CEL.partialVars;
import static org.projectnessie.cel.Env.newCustomEnv;
import static org.projectnessie.cel.Env.newEnv;
import static org.projectnessie.cel.EnvOption.abbrevs;
import static org.projectnessie.cel.EnvOption.container;
import static org.projectnessie.cel.EnvOption.customTypeAdapter;
import static org.projectnessie.cel.EnvOption.customTypeProvider;
import static org.projectnessie.cel.EnvOption.declarations;
import static org.projectnessie.cel.EnvOption.homogeneousAggregateLiterals;
import static org.projectnessie.cel.EnvOption.macros;
import static org.projectnessie.cel.EnvOption.types;
import static org.projectnessie.cel.EvalOption.OptDisableNativeEval;
import static org.projectnessie.cel.EvalOption.OptExhaustiveEval;
import static org.projectnessie.cel.EvalOption.OptOptimize;
import static org.projectnessie.cel.EvalOption.OptPartialEval;
import static org.projectnessie.cel.EvalOption.OptTrackState;
import static org.projectnessie.cel.Library.StdLib;
import static org.projectnessie.cel.ProgramOption.customDecorator;
import static org.projectnessie.cel.ProgramOption.evalOptions;
import static org.projectnessie.cel.ProgramOption.functions;
import static org.projectnessie.cel.ProgramOption.globals;
import static org.projectnessie.cel.Util.mapOf;
import static org.projectnessie.cel.common.types.BoolT.False;
import static org.projectnessie.cel.common.types.BoolT.True;
import static org.projectnessie.cel.common.types.Err.isError;
import static org.projectnessie.cel.common.types.Err.newErr;
import static org.projectnessie.cel.common.types.Err.valOrErr;
import static org.projectnessie.cel.common.types.IntT.IntOne;
import static org.projectnessie.cel.common.types.StringT.stringOf;
import static org.projectnessie.cel.common.types.Types.boolOf;
import static org.projectnessie.cel.common.types.UnknownT.isUnknown;
import static org.projectnessie.cel.common.types.pb.ProtoTypeRegistry.newEmptyRegistry;
import static org.projectnessie.cel.interpreter.Activation.emptyActivation;
import static org.projectnessie.cel.interpreter.Interpretable.newConstValue;
import static org.projectnessie.cel.parser.Macro.newReceiverMacro;

import com.google.api.expr.v1alpha1.CheckedExpr;
import com.google.api.expr.v1alpha1.Expr;
import com.google.api.expr.v1alpha1.Expr.Call;
import com.google.api.expr.v1alpha1.Expr.Ident;
import com.google.api.expr.v1alpha1.ParsedExpr;
import com.google.api.expr.v1alpha1.Type;
import com.google.protobuf.DynamicMessage;
import com.google.protobuf.Message;
import dev.cel.expr.conformance.proto3.TestAllTypes;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.projectnessie.cel.Env.AstIssuesTuple;
import org.projectnessie.cel.Program.EvalResult;
import org.projectnessie.cel.checker.Decls;
import org.projectnessie.cel.common.CELError;
import org.projectnessie.cel.common.operators.Operator;
import org.projectnessie.cel.common.types.BoolT;
import org.projectnessie.cel.common.types.Err;
import org.projectnessie.cel.common.types.IntT;
import org.projectnessie.cel.common.types.Overloads;
import org.projectnessie.cel.common.types.StringT;
import org.projectnessie.cel.common.types.UnknownT;
import org.projectnessie.cel.common.types.pb.DefaultTypeAdapter;
import org.projectnessie.cel.common.types.pb.ProtoTypeRegistry;
import org.projectnessie.cel.common.types.ref.TypeRegistry;
import org.projectnessie.cel.common.types.ref.Val;
import org.projectnessie.cel.common.types.traits.Container;
import org.projectnessie.cel.common.types.traits.Mapper;
import org.projectnessie.cel.common.types.traits.Trait;
import org.projectnessie.cel.extension.OptionalLib;
import org.projectnessie.cel.interpreter.Activation.PartialActivation;
import org.projectnessie.cel.interpreter.ActivationFunction;
import org.projectnessie.cel.interpreter.AttributeFactory.NamespacedAttribute;
import org.projectnessie.cel.interpreter.Coster.Cost;
import org.projectnessie.cel.interpreter.EvalState;
import org.projectnessie.cel.interpreter.Interpretable;
import org.projectnessie.cel.interpreter.Interpretable.InterpretableAttribute;
import org.projectnessie.cel.interpreter.Interpretable.InterpretableCall;
import org.projectnessie.cel.interpreter.Interpretable.InterpretableConst;
import org.projectnessie.cel.interpreter.InterpretableDecorator;
import org.projectnessie.cel.interpreter.functions.Overload;
import org.projectnessie.cel.parser.Macro;

public class CELTest {

  @Test
  void conditionsAfterATripleQuotedStringAreEvaluated() {
    Env env =
        newEnv(
            declarations(Decls.newVar("role", Decls.String), Decls.newVar("tenant", Decls.String)));
    AstIssuesTuple compiled = env.compile("role != '''guest''' && tenant == '''mine'''");
    assertThat(compiled.hasIssues()).isFalse();
    Program program = env.program(compiled.getAst());

    assertThat(program.eval(mapOf("role", "user", "tenant", "other")).getVal()).isSameAs(False);
    assertThat(program.eval(mapOf("role", "user", "tenant", "mine")).getVal()).isSameAs(True);
  }

  @Test
  void AstToProto() {
    Env stdEnv = newEnv(declarations(Decls.newVar("a", Decls.Dyn), Decls.newVar("b", Decls.Dyn)));
    AstIssuesTuple astIss = stdEnv.parse("a + b");
    assertThat(astIss.hasIssues()).isFalse();
    ParsedExpr parsed = astToParsedExpr(astIss.getAst());
    Ast ast2 = parsedExprToAst(parsed);
    assertThat(ast2.getExpr()).isEqualTo(astIss.getAst().getExpr());

    assertThatThrownBy(() -> astToCheckedExpr(astIss.getAst()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("cannot convert unchecked ast");
    AstIssuesTuple astIss2 = stdEnv.check(astIss.getAst());
    assertThat(astIss2.hasIssues()).isFalse();
    // assertThat(astIss.hasIssues()).isFalse();
    CheckedExpr checked = astToCheckedExpr(astIss2.getAst());
    Ast ast3 = checkedExprToAst(checked);
    assertThat(ast3.getExpr()).isEqualTo(astIss2.getAst().getExpr());
  }

  @Test
  void comprehensionLocalVariablesShadowNamespacedIdentifiers() {
    Env env =
        newEnv(
            container("com.example"),
            declarations(
                Decls.newVar("com.example.y", Decls.Int),
                Decls.newVar("y", Decls.String),
                Decls.newVar("com.example.y.z", Decls.Int)));

    AstIssuesTuple astIss = env.compile("[0].exists(y, y == 0)");
    assertThat(astIss.hasIssues()).isFalse();
    assertThat(env.program(astIss.getAst()).eval(mapOf("com.example.y", 42L)).getVal())
        .isSameAs(True);

    astIss = env.compile("['compre'].exists(y, .y == 'y')");
    assertThat(astIss.hasIssues()).isFalse();
    assertThat(env.program(astIss.getAst()).eval(mapOf("y", "y")).getVal()).isSameAs(True);

    astIss = env.compile("[{'z': 0}].exists(y, y.z == 0)");
    assertThat(astIss.hasIssues()).isFalse();
    assertThat(env.program(astIss.getAst()).eval(mapOf("com.example.y.z", 42L)).getVal())
        .isSameAs(True);
  }

  @Test
  void bindMacroIntroducesLocalVariable() {
    Env env =
        newEnv(container("com.example"), declarations(Decls.newVar("com.example.x", Decls.Int)));

    AstIssuesTuple astIss = env.compile("cel.bind(x, 1, x + 1)");
    assertThat(astIss.hasIssues()).isFalse();
    assertThat(
            env.program(astIss.getAst())
                .eval(mapOf("com.example.x", 42L))
                .getVal()
                .equal(IntT.intOf(2)))
        .isSameAs(True);

    astIss = env.compile("cel.bind(x, {'y': 0}, x.y == 0)");
    assertThat(astIss.hasIssues()).isFalse();
    assertThat(env.program(astIss.getAst()).eval(mapOf("com.example.x.y", 42L)).getVal())
        .isSameAs(True);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        // The variables `acme.x`, `x.y`, and `acme.m.y` exist, too.
        "[1].map(x, [2].map(i, x)) == [[1]]",
        "[1].exists(x, [2].exists(i, x == 1))",
        "[1].map(x, [2].map(i, [3].map(j, x + i + j))) == [[[6]]]",
        "[1].map(x, [2].map(x, [3].map(i, x))) == [[[2]]]",
        "[{'y': 1}].map(x, [2].map(i, x.y)) == [[1]]",
        "[{'y': 1}].exists(x, [2].exists(i, has(x.y)))",
        "[{'y': {'z': 1}}].map(m, [2].map(i, m.y.z)) == [[1]]",
        // No variable name continues after an index that isn't a string.
        "[[{'y': 1}]].map(x, x[0].y) == [1]",
        "[[{'y': 1}]].map(x, [0].map(i, x[i].y)) == [[1]]",
        "[1].map(i, x) == ['acme.x']",
        "[1].map(i, [2].map(j, x)) == [['acme.x']]",
        "[1].map(x, [2].map(i, .acme.x)) == [['acme.x']]",
        "[1].map(x, [2].map(i, .x.y)) == [['x.y']]",
        "[1].map(i, [2].map(j, m.y)) == [['acme.m.y']]"
      })
  void variablesOfOuterLoopsShadowDeclaredNames(String expression) {
    Env env =
        newEnv(
            container("acme"),
            declarations(
                Decls.newVar("acme.x", Decls.String),
                Decls.newVar("acme.m.y", Decls.String),
                Decls.newVar("x.y", Decls.String)));
    Map<Object, Object> input = mapOf("acme.x", "acme.x", "acme.m.y", "acme.m.y", "x.y", "x.y");

    AstIssuesTuple checked = env.compile(expression);
    assertThat(checked.hasIssues()).describedAs("%s", checked.getIssues()).isFalse();
    assertThat(env.program(checked.getAst()).eval(input).getVal()).isSameAs(True);

    Ast unchecked = env.parse(expression).getAst();
    assertThat(env.program(unchecked).eval(input).getVal()).isSameAs(True);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        // U+10000 and later are surrogate pairs in Java, and greater than U+E000 to U+FFFF.
        "s < t",
        "s <= t",
        "!(s > t)",
        "!(s >= t)",
        "t > s",
        "dyn(s) < dyn(t)",
        "'a' + s < 'a' + t",
        "bytes(s) < bytes(t)",
        "'\\uD7FF' < t",
        "t < '\\U00010001'",
        "s < s + 'a' && t < t + 'a'",
        "matches('foobar', 'foo.*') && 'foobar'.matches('foo.*')",
        "!matches(s, '^a')"
      })
  void stringFunctions(String expression) {
    Env env =
        newEnv(declarations(Decls.newVar("s", Decls.String), Decls.newVar("t", Decls.String)));
    AstIssuesTuple compiled = env.compile(expression);
    assertThat(compiled.hasIssues()).describedAs("%s", compiled.getIssues()).isFalse();
    for (EvalOption option : List.of(OptTrackState, OptExhaustiveEval, OptOptimize)) {
      assertThat(
              env.program(compiled.getAst(), evalOptions(option))
                  .eval(Map.of("s", "\uFFFF", "t", "\uD800\uDC00"))
                  .getVal())
          .isSameAs(True);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "t && u == b'\\\\n'",
        "t && h.`a-b` == 5",
        "t && has(h.`a-b`)",
        "t && [?optional.of(1), 2] == [i]",
        "t && [?optional.of(1), 1 + 1, i] == [1, 2, 1]",
        "t && {?'a': optional.of(1), 'b': 1 + 1, 'c': i} == {'a': 1, 'b': 2, 'c': 1}",
        "t && h.?`a-b`.orValue(1) == i",
        "t && h[?'x'].orValue(1) == i",
        "t && (-i).max(i) == i",
        "t && double(i) < double('Infinity')"
      })
  void residualKeepsLiteralsAndNames(String expression) {
    Env env =
        newEnv(
            OptionalLib.optionals(),
            declarations(
                Decls.newVar("t", Decls.Bool),
                Decls.newVar("u", Decls.Bytes),
                Decls.newVar("i", Decls.Int),
                Decls.newVar("h", Decls.newMapType(Decls.String, Decls.Int)),
                Decls.newFunction(
                    "max",
                    Decls.newInstanceOverload(
                        "int_max_int", List.of(Decls.Int, Decls.Int), Decls.Int))));
    ProgramOption functions =
        functions(
            Overload.binary("max", (a, b) -> IntT.intOf(Math.max(a.intValue(), b.intValue()))));
    Map<String, Object> vars =
        Map.of(
            "t",
            true,
            "u",
            "\\n".getBytes(StandardCharsets.UTF_8),
            "i",
            1L,
            "h",
            Map.of("a-b", 5L));

    AstIssuesTuple compiled = env.compile(expression);
    assertThat(compiled.hasIssues()).describedAs("%s", compiled.getIssues()).isFalse();
    Val expected = env.program(compiled.getAst(), functions).eval(vars).getVal();
    assertThat(expected).isInstanceOf(BoolT.class);

    EvalResult partial =
        env.program(compiled.getAst(), functions, evalOptions(OptTrackState, OptPartialEval))
            .eval(
                partialVars(
                    vars, attributePattern("u"), attributePattern("i"), attributePattern("h")));
    assertThat(partial.getVal()).matches(UnknownT::isUnknown);
    Ast residual = env.residualAst(compiled.getAst(), partial.getEvalDetails());
    assertThat(env.program(residual, functions).eval(vars).getVal())
        .describedAs("%s", astToString(residual))
        .isSameAs(expected);
  }

  @ParameterizedTest
  @ValueSource(strings = {"dyn(s) < n", "dyn(s) >= n", "!(dyn(s) < n)", "dyn('a') < dyn(null)"})
  void stringsAreNotComparableWithNull(String expression) {
    Env env = newEnv(declarations(Decls.newVar("s", Decls.String), Decls.newVar("n", Decls.Dyn)));
    AstIssuesTuple compiled = env.compile(expression);
    assertThat(compiled.hasIssues()).describedAs("%s", compiled.getIssues()).isFalse();
    Map<String, Object> variables = new HashMap<>();
    variables.put("s", "a");
    variables.put("n", null);
    for (EvalOption option : List.of(OptTrackState, OptExhaustiveEval, OptOptimize)) {
      assertThat(env.program(compiled.getAst(), evalOptions(option)).eval(variables).getVal())
          .hasToString("no such overload: string.compare(null_type)");
    }
  }

  @Test
  void valuesOfDifferentTypesAreUnequal() {
    List<String> values =
        List.of(
            "null",
            "true",
            "1",
            "2u",
            "3.0",
            "'a'",
            "b'a'",
            "[1]",
            "{'a': 1}",
            "duration('1s')",
            "timestamp(0)",
            "type(1)",
            "optional.none()");
    Env env = newEnv(OptionalLib.optionals(), declarations(Decls.newVar("u", Decls.Dyn)));
    for (EvalOption option : List.of(OptTrackState, OptExhaustiveEval, OptOptimize)) {
      Function<String, Val> eval =
          expression ->
              env.program(env.compile(expression).getAst(), evalOptions(OptPartialEval, option))
                  .eval(partialVars(emptyMap(), attributePattern("u")))
                  .getVal();
      for (String left : values) {
        for (String right : values) {
          String pair = format("dyn(%s) %%s dyn(%s)", left, right);
          Val equal = boolOf(left.equals(right));
          assertThat(eval.apply(format(pair, "=="))).describedAs(pair).isSameAs(equal);
          assertThat(eval.apply(format(pair, "!="))).describedAs(pair).isNotSameAs(equal);
          assertThat(eval.apply(format("[dyn(%s)] == [dyn(%s)]", left, right)))
              .describedAs(pair)
              .isSameAs(equal);
          assertThat(eval.apply(format("dyn(%s) in [dyn(%s)]", left, right)))
              .describedAs(pair)
              .isSameAs(equal);
        }
        assertThat(eval.apply(format("dyn(%s) == u", left))).matches(UnknownT::isUnknown);
        assertThat(eval.apply(format("u != dyn(%s)", left))).matches(UnknownT::isUnknown);
        assertThat(eval.apply(format("dyn(%s) == dyn(1 / 0)", left))).matches(Err::isError);
        assertThat(eval.apply(format("dyn(1 / 0) != dyn(%s)", left))).matches(Err::isError);
      }
    }
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = ';',
      value = {
        ".k                                     ; input   ; unknown",
        ".k + '!'                               ; input!  ; unknown",
        ".k == 'input'                          ; true    ; unknown",
        "[.k].exists(x, x == 'input')           ; true    ; unknown",
        "['input'].exists(k, k == .k)           ; true    ; unknown",
        "['a'].map(k, .k)[0]                    ; input   ; unknown",
        "['a'].map(k, ['b'].map(k, .k)[0])[0]   ; input   ; unknown",
        "['a'].map(k, k)[0]                     ; a       ; a",
        ".m.f                                   ; input.f ; unknown",
        "[{'f': 'a'}].map(m, .m.f)[0]           ; input.f ; unknown",
        "[{'f': 'a'}].map(m, m.f)[0]            ; a       ; a",
        "[{'f': 'a'}].map(m, [1].map(i, m.f)[0])[0] ; a   ; a",
        ".g                                     ; global  ; global",
        "['a'].map(g, .g)[0]                    ; global  ; global",
        "type(k) == .string                     ; true    ; unknown"
      })
  void leadingDotSkipsOnlyLoopVariables(String expression, String expected, String partial) {
    Env env =
        newEnv(
            declarations(
                Decls.newVar("k", Decls.String),
                Decls.newVar("g", Decls.String),
                Decls.newVar("m", Decls.newMapType(Decls.String, Decls.String)),
                // Only unchecked programs can prefer this name to the loop variable.
                Decls.newVar("m.f", Decls.String)));
    Map<Object, Object> values = mapOf("k", "input", "m.f", "input.f");
    ActivationFunction function =
        name -> {
          assertThat(name).doesNotStartWith(".");
          return values.getOrDefault(name, ActivationFunction.ABSENT);
        };
    ProgramOption globals = globals(mapOf("k", "global k", "g", "global", "m.f", "global m.f"));

    AstIssuesTuple checked = env.compile(expression);
    assertThat(checked.hasIssues()).describedAs("%s", checked.getIssues()).isFalse();
    for (Ast ast : List.of(checked.getAst(), env.parse(expression).getAst())) {
      for (EvalOption option :
          List.of(OptPartialEval, OptTrackState, OptExhaustiveEval, OptDisableNativeEval)) {
        Program program = env.program(ast, evalOptions(OptPartialEval, option), globals);
        assertThat(asText(program.eval(values).getVal())).isEqualTo(expected);
        assertThat(asText(program.eval(function).getVal())).isEqualTo(expected);
        assertThat(
                asText(
                    program
                        .eval(partialVars(values, attributePattern("k"), attributePattern("m.f")))
                        .getVal()))
            .describedAs("partial, %s, checked: %s", option, ast.isChecked())
            .isEqualTo(partial);
      }
    }
  }

  private static String asText(Val val) {
    return isError(val) ? "error" : isUnknown(val) ? "unknown" : val.value().toString();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = ';',
      value = {
        // Errors and unknown values matter only where the variable is used.
        "cel.bind(x, 1 / 0, true)                      ; true",
        "cel.bind(x, 1 / 0, x == 1 || true)            ; true",
        "cel.bind(x, m['k'], 'k' in m && x > 1)        ; false",
        "cel.bind(x, 1 / 0, x == 1)                    ; error",
        "cel.bind(x, u, true)                          ; true",
        "cel.bind(x, u, x == 1 || true)                ; true",
        "cel.bind(x, u, x == 1)                        ; unknown",
        // The variable isn't visible in its own value.
        "cel.bind(x, 1, cel.bind(x, x + 1, x == 2))    ; true",
        "cel.bind(x, [1, 2], x.exists(x, x == 2))      ; true",
        "[1, 2].all(i, cel.bind(x, i, x == i))         ; true",
        "cel.bind(x, null, x == null)                  ; true"
      })
  void bindActsLikeSubstitution(String expression, String expected) {
    Env env =
        newEnv(
            declarations(
                Decls.newVar("m", Decls.newMapType(Decls.String, Decls.Int)),
                Decls.newVar("u", Decls.Int)));
    Ast ast = env.compile(expression).getAst();
    assertThat(ast.getResultType()).isEqualTo(Decls.Bool);
    for (EvalOption option : List.of(OptPartialEval, OptTrackState, OptExhaustiveEval)) {
      Val val =
          env.program(ast, evalOptions(OptPartialEval, option))
              .eval(partialVars(mapOf("m", emptyMap()), attributePattern("u")))
              .getVal();
      assertThat(asText(val)).describedAs("%s", option).isEqualTo(expected);
    }
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = ';',
      value = {
        "[1].all(k, k, true)               ; duplicate variable name: k",
        "[1].exists(k, k, true)            ; duplicate variable name: k",
        "{1: 1}.existsOne(k, k, true)      ; duplicate variable name: k",
        "[1].transformList(k, k, 1)        ; duplicate variable name: k",
        "[1].transformMap(k, k, true, 1)   ; duplicate variable name: k",
        "[1].all(__result__, v, true)      ; iteration variable overwrites accumulator variable",
        "[1].all(k, __result__, true)      ; iteration variable overwrites accumulator variable",
        "[1].all(__result__, true)         ; iteration variable overwrites accumulator variable",
        "[1].exists(__result__, true)      ; iteration variable overwrites accumulator variable",
        "[1].exists_one(__result__, true)  ; iteration variable overwrites accumulator variable",
        "[1].map(__result__, 1)            ; iteration variable overwrites accumulator variable",
        "[1].map(__result__, true, 1)      ; iteration variable overwrites accumulator variable",
        "[1].filter(__result__, true)      ; iteration variable overwrites accumulator variable",
        "[1].all(k, 1, true)               ; argument must be a simple name"
      })
  void macrosCheckTheirVariables(String expression, String message) {
    AstIssuesTuple astIss = newEnv().parse(expression);
    assertThat(astIss.hasIssues()).isTrue();
    assertThat(astIss.getIssues().getErrors())
        .extracting(CELError::getMessage)
        .containsExactly(message);
  }

  @Test
  void loopsWithTheSameVariableTwiceAreIssues() {
    Env env = newEnv();
    ParsedExpr.Builder parsed =
        astToParsedExpr(env.parse("[1].all(k, v, true)").getAst()).toBuilder();
    parsed.getExprBuilder().getComprehensionExprBuilder().setIterVar2("k");
    AstIssuesTuple astIss = env.check(parsedExprToAst(parsed.build()));
    assertThat(astIss.getIssues().getErrors())
        .extracting(CELError::getMessage)
        .containsExactly("duplicate variable name: k");
  }

  @Test
  void blockMacrosIntroduceSequentialLocalVariables() {
    Env env = newEnv(macros(Macro.TestOnlyBlockMacros));

    AstIssuesTuple astIss =
        env.compile("cel.block([1, cel.index(0) + 1, cel.index(1) + 1], cel.index(2))");

    assertThat(astIss.hasIssues()).isFalse();
    assertThat(env.program(astIss.getAst()).eval(emptyMap()).getVal().equal(IntT.intOf(3)))
        .isSameAs(True);
  }

  @Test
  void blockMacrosCanNameComprehensionVariables() {
    Env env = newEnv(macros(Macro.TestOnlyBlockMacros));

    AstIssuesTuple astIss =
        env.compile(
            "[1, 2].map(cel.iterVar(0, 0), "
                + "[cel.iterVar(0, 0) + cel.iterVar(0, 0)])[1][0] == 4");

    assertThat(astIss.hasIssues()).isFalse();
    assertThat(env.program(astIss.getAst()).eval(emptyMap()).getVal()).isSameAs(True);
  }

  @Test
  void twoVariableComprehensionsBindListIndexAndValue() {
    Env env = newEnv();

    AstIssuesTuple astIss = env.compile("[2, 4, 6].transformList(i, v, i + v)[2] == 8");

    assertThat(astIss.hasIssues()).isFalse();
    assertThat(env.program(astIss.getAst()).eval(emptyMap()).getVal()).isSameAs(True);
    assertThat(
            env.program(astIss.getAst(), evalOptions(OptExhaustiveEval)).eval(emptyMap()).getVal())
        .isSameAs(True);
  }

  @Test
  void twoVariableComprehensionsBindMapKeyAndValue() {
    Env env = newEnv();

    AstIssuesTuple astIss =
        env.compile("{'foo': 'bar'}.transformMap(k, v, k + v)['foo'] == 'foobar'");

    assertThat(astIss.hasIssues()).isFalse();
    assertThat(env.program(astIss.getAst()).eval(emptyMap()).getVal()).isSameAs(True);
    assertThat(
            env.program(astIss.getAst(), evalOptions(OptExhaustiveEval)).eval(emptyMap()).getVal())
        .isSameAs(True);
  }

  @Test
  void AstToString() {
    Env stdEnv = newEnv();
    String in = "a + b - (c ? (-d + 4) : e)";
    AstIssuesTuple astIss = stdEnv.parse(in);
    assertThat(astIss.hasIssues()).isFalse();
    String expr = astToString(astIss.getAst());
    assertThat(expr).isEqualTo(in);
  }

  @Test
  void CheckedExprToAst_ConstantExpr() {
    Env stdEnv = newEnv();
    String in = "10";
    AstIssuesTuple astIss = stdEnv.compile(in);
    assertThat(astIss.hasIssues()).isFalse();
    CheckedExpr expr = astToCheckedExpr(astIss.getAst());
    Ast ast2 = checkedExprToAst(expr);
    assertThat(ast2.getExpr()).isEqualTo(astIss.getAst().getExpr());
  }

  @Test
  void compileReturnsParseIssuesWithoutChecking() {
    AstIssuesTuple result = newEnv().compile("a +");

    assertThat(result.hasIssues()).isTrue();
    assertThat(result.getAst()).isNull();
    assertThat(result.getIssues().getErrors()).isNotEmpty();
  }

  @Test
  void exampleWithBuiltins() {
    // Variables used within this expression environment.
    EnvOption decls =
        declarations(Decls.newVar("i", Decls.String), Decls.newVar("you", Decls.String));
    Env env = newEnv(decls);

    // Compile the expression.
    AstIssuesTuple astIss = env.compile("\"Hello \" + you + \"! I'm \" + i + \".\"");
    assertThat(astIss.hasIssues()).isFalse();

    // Create the program, and evaluate it against some input.
    Program prg = env.program(astIss.getAst());

    // If the Eval() call were provided with cel.evalOptions(OptTrackState) the details response
    // (2nd return) would be non-nil.
    EvalResult out =
        prg.eval(
            mapOf(
                "i", "CEL",
                "you", "world"));

    assertThat(out.getVal().equal(stringOf("Hello world! I'm CEL."))).isSameAs(True);
  }

  @Test
  void Abbrevs_Compiled() {
    // Test whether abbreviations successfully resolve at type-check time (compile time).
    Env env =
        newEnv(
            abbrevs("qualified.identifier.name"),
            declarations(Decls.newVar("qualified.identifier.name.first", Decls.String)));
    AstIssuesTuple astIss = env.compile("\"hello \"+ name.first"); // abbreviation resolved here.
    assertThat(astIss.hasIssues()).isFalse();
    Program prg = env.program(astIss.getAst());
    EvalResult out = prg.eval(mapOf("qualified.identifier.name.first", "Jim"));
    assertThat(out.getVal().value()).isEqualTo("hello Jim");
  }

  @Test
  void Abbrevs_Parsed() {
    // Test whether abbreviations are resolved properly at evaluation time.
    Env env = newEnv(abbrevs("qualified.identifier.name"));
    AstIssuesTuple astIss = env.parse("\"hello \" + name.first");
    assertThat(astIss.hasIssues()).isFalse();
    Program prg = env.program(astIss.getAst()); // abbreviation resolved here.
    EvalResult out = prg.eval(mapOf("qualified.identifier.name", mapOf("first", "Jim")));
    assertThat(out.getVal().value()).isEqualTo("hello Jim");
  }

  @Test
  @SuppressWarnings("removal")
  void Abbrevs_Disambiguation() {
    Env env =
        newEnv(
            abbrevs("external.Expr"),
            container("google.api.expr.v1alpha1"),
            types(Expr.getDefaultInstance()),
            declarations(
                Decls.newVar("test", Decls.Bool), Decls.newVar("external.Expr", Decls.String)));
    // This expression will return either a string or a protobuf Expr value depending on the value
    // of the 'test' argument. The fully qualified type name is used indicate that the protobuf
    // typed 'Expr' should be used rather than the abbreviatation for 'external.Expr'.
    AstIssuesTuple astIss = env.compile("test ? dyn(Expr) : google.api.expr.v1alpha1.Expr{id: 1}");
    assertThat(astIss.hasIssues()).isFalse();
    Program prg = env.program(astIss.getAst());
    EvalResult out = prg.eval(mapOf("test", true, "external.Expr", "string expr"));
    assertThat(out.getVal().value()).isEqualTo("string expr");
    out = prg.eval(mapOf("test", false, "external.Expr", "wrong expr"));
    Expr want = Expr.newBuilder().setId(1).build();
    Expr got = out.getVal().convertToNative(Expr.class);
    assertThat(got).isEqualTo(want);
  }

  @Test
  void CustomEnvError() {
    Env e = newCustomEnv(StdLib(), StdLib());
    AstIssuesTuple xIss = e.compile("a.b.c == true");
    assertThat(xIss.hasIssues()).isTrue();
  }

  @Test
  void CustomEnv() {
    Env e = newCustomEnv(declarations(Decls.newVar("a.b.c", Decls.Bool)));

    // t.Run("err", func(t *testing.T) {
    AstIssuesTuple xIss = e.compile("a.b.c == true");
    assertThat(xIss.hasIssues()).isTrue();

    // t.Run("ok", func(t *testing.T) {
    AstIssuesTuple astIss = e.compile("a.b.c");
    assertThat(astIss.hasIssues()).isFalse();
    Program prg = e.program(astIss.getAst());
    EvalResult out = prg.eval(mapOf("a.b.c", true));
    assertThat(out.getVal()).isSameAs(True);
  }

  @Test
  @SuppressWarnings("removal")
  void CustomEnvCanSubsetStandardLibrary() {
    Env withoutStdLib = newCustomEnv(declarations(Decls.newVar("resource.name", Decls.String)));
    AstIssuesTuple missingStartsWith =
        withoutStdLib.compile("resource.name.startsWith(\"projects/\")");
    assertThat(missingStartsWith.hasIssues()).isTrue();

    Env withSelectedStartsWith =
        newCustomEnv(
            declarations(
                Decls.newVar("resource.name", Decls.String),
                Decls.newFunction(
                    Overloads.StartsWith,
                    Decls.newInstanceOverload(
                        Overloads.StartsWithString,
                        asList(Decls.String, Decls.String),
                        Decls.Bool))));
    AstIssuesTuple astIss =
        withSelectedStartsWith.compile("resource.name.startsWith(\"projects/\")");
    assertThat(astIss.hasIssues()).isFalse();

    Program prg =
        withSelectedStartsWith.program(
            astIss.getAst(),
            functions(
                Overload.binary(
                    Overloads.StartsWith,
                    (value, prefix) -> {
                      if (!(value instanceof StringT) || !(prefix instanceof StringT)) {
                        return newErr("invalid arguments to startsWith");
                      }
                      return boolOf(
                          value
                              .convertToNative(String.class)
                              .startsWith(prefix.convertToNative(String.class)));
                    })));

    assertThat(prg.eval(mapOf("resource.name", "projects/example")).getVal()).isSameAs(True);
    assertThat(prg.eval(mapOf("resource.name", "buckets/example")).getVal()).isSameAs(False);
  }

  @Test
  void ProgramUsesCheckedOverloadIdForCustomFunctionDispatch() {
    Env env =
        newEnv(
            declarations(
                Decls.newVar("value", Decls.Int),
                Decls.newFunction(
                    "is_even",
                    Decls.newOverload("is_even_int", singletonList(Decls.Int), Decls.Bool))));

    AstIssuesTuple astIss = env.compile("is_even(value)");
    assertThat(astIss.hasIssues()).isFalse();

    Program program =
        env.program(
            astIss.getAst(),
            functions(
                Overload.unary(
                    "is_even_int",
                    value -> boolOf(((Number) value.value()).longValue() % 2 == 0))));

    assertThat(program.eval(mapOf("value", 42L)).getVal()).isSameAs(True);
    assertThat(program.eval(mapOf("value", 41L)).getVal()).isSameAs(False);
  }

  @Test
  void HomogeneousAggregateLiterals() {
    Env e =
        newCustomEnv(
            declarations(
                Decls.newVar("name", Decls.String),
                Decls.newFunction(
                    Operator.In.id,
                    Decls.newOverload(
                        Overloads.InList,
                        asList(Decls.String, Decls.newListType(Decls.String)),
                        Decls.Bool),
                    Decls.newOverload(
                        Overloads.InMap,
                        asList(Decls.String, Decls.newMapType(Decls.String, Decls.Bool)),
                        Decls.Bool))),
            homogeneousAggregateLiterals());

    // t.Run("err_list", func(t *testing.T) {
    AstIssuesTuple xIss = e.compile("name in ['hello', 0]");
    assertThat(xIss.getIssues()).isNotNull();
    assertThat(xIss.hasIssues()).isTrue();
    // })
    // t.Run("err_map_key", func(t *testing.T) {
    xIss = e.compile("name in {'hello':'world', 1:'!'}");
    assertThat(xIss.getIssues()).isNotNull();
    assertThat(xIss.hasIssues()).isTrue();
    // })
    // t.Run("err_map_val", func(t *testing.T) {
    xIss = e.compile("name in {'hello':'world', 'goodbye':true}");
    assertThat(xIss.getIssues()).isNotNull();
    assertThat(xIss.hasIssues()).isTrue();
    // })

    ProgramOption funcs =
        functions(
            Overload.binary(
                Operator.In.id,
                (lhs, rhs) -> {
                  if (rhs.type().hasTrait(Trait.ContainerType)) {
                    return ((Container) rhs).contains(lhs);
                  }
                  return valOrErr(rhs, "no such overload");
                }));
    // t.Run("ok_list", func(t *testing.T) {
    AstIssuesTuple astIss = e.compile("name in ['hello', 'world']");
    assertThat(astIss.hasIssues()).isFalse();
    Program prg = e.program(astIss.getAst(), funcs);
    EvalResult out = prg.eval(mapOf("name", "world"));
    assertThat(out.getVal()).isSameAs(True);
    // })
    // t.Run("ok_map", func(t *testing.T) {
    astIss = e.compile("name in {'hello': false, 'world': true}");
    assertThat(astIss.hasIssues()).isFalse();
    prg = e.program(astIss.getAst(), funcs);
    out = prg.eval(mapOf("name", "world"));
    assertThat(out.getVal()).isSameAs(True);
    // })
  }

  @Test
  void Customtypes() {
    Type exprType = Decls.newObjectType("google.api.expr.v1alpha1.Expr");
    TypeRegistry reg = newEmptyRegistry();
    Env e =
        newEnv(
            customTypeAdapter(reg),
            customTypeProvider(reg),
            container("google.api.expr.v1alpha1"),
            types(Expr.getDefaultInstance(), BoolT.BoolType, IntT.IntType, StringT.StringType),
            declarations(Decls.newVar("expr", exprType)));

    AstIssuesTuple astIss =
        e.compile(
            "expr == Expr{id: 2,\n"
                + "\t\t\tcall_expr: Expr.Call{\n"
                + "\t\t\t\tfunction: \"_==_\",\n"
                + "\t\t\t\targs: [\n"
                + "\t\t\t\t\tExpr{id: 1, ident_expr: Expr.Ident{ name: \"a\" }},\n"
                + "\t\t\t\t\tExpr{id: 3, ident_expr: Expr.Ident{ name: \"b\" }}]\n"
                + "\t\t\t}}");
    assertThat(astIss.getAst().getResultType()).isEqualTo(Decls.Bool);
    Program prg = e.program(astIss.getAst());
    Object vars =
        mapOf(
            "expr",
            Expr.newBuilder()
                .setId(2)
                .setCallExpr(
                    Call.newBuilder()
                        .setFunction("_==_")
                        .addAllArgs(
                            asList(
                                Expr.newBuilder()
                                    .setId(1)
                                    .setIdentExpr(Ident.newBuilder().setName("a"))
                                    .build(),
                                Expr.newBuilder()
                                    .setId(3)
                                    .setIdentExpr(Ident.newBuilder().setName("b"))
                                    .build())))
                .build());
    EvalResult out = prg.eval(vars);
    assertThat(out.getVal()).isSameAs(True);
  }

  @Test
  @Disabled("IMPLEMENT ME")
  void TypeIsolation() {
    //	b = ioutil.ReadFile("testdata/team.fds")
    //	var fds descpb.FileDescriptorSet
    //	if err = proto.Unmarshal(b, &fds); err != nil {
    //		t.Fatal("can't unmarshal descriptor data: ", err)
    //	}
    //
    //	Env e = newEnv(
    //		typeDescs(&fds),
    //		declarations(
    //			Decls.newVar("myteam",
    //				Decls.newObjectType("cel.testdata.Team"))));
    //
    //	String src = "myteam.members[0].name == 'Cyclops'";
    //	AstIssuesTuple xIss = e.compile(src)
    //	assertThat(xIss.getIssues().err()).isNull();
    //
    //	// Ensure that isolated types don't leak through.
    //	Env e2 = newEnv(
    //		declarations(
    //			Decls.newVar("myteam",
    //				Decls.newObjectType("cel.testdata.Team"))))
    //	xIss = e2.compile(src)
    //	if iss == nil || iss.Err() == nil {
    //		t.Errorf("wanted compile failure for unknown message.")
    //	}
  }

  @Test
  @Disabled("IMPLEMENT ME")
  void DynamicProto() {
    //	b = ioutil.ReadFile("testdata/team.fds");
    //	var fds descpb.FileDescriptorSet
    //	if err = proto.Unmarshal(b, &fds); err != nil {
    //		t.Fatalf("proto.Unmarshal() failed: %v", err)
    //	}
    //	files = (&fds).GetFile()
    //	fileCopy = make([]interface{}, len(files))
    //	for i = 0; i < len(files); i++ {
    //		fileCopy[i] = files[i]
    //	}
    //	pbFiles = protodesc.NewFiles(&fds);
    //	Env e = newEnv(
    //		container("cel"),
    //		// The following is identical to registering the FileDescriptorSet;
    //		// however, it tests a different code path which aggregates individual
    //		// FileDescriptorProto values together.
    //		typeDescs(fileCopy...),
    //		// Additionally, demonstrate that double registration of files doesn't
    //		// cause any problems.
    //		typeDescs(pbFiles),
    //	);
    //	src = `testdata.Team{name: 'X-Men', members: [
    //		testdata.Mutant{name: 'Jean Grey', level: 20},
    //		testdata.Mutant{name: 'Cyclops', level: 7},
    //		testdata.Mutant{name: 'Storm', level: 7},
    //		testdata.Mutant{name: 'Wolverine', level: 11}
    //	]}`
    //	AstIssuesTuple astIss = e.compile(src)
    //	assertThat(astIss.hasIssues()).isFalse();
    //  Program  prg = e.program(astIss.getAst(), evalOptions(OptOptimize));
    //  EvalResult out = prg.eval(noVars);
    //	obj, ok = out.(Trait.Indexer)
    //	if !ok {
    //		t.Fatalf("unable to convert output to object: %v", out)
    //	}
    //	if obj.Get(types.String("name")).equal(types.String("X-Men")) == types.False {
    //		t.Fatalf("got field 'name' %v, wanted X-Men", obj.Get(types.String("name")))
    //	}
  }

  @Test
  @Disabled("IMPLEMENT ME")
  void DynamicProto_Input() {
    //	b = ioutil.ReadFile("testdata/team.fds");
    //	var fds descpb.FileDescriptorSet
    //	if err = proto.Unmarshal(b, &fds); err != nil {
    //		t.Fatalf("proto.Unmarshal() failed: %v", err)
    //	}
    //	files = (&fds).GetFile()
    //	fileCopy = make([]interface{}, len(files))
    //	for i = 0; i < len(files); i++ {
    //		fileCopy[i] = files[i]
    //	}
    //	pbFiles = protodesc.NewFiles(&fds);
    //	desc = pbFiles.FindDescriptorByName("cel.testdata.Mutant");
    //	msgDesc, ok = desc.(protoreflect.MessageDescriptor)
    //	if !ok {
    //		t.Fatalf("desc not convertible to MessageDescriptor: %T", desc)
    //	}
    //	wolverine = dynamicpb.NewMessage(msgDesc)
    //	wolverine.ProtoReflect().Set(msgDesc.Fields().ByName("name"),
    // protoreflect.ValueOfString("Wolverine"))
    //	Env e = newEnv(
    //		// The following is identical to registering the FileDescriptorSet;
    //		// however, it tests a different code path which aggregates individual
    //		// FileDescriptorProto values together.
    //		typeDescs(fileCopy...),
    //		declarations(Decls.newVar("mutant", Decls.newObjectType("cel.testdata.Mutant"))),
    //	);
    //	src = `has(mutant.name) && mutant.name == 'Wolverine'`
    //	AstIssuesTuple astIss = e.compile(src);
    //	assertThat(astIss.hasIssues()).isFalse();
    //  Program  prg = e.program(astIss.getAst(), evalOptions(OptOptimize));
    //  EvalResult out = prg.eval(map[string]interface{}{
    //		"mutant": wolverine,
    //	});
    //	obj, ok = out.(types.Bool)
    //	if !ok {
    //		t.Fatalf("unable to convert output to object: %v", out)
    //	}
    //	if obj != types.True {
    //		t.Errorf("got %v, wanted true", out)
    //	}
  }

  @Test
  void partialEvaluationAppliesPatternsWithGlobalsAndInsideComprehensions() {
    Env env =
        newEnv(
            declarations(
                Decls.newVar("a", Decls.Int),
                Decls.newVar("b", Decls.Int),
                Decls.newVar("x", Decls.Int),
                Decls.newVar("xs", Decls.newListType(Decls.Int))));
    Map<String, Object> bindings = Map.of("a", 1L, "b", 2L, "x", 1L, "xs", List.of(1L, 2L));
    Map<String, Object> withoutGlobal = Map.of("a", 1L, "x", 1L, "xs", List.of(1L, 2L));

    for (EvalOption[] options :
        List.of(
            new EvalOption[] {OptPartialEval},
            new EvalOption[] {OptPartialEval, OptDisableNativeEval})) {
      for (boolean withGlobals : List.of(false, true)) {
        Object vars =
            withGlobals
                ? partialVars(withoutGlobal, attributePattern("a"), attributePattern("x"))
                : partialVars(bindings, attributePattern("a"), attributePattern("x"));
        for (String expression :
            List.of(
                "a == 1",
                "a + b == 3",
                "xs.exists(e, e == a)",
                "[1, 2].exists(e, e == a)",
                "xs.map(e, e + a)[0] == 2")) {
          Ast ast = env.compile(expression).getAst();
          Program program =
              withGlobals
                  ? env.program(ast, evalOptions(options), globals(Map.of("b", 2L)))
                  : env.program(ast, evalOptions(options));
          assertThat(program.eval(vars).getVal())
              .as("%s globals=%s %s", expression, withGlobals, Arrays.toString(options))
              .isInstanceOf(UnknownT.class);
        }
        // A comprehension variable shadows the root variable a pattern names.
        for (String expression : List.of("xs.exists(x, x == 2)", "xs.all(x, x > 0)")) {
          Ast ast = env.compile(expression).getAst();
          Program program =
              withGlobals
                  ? env.program(ast, evalOptions(options), globals(Map.of("b", 2L)))
                  : env.program(ast, evalOptions(options));
          assertThat(program.eval(vars).getVal())
              .as("%s globals=%s %s", expression, withGlobals, Arrays.toString(options))
              .isSameAs(True);
        }
      }
    }
  }

  @Test
  void unknownPatternsApplyToDynamicKeys() {
    Env env =
        newEnv(
            declarations(
                Decls.newVar("m", Decls.newMapType(Decls.String, Decls.Int)),
                Decls.newVar("names", Decls.newMapType(Decls.String, Decls.String)),
                Decls.newVar("xs", Decls.newListType(Decls.Int)),
                Decls.newVar("i", Decls.Int),
                Decls.newVar("k", Decls.String),
                Decls.newVar("q", Decls.String)));
    Object vars =
        partialVars(
            Map.of(
                "m",
                Map.of("a", 1L, "b", 2L),
                "names",
                Map.of("x", "a", "y", "b"),
                "xs",
                List.of(10L, 11L),
                "i",
                0L,
                "k",
                "a",
                "q",
                "a"),
            attributePattern("m").qualString("a"),
            attributePattern("m").qualString("pending"),
            attributePattern("xs").qualInt(0));

    for (EvalOption[] options :
        List.of(
            new EvalOption[] {OptPartialEval},
            new EvalOption[] {OptPartialEval, OptDisableNativeEval},
            new EvalOption[] {OptPartialEval, OptTrackState},
            new EvalOption[] {OptPartialEval, OptExhaustiveEval})) {
      for (String expression :
          List.of(
              "m[k]",
              "m[k] == 1",
              "m[names['x']]",
              "xs[i]",
              "['a'].exists(e, m[e] == 1)",
              "['pending'].exists(e, m[e] == 1)",
              "['a'].map(q, m[q])[0]")) {
        Program program = env.program(env.compile(expression).getAst(), evalOptions(options));
        assertThat(program.eval(vars).getVal())
            .as("%s %s", expression, Arrays.toString(options))
            .isInstanceOf(UnknownT.class);
      }
      // The key is resolved where the expression is, not in the evaluation input.
      for (String expression :
          List.of(
              "m[names['y']] == 2",
              "['b'].exists(e, m[e] == 2)",
              "['b'].all(q, m[q] == 2)",
              "['y'].exists(e, m[names[e]] == 2)",
              "['b'].exists(e, ['a'].exists(q, m[e] == 2))")) {
        Program program = env.program(env.compile(expression).getAst(), evalOptions(options));
        assertThat(program.eval(vars).getVal())
            .as("%s %s", expression, Arrays.toString(options))
            .isSameAs(True);
      }
    }
  }

  @Test
  void unknownFunctionsAndMessagesInsideOtherExpressionsAreIssues() {
    Env env = newEnv(declarations(Decls.newVar("s", Decls.String), Decls.newVar("x", Decls.Dyn)));
    for (String expression :
        List.of(
            "s.startWith('q')",
            "s.startWith('q') && true",
            "s.startWith('q') == 1",
            "s.startWith('q') ? 1 : 2",
            "[s.startWith('q')]",
            "{'a': s.startWith('q')}",
            "s.startWith('q').size() > 0",
            "[1].exists(i, s.startWith('q'))")) {
      assertThat(env.compile(expression).getIssues().toString())
          .as(expression)
          .containsOnlyOnce("undeclared reference to 'startWith'")
          .containsOnlyOnce("ERROR");
    }
    for (String expression :
        List.of("Foo{} == 1", "[Foo{}]", "Foo{}.bar", "has(Foo{}.bar) || true", "x == Foo{a: 1}")) {
      assertThat(env.compile(expression).getIssues().toString())
          .as(expression)
          .containsOnlyOnce("undeclared reference to 'Foo'")
          .containsOnlyOnce("ERROR");
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void elementsNextToAnUnknownElementAreKnown(boolean exactAggregates) {
    TypeRegistry registry =
        exactAggregates
            ? ProtoTypeRegistry.newExactAggregateRegistry()
            : ProtoTypeRegistry.newRegistry();
    Env env =
        newEnv(
            customTypeAdapter(registry),
            customTypeProvider(registry),
            declarations(
                Decls.newVar("m", Decls.newMapType(Decls.String, Decls.Int)),
                Decls.newVar("xs", Decls.newListType(Decls.Int)),
                Decls.newVar("any", Decls.Dyn),
                Decls.newVar("i", Decls.Int)));
    Object vars =
        partialVars(
            Map.of(
                "m",
                Map.of("a", 1L, "b", 2L),
                "xs",
                List.of(10L, 11L),
                "any",
                Map.of("a", List.of(1L), "b", List.of(2L)),
                "i",
                1L),
            attributePattern("m").qualString("a"),
            attributePattern("xs").qualInt(0),
            attributePattern("any").qualString("a"));

    for (EvalOption[] options :
        List.of(
            new EvalOption[] {OptPartialEval},
            new EvalOption[] {OptPartialEval, OptOptimize},
            new EvalOption[] {OptPartialEval, OptDisableNativeEval},
            new EvalOption[] {OptPartialEval, OptTrackState},
            new EvalOption[] {OptPartialEval, OptExhaustiveEval})) {
      for (String expression :
          List.of(
              "m.b == 2",
              "m['b'] == 2",
              "xs[1] == 11",
              "xs[i] == 11",
              "any.b == [2]",
              "any['b'][0] == 2",
              "xs[0] == 10 || xs[1] == 11",
              "[1].exists(z, xs[z] == 11)",
              "[1].map(z, xs[1]) == [11]")) {
        Program program = env.program(env.compile(expression).getAst(), evalOptions(options));
        assertThat(program.eval(vars).getVal())
            .as("%s %s", expression, Arrays.toString(options))
            .isSameAs(True);
      }
      for (String expression :
          List.of("m.a", "xs[0]", "any['a'][0]", "[0].exists(z, xs[z] == 10)", "size(xs)")) {
        Program program = env.program(env.compile(expression).getAst(), evalOptions(options));
        assertThat(program.eval(vars).getVal())
            .as("%s %s", expression, Arrays.toString(options))
            .isInstanceOf(UnknownT.class);
      }
    }
  }

  @Test
  void residualKeepsAnUnknownElementWithADynamicKey() {
    Env env =
        newEnv(
            declarations(
                Decls.newVar("m", Decls.newMapType(Decls.String, Decls.Int)),
                Decls.newVar("k", Decls.String)));
    Ast ast = env.compile("m[k] == 1").getAst();
    EvalResult result =
        env.program(ast, evalOptions(OptPartialEval, OptTrackState))
            .eval(
                partialVars(
                    Map.of("m", Map.of("a", 1L), "k", "a"), attributePattern("m").qualString("a")));

    assertThat(result.getVal()).isInstanceOf(UnknownT.class);
    assertThat(astToString(env.residualAst(ast, result.getEvalDetails()))).isEqualTo("m[k] == 1");
  }

  @Test
  void residualReplacesNullElementsWithNull() {
    Env env =
        newEnv(
            declarations(
                Decls.newVar("nulls", Decls.newListType(Decls.Dyn)), Decls.newVar("n", Decls.Dyn)));
    Map<String, Object> known = Map.of("nulls", singletonList(null));

    for (String element :
        List.of("nulls[0]", "[null][0]", "{1: null}[1]", "{2u: null}[2u]", "{true: null}[true]")) {
      Ast ast = env.compile(element + " == n").getAst();
      EvalResult result =
          env.program(ast, evalOptions(OptPartialEval, OptTrackState))
              .eval(partialVars(known, attributePattern("n")));

      assertThat(result.getVal()).as(element).isInstanceOf(UnknownT.class);
      assertThat(astToString(env.residualAst(ast, result.getEvalDetails())))
          .as(element)
          .isEqualTo("null == n");
    }
  }

  @Test
  void partialEvaluationResolvesNestedKeysOnce() {
    AtomicInteger calls = new AtomicInteger();
    Env env =
        newEnv(
            declarations(
                Decls.newVar("m", Decls.newMapType(Decls.String, Decls.String)),
                Decls.newVar("k", Decls.String),
                Decls.newFunction(
                    "f",
                    Decls.newOverload("f_string", singletonList(Decls.String), Decls.String))));
    ProgramOption counting =
        functions(
            Overload.unary(
                "f",
                value -> {
                  calls.incrementAndGet();
                  return value;
                }));
    String expression = "k";
    int depth = 8;
    for (int i = 0; i < depth; i++) {
      expression = "m[f(" + expression + ")]";
    }
    Ast ast = env.compile(expression).getAst();
    Object vars =
        partialVars(
            Map.of("m", Map.of("a", "a"), "k", "a"), attributePattern("m").qualString("other"));

    for (EvalOption[] options :
        List.of(
            new EvalOption[] {OptPartialEval},
            new EvalOption[] {OptPartialEval, OptTrackState},
            new EvalOption[] {OptPartialEval, OptExhaustiveEval})) {
      calls.set(0);
      assertThat(env.program(ast, evalOptions(options), counting).eval(vars).getVal())
          .isEqualTo(stringOf("a"));
      assertThat(calls).as(Arrays.toString(options)).hasValue(depth);
    }
  }

  @Test
  void GlobalVars() {
    Type mapStrDyn = Decls.newMapType(Decls.String, Decls.Dyn);
    Env e =
        newEnv(
            declarations(
                Decls.newVar("attrs", mapStrDyn),
                Decls.newVar("default", Decls.Dyn),
                Decls.newFunction(
                    "get",
                    Decls.newInstanceOverload(
                        "get_map", asList(mapStrDyn, Decls.String, Decls.Dyn), Decls.Dyn))));
    AstIssuesTuple astIss = e.compile("attrs.get(\"first\", attrs.get(\"second\", default))");

    // Create the program.
    ProgramOption funcs =
        functions(
            Overload.function(
                "get",
                args -> {
                  if (args.length != 3) {
                    return newErr("invalid arguments to 'get'");
                  }
                  if (!(args[0] instanceof Mapper attrs)) {
                    return newErr(
                        "invalid operand of type '%s' to obj.get(key, def)", args[0].type());
                  }
                  if (!(args[1] instanceof StringT key)) {
                    return newErr("invalid key of type '%s' to obj.get(key, def)", args[1].type());
                  }
                  Val defVal = args[2];
                  if (attrs.contains(key) == True) {
                    return attrs.get(key);
                  }
                  return defVal;
                }));

    // Global variables can be configured as a ProgramOption and optionally overridden on Eval.
    Program prg = e.program(astIss.getAst(), funcs, globals(mapOf("default", "third")));

    // t.Run("global_default", func(t *testing.T) {
    Object vars = mapOf("attrs", mapOf());
    EvalResult out = prg.eval(vars);
    assertThat(out.getVal().equal(stringOf("third"))).isSameAs(True);
    // })

    // t.Run("attrs_alt", func(t *testing.T) {
    vars = mapOf("attrs", mapOf("second", "yep"));
    out = prg.eval(vars);
    assertThat(out.getVal().equal(stringOf("yep"))).isSameAs(True);
    // })

    // t.Run("local_default", func(t *testing.T) {
    vars = mapOf("attrs", mapOf(), "default", "fourth");
    out = prg.eval(vars);
    assertThat(out.getVal().equal(stringOf("fourth"))).isSameAs(True);
    // })
  }

  @Test
  void CustomMacro() {
    Macro joinMacro =
        newReceiverMacro(
            "join",
            1,
            (eh, target, args) -> {
              Expr delim = args.get(0);
              Expr iterIdent = eh.ident("__iter__");
              Expr accuIdent = eh.ident("__result__");
              Expr init = eh.literalString("");
              Expr condition = eh.literalBool(true);
              Expr step =
                  eh.globalCall(
                      Operator.Conditional.id,
                      eh.globalCall(
                          Operator.Greater.id,
                          eh.receiverCall("size", accuIdent, emptyList()),
                          eh.literalInt(0)),
                      eh.globalCall(
                          Operator.Add.id,
                          eh.globalCall(Operator.Add.id, accuIdent, delim),
                          iterIdent),
                      iterIdent);
              return eh.fold("__iter__", target, "__result__", init, condition, step, accuIdent);
            });
    Env e = newEnv(macros(joinMacro));
    AstIssuesTuple astIss = e.compile("['hello', 'cel', 'friend'].join(',')");
    assertThat(astIss.hasIssues()).isFalse();
    Program prg = e.program(astIss.getAst(), evalOptions(OptExhaustiveEval));
    EvalResult out = prg.eval(noVars());
    assertThat(out.getVal().equal(stringOf("hello,cel,friend"))).isSameAs(True);
  }

  @Test
  void AstIsChecked() {
    Env e = newEnv();
    AstIssuesTuple astIss = e.compile("true");
    assertThat(astIss.hasIssues()).isFalse();
    assertThat(astIss.getAst()).extracting(Ast::isChecked).isEqualTo(true);
    CheckedExpr ce = astToCheckedExpr(astIss.getAst());
    Ast ast2 = checkedExprToAst(ce);
    assertThat(ast2).extracting(Ast::isChecked).isEqualTo(true);
    assertThat(astIss.getAst().getExpr()).isEqualTo(ast2.getExpr());
  }

  @Test
  void EvalOptions() {
    Env e = newEnv(declarations(Decls.newVar("k", Decls.String), Decls.newVar("v", Decls.Bool)));
    AstIssuesTuple astIss = e.compile("{k: true}[k] || v != false");

    Program prg = e.program(astIss.getAst(), evalOptions(OptExhaustiveEval));
    EvalResult outDetails = prg.eval(mapOf("k", "key", "v", true));
    assertThat(outDetails.getVal()).isSameAs(True);

    // Test to see whether 'v != false' was resolved to a value.
    // With short-circuiting it normally wouldn't be.
    EvalState s = outDetails.getEvalDetails().getState();
    Val lhsVal = s.value(astIss.getAst().getExpr().getCallExpr().getArgs(0).getId());
    assertThat(lhsVal).isSameAs(True);
    Val rhsVal = s.value(astIss.getAst().getExpr().getCallExpr().getArgs(1).getId());
    assertThat(rhsVal).isSameAs(True);
  }

  @Test
  void EvalRecover() {
    Env e =
        newEnv(
            declarations(
                Decls.newFunction(
                    "panic",
                    Decls.newOverload(
                        "panic", singletonList(Type.getDefaultInstance()), Decls.Bool))));
    ProgramOption funcs =
        functions(
            Overload.function(
                "panic",
                args -> {
                  throw new RuntimeException("watch me recover");
                }));
    // Test standard evaluation.
    AstIssuesTuple pAst = e.parse("panic()");
    Program prgm1 = e.program(pAst.getAst(), funcs);
    assertThatThrownBy(() -> prgm1.eval(emptyMap()))
        .isExactlyInstanceOf(RuntimeException.class)
        .hasMessage("internal error: watch me recover");
    // Test the factory-based evaluation.
    Program prgm2 = e.program(pAst.getAst(), funcs, evalOptions(OptTrackState));
    assertThatThrownBy(() -> prgm2.eval(emptyMap()))
        .isExactlyInstanceOf(RuntimeException.class)
        .hasMessage("internal error: watch me recover");
  }

  @Test
  void ResidualAst() {
    Env e = newEnv(declarations(Decls.newVar("x", Decls.Int), Decls.newVar("y", Decls.Int)));
    PartialActivation unkVars = e.getUnknownVars();
    AstIssuesTuple astIss = e.parse("x < 10 && (y == 0 || 'hello' != 'goodbye')");
    Program prg = e.program(astIss.getAst(), evalOptions(OptTrackState, OptPartialEval));
    EvalResult outDet = prg.eval(unkVars);
    assertThat(outDet.getVal()).matches(UnknownT::isUnknown);
    Ast residual = e.residualAst(astIss.getAst(), outDet.getEvalDetails());
    String expr = astToString(residual);
    assertThat(expr).isEqualTo("x < 10");
  }

  @Test
  void logicalUnknownProvenanceIsCompleteAndResidualStateRemainsPerExpression() {
    Env env =
        newEnv(
            declarations(
                Decls.newVar("a", Decls.Bool),
                Decls.newVar("b", Decls.Bool),
                Decls.newVar("c", Decls.Bool)));
    AstIssuesTuple compiled = env.compile("a && b && c");
    assertThat(compiled.hasIssues()).isFalse();
    Expr root = compiled.getAst().getExpr();
    Expr left = root.getCallExpr().getArgs(0);
    long aId = left.getCallExpr().getArgs(0).getId();
    long bId = left.getCallExpr().getArgs(1).getId();
    long cId = root.getCallExpr().getArgs(1).getId();
    PartialActivation unknowns =
        partialVars(
            emptyMap(), attributePattern("a"), attributePattern("b"), attributePattern("c"));

    for (Program program :
        asList(
            env.program(compiled.getAst(), evalOptions(OptTrackState, OptPartialEval)),
            env.program(
                compiled.getAst(),
                evalOptions(OptTrackState, OptPartialEval, OptDisableNativeEval)))) {
      EvalResult result = program.eval(unknowns);

      assertThat(result.getVal())
          .isInstanceOfSatisfying(
              UnknownT.class,
              unknown -> assertThat(unknown.expressionIds()).containsExactly(aId, bId, cId));
      assertThat(result.getEvalDetails().getState().value(root.getId())).isEqualTo(result.getVal());
      assertThat(result.getEvalDetails().getState().value(aId)).isEqualTo(UnknownT.unknownOf(aId));
      assertThat(result.getEvalDetails().getState().value(bId)).isEqualTo(UnknownT.unknownOf(bId));
      assertThat(result.getEvalDetails().getState().value(cId)).isEqualTo(UnknownT.unknownOf(cId));
      assertThat(astToString(env.residualAst(compiled.getAst(), result.getEvalDetails())))
          .isEqualTo("a && b && c");
    }
  }

  @Test
  void twoUnknownLogicalResidualsRetainBothOperands() {
    Env env = newEnv(declarations(Decls.newVar("a", Decls.Bool), Decls.newVar("b", Decls.Bool)));
    PartialActivation unknowns =
        partialVars(emptyMap(), attributePattern("a"), attributePattern("b"));

    for (String expression : asList("a && b", "a || b")) {
      AstIssuesTuple compiled = env.compile(expression);
      assertThat(compiled.hasIssues()).isFalse();
      Expr root = compiled.getAst().getExpr();
      long aId = root.getCallExpr().getArgs(0).getId();
      long bId = root.getCallExpr().getArgs(1).getId();

      for (Program program :
          asList(
              env.program(compiled.getAst(), evalOptions(OptTrackState, OptPartialEval)),
              env.program(
                  compiled.getAst(),
                  evalOptions(OptTrackState, OptPartialEval, OptDisableNativeEval)))) {
        EvalResult result = program.eval(unknowns);

        assertThat(result.getVal())
            .isInstanceOfSatisfying(
                UnknownT.class,
                unknown -> assertThat(unknown.expressionIds()).containsExactly(aId, bId));
        assertThat(result.getEvalDetails().getState().value(root.getId()))
            .isEqualTo(result.getVal());
        assertThat(astToString(env.residualAst(compiled.getAst(), result.getEvalDetails())))
            .isEqualTo(expression);
      }
    }
  }

  @Test
  void logicalAbsorbingBooleanDiscardsUnknownProvenance() {
    Env env = newEnv(declarations(Decls.newVar("a", Decls.Bool), Decls.newVar("b", Decls.Bool)));
    AstIssuesTuple compiled = env.compile("a && false && b");
    assertThat(compiled.hasIssues()).isFalse();
    PartialActivation unknowns =
        partialVars(emptyMap(), attributePattern("a"), attributePattern("b"));

    for (Program program :
        asList(
            env.program(compiled.getAst(), evalOptions(OptTrackState, OptPartialEval)),
            env.program(
                compiled.getAst(),
                evalOptions(OptTrackState, OptPartialEval, OptDisableNativeEval)))) {
      EvalResult result = program.eval(unknowns);
      assertThat(result.getVal()).isSameAs(False);
      assertThat(astToString(env.residualAst(compiled.getAst(), result.getEvalDetails())))
          .isEqualTo("false");
    }
  }

  @Test
  void ResidualAst_Complex() {
    Env e =
        newEnv(
            declarations(
                Decls.newVar("resource.name", Decls.String),
                Decls.newVar("request.time", Decls.Timestamp),
                Decls.newVar("request.auth.claims", Decls.newMapType(Decls.String, Decls.String))));
    PartialActivation unkVars =
        partialVars(
            mapOf(
                "resource.name",
                "bucket/my-bucket/objects/private",
                "request.auth.claims",
                mapOf("email_verified", "true")),
            attributePattern("request.auth.claims").qualString("email"));
    AstIssuesTuple astIss =
        e.compile(
            "resource.name.startsWith(\"bucket/my-bucket\") &&\n"
                + "\t\t bool(request.auth.claims.email_verified) == true &&\n"
                + "\t\t request.auth.claims.email == \"wiley@acme.co\"");
    assertThat(astIss.hasIssues()).isFalse();
    Program prg = e.program(astIss.getAst(), evalOptions(OptTrackState, OptPartialEval));
    EvalResult outDet = prg.eval(unkVars);
    assertThat(outDet.getVal()).isInstanceOf(UnknownT.class);
    Ast residual = e.residualAst(astIss.getAst(), outDet.getEvalDetails());
    String expr = astToString(residual);
    assertThat(expr).isEqualTo("request.auth.claims.email == \"wiley@acme.co\"");
  }

  @Test
  void EnvExtension() {
    Env e =
        newEnv(
            container("google.api.expr.v1alpha1"),
            types(Expr.getDefaultInstance()),
            declarations(
                Decls.newVar("expr", Decls.newObjectType("google.api.expr.v1alpha1.Expr"))));
    Env e2 =
        e.extend(
            customTypeAdapter(DefaultTypeAdapter.Instance),
            types(dev.cel.expr.conformance.proto3.TestAllTypes.getDefaultInstance()));
    assertThat(e).isNotEqualTo(e2);
    assertThat(e.getTypeAdapter()).isNotEqualTo(e2.getTypeAdapter());
    assertThat(e.getTypeProvider()).isNotEqualTo(e2.getTypeProvider());
    Env e3 = e2.extend();
    assertThat(e2.getTypeAdapter()).isEqualTo(e3.getTypeAdapter());
    assertThat(e2.getTypeProvider()).isEqualTo(e3.getTypeProvider());
  }

  @Test
  void EnvExtensionPreservesProtobufRepresentationBindings() {
    DynamicMessage dynamic = DynamicMessage.getDefaultInstance(TestAllTypes.getDescriptor());

    Env generated =
        newEnv(container("cel.expr.conformance"), types(TestAllTypes.getDefaultInstance()));
    Env generatedExtendedWithDynamic = generated.extend(types(dynamic));
    assertMessageLiteralRepresentation(generated, TestAllTypes.class);
    assertMessageLiteralRepresentation(generatedExtendedWithDynamic, DynamicMessage.class);

    Env dynamicEnv = newEnv(container("cel.expr.conformance"), types(dynamic));
    Env dynamicExtendedWithGenerated = dynamicEnv.extend(types(TestAllTypes.getDefaultInstance()));
    assertMessageLiteralRepresentation(dynamicEnv, DynamicMessage.class);
    assertMessageLiteralRepresentation(dynamicExtendedWithGenerated, TestAllTypes.class);
  }

  private static void assertMessageLiteralRepresentation(
      Env env, Class<? extends Message> representation) {
    AstIssuesTuple compiled = env.compile("proto3.TestAllTypes{single_int32: 42}");
    assertThat(compiled.hasIssues()).isFalse();

    Program nativeProgram = env.program(compiled.getAst());
    Program establishedProgram = env.program(compiled.getAst(), evalOptions(OptDisableNativeEval));
    assertThat(nativeProgram.eval(emptyMap()).getVal().value()).isInstanceOf(representation);
    assertThat(establishedProgram.eval(emptyMap()).getVal().value()).isInstanceOf(representation);
  }

  @Test
  void firstCheckFreezesEnvironmentConfiguration() {
    Env env = newCustomEnv();
    AstIssuesTuple parsed = env.parse("[1, 'two']");
    assertThat(parsed.hasIssues()).isFalse();

    AstIssuesTuple dynamicCheck = env.check(parsed.getAst());
    assertThat(dynamicCheck.hasIssues()).isFalse();
    assertThat(env.hasFeature(EnvOption.EnvFeature.FeatureDisableDynamicAggregateLiterals))
        .isFalse();

    assertThatThrownBy(
            () -> env.setFeature(EnvOption.EnvFeature.FeatureDisableDynamicAggregateLiterals))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage(
            "environment configuration is frozen after the first check; use extend() to configure"
                + " a new environment");
    assertThatThrownBy(() -> declarations(Decls.newVar("late", Decls.Int)).apply(env))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("environment configuration is frozen");
    assertThatThrownBy(() -> container("late.container").apply(env))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("environment configuration is frozen");
    assertThat(env.hasFeature(EnvOption.EnvFeature.FeatureDisableDynamicAggregateLiterals))
        .isFalse();

    Env extended = env.extend(homogeneousAggregateLiterals());
    assertThat(extended.hasFeature(EnvOption.EnvFeature.FeatureDisableDynamicAggregateLiterals))
        .isTrue();
    assertThat(extended.check(parsed.getAst()).hasIssues()).isTrue();
    assertThat(env.check(parsed.getAst()).hasIssues()).isFalse();
  }

  @Test
  void checkerInitializationFailureStillFreezesEnvironmentConfiguration() {
    Env env =
        newCustomEnv(
            declarations(Decls.newVar("duplicate", Decls.Int)),
            declarations(Decls.newVar("duplicate", Decls.String)));
    AstIssuesTuple parsed = env.parse("duplicate");
    assertThat(parsed.hasIssues()).isFalse();

    assertThat(env.check(parsed.getAst()).hasIssues()).isTrue();
    assertThatThrownBy(
            () -> env.setFeature(EnvOption.EnvFeature.FeatureDisableDynamicAggregateLiterals))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("environment configuration is frozen");
  }

  @Test
  void EnvExtensionPreservesDistinctEqualRegistries() {
    TypeRegistry adapter = newEmptyRegistry();
    TypeRegistry provider = newEmptyRegistry();
    assertThat(adapter).isEqualTo(provider).isNotSameAs(provider);

    Env extended = newEnv(customTypeAdapter(adapter), customTypeProvider(provider)).extend();

    assertThat(extended.getTypeAdapter()).isNotSameAs(adapter);
    assertThat(extended.getTypeProvider()).isNotSameAs(provider);
    assertThat(extended.getTypeAdapter()).isNotSameAs(extended.getTypeProvider());
  }

  @Test
  void EnvExtensionIsolation() {
    Env baseEnv =
        newEnv(
            container("cel.expr.conformance"),
            declarations(
                Decls.newVar("age", Decls.Int),
                Decls.newVar("gender", Decls.String),
                Decls.newVar("country", Decls.String)));
    Env env1 =
        baseEnv.extend(
            types(dev.cel.expr.conformance.proto2.TestAllTypes.getDefaultInstance()),
            declarations(Decls.newVar("name", Decls.String)));
    Env env2 =
        baseEnv.extend(
            types(dev.cel.expr.conformance.proto3.TestAllTypes.getDefaultInstance()),
            declarations(Decls.newVar("group", Decls.String)));
    AstIssuesTuple astIss =
        env2.compile("size(group) > 10 && !has(proto3.TestAllTypes{}.single_int32)");
    assertThat(astIss.hasIssues()).isFalse();
    astIss = env2.compile("size(name) > 10");
    assertThat(astIss.getIssues().err())
        .withFailMessage("env2 contains 'name', but should not")
        .isNotNull();
    astIss = env2.compile("!has(proto2.TestAllTypes{}.single_int32)");
    assertThat(astIss.hasIssues()).isTrue();

    astIss = env1.compile("size(name) > 10 && !has(proto2.TestAllTypes{}.single_int32)");
    assertThat(astIss.hasIssues()).isFalse();
    astIss = env1.compile("size(group) > 10");
    assertThat(astIss.hasIssues()).isTrue();
    astIss = env1.compile("!has(proto3.TestAllTypes{}.single_int32)");
    assertThat(astIss.hasIssues()).isTrue();
  }

  @SuppressWarnings("rawtypes")
  @Test
  void ParseAndCheckConcurrently() throws Exception {
    Env e =
        newEnv(
            container("google.api.expr.v1alpha1"),
            types(Expr.getDefaultInstance()),
            declarations(
                Decls.newVar("expr", Decls.newObjectType("google.api.expr.v1alpha1.Expr"))));

    Consumer<String> parseAndCheck =
        expr -> {
          AstIssuesTuple xIss = e.compile(expr);
          assertThat(xIss.hasIssues()).isFalse();
        };

    int concurrency = 10;
    ExecutorService executor = Executors.newFixedThreadPool(concurrency);
    try {
      CompletableFuture[] futures =
          IntStream.range(0, concurrency)
              .mapToObj(
                  i ->
                      CompletableFuture.runAsync(
                          () -> parseAndCheck.accept(String.format("expr.id + %d", i)), executor))
              .toArray(CompletableFuture[]::new);
      CompletableFuture.allOf(futures).get(30, TimeUnit.SECONDS);
    } finally {
      executor.shutdown();
      assertThat(executor.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
    }
  }

  @Test
  void CustomInterpreterDecorator() {
    AtomicReference<Interpretable> lastInstruction = new AtomicReference<>();
    InterpretableDecorator optimizeArith =
        i -> {
          lastInstruction.set(i);
          // Only optimize the instruction if it is a call.
          if (!(i instanceof InterpretableCall call)) {
            return i;
          }
          // Only optimize the math functions when they have constant arguments.
          switch (call.function()) {
            case "_+_":
            case "_-_":
            case "_*_":
            case "_/_":
              // These are all binary operators so they should have to arguments
              Interpretable[] args = call.args();
              // When the values are constant then the call can be evaluated with
              // an empty activation and the value returns as a constant.
              if (!(args[0] instanceof InterpretableConst)
                  || !(args[1] instanceof InterpretableConst)) {
                return i;
              }
              Val val = call.eval(emptyActivation());
              if (isError(val)) {
                throw new RuntimeException(val.toString());
              }
              return newConstValue(call.id(), val);
            default:
              return i;
          }
        };

    Env env = newEnv(declarations(Decls.newVar("foo", Decls.Int)));
    AstIssuesTuple astIss = env.compile("foo == -1 + 2 * 3 / 3");
    env.program(astIss.getAst(), evalOptions(OptPartialEval), customDecorator(optimizeArith));
    assertThat(lastInstruction.get()).isInstanceOf(InterpretableCall.class);
    InterpretableCall call = (InterpretableCall) lastInstruction.get();
    Interpretable[] args = call.args();
    Interpretable lhs = args[0];
    assertThat(lhs).isInstanceOf(InterpretableAttribute.class);
    InterpretableAttribute lastAttr = (InterpretableAttribute) lhs;
    NamespacedAttribute absAttr = (NamespacedAttribute) lastAttr.attr();
    String[] varNames = absAttr.candidateVariableNames();
    assertThat(varNames).containsExactly("foo");
    Interpretable rhs = args[1];
    assertThat(rhs).isInstanceOf(InterpretableConst.class);
    InterpretableConst lastConst = (InterpretableConst) rhs;
    // This is the last number produced by the optimization.
    assertThat(lastConst.value()).isSameAs(IntOne);
  }

  @Test
  void Cost() {
    Env e = newEnv();
    AstIssuesTuple astIss = e.compile("\"Hello, World!\"");
    assertThat(astIss.hasIssues()).isFalse();

    Cost wantedCost = Cost.None;

    // Test standard evaluation cost.
    Program prg = e.program(astIss.getAst());
    Cost c = estimateCost(prg);
    assertThat(c).isEqualTo(wantedCost);

    // Test the factory-based evaluation cost.
    prg = e.program(astIss.getAst(), evalOptions(OptExhaustiveEval));
    c = estimateCost(prg);
    assertThat(c).isEqualTo(wantedCost);
  }

  @Test
  void ResidualAst_AttributeQualifiers() {
    Env e =
        newEnv(
            declarations(
                Decls.newVar("x", Decls.newMapType(Decls.String, Decls.Dyn)),
                Decls.newVar("y", Decls.newListType(Decls.Int)),
                Decls.newVar("u", Decls.Int)));
    AstIssuesTuple astIss =
        e.parse(
            "x.abc == u && x[\"abc\"] == u && x[x.string] == u && y[0] == u && y[x.zero] == u && (true ? x : y).abc == u && (false ? y : x).abc == u");
    Program prg = e.program(astIss.getAst(), evalOptions(OptTrackState, OptPartialEval));
    PartialActivation vars =
        partialVars(
            mapOf(
                "x",
                    mapOf(
                        "zero", 0,
                        "abc", 123,
                        "string", "abc"),
                "y", singletonList(123)),
            attributePattern("u"));
    EvalResult outDet = prg.eval(vars);
    assertThat(outDet.getVal()).matches(UnknownT::isUnknown);
    Ast residual = e.residualAst(astIss.getAst(), outDet.getEvalDetails());
    String expr = astToString(residual);
    assertThat(expr)
        .isEqualTo(
            "123 == u && 123 == u && 123 == u && 123 == u && 123 == u && 123 == u && 123 == u");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "true && u",
        "u || false",
        "(i == 1 && u) || i == 2",
        // An operand that fails, or that is not a bool, can still decide the result.
        "1 / 0 == 1 && u",
        "u && 1 / 0 == 1",
        "xs[7] == 1 || u",
        "u || xs[7] == 1",
        "dyn(5) || u",
        "u && dyn(5)",
        "(1 / 0 == 1 || u) && u",
        // Global calls with a known and an unknown argument
        "size([i, n]) == 2 && u",
        "string(i + n) == '2'",
        "timestamp(i + n) == timestamp(2)",
        "size(string(n) + 'x') == size(s)",
        "s.startsWith(string(n))",
        // Macros
        "xs.exists(x, x == n)",
        "xs.map(x, [x].map(y, y + n)) == [[2]]",
        "{'a': xs}.exists(k, {'a': u}[k])",
        "(xs + [1 + 1]).filter(x, u) == [1, 2]",
        "[1, 2].exists(x, x == n && i == 1) && u",
        "u && xs.map(x, x + n) == [1 + 1]",
        "[n, n].all(x, x == i) || u",
        "xs.exists(x, [x, i, n].size() == 3 && has({'a': n}.a)) && u",
        // New literals next to operands that were not evaluated
        "['a' + s, 'b', [u ? i : 7]].size() == 3 && u",
        "size([s + 'a', [i, i + 1], {'a': i + 1}, u ? i : n]) == 4"
      })
  void residualHasTheSameResultAsTheOriginal(String expression) {
    Env env =
        newEnv(
            declarations(
                Decls.newVar("u", Decls.Bool),
                Decls.newVar("n", Decls.Dyn),
                Decls.newVar("i", Decls.Int),
                Decls.newVar("s", Decls.String),
                Decls.newVar("xs", Decls.newListType(Decls.Int))));
    Map<String, Object> known = Map.of("i", 1L, "s", "1x", "xs", List.of(1L));
    Ast ast = env.compile(expression).getAst();
    EvalResult partial =
        env.program(ast, evalOptions(OptPartialEval, OptTrackState))
            .eval(partialVars(known, attributePattern("u"), attributePattern("n")));
    assertThat(partial.getVal()).isInstanceOf(UnknownT.class);

    Ast residual = env.residualAst(ast, partial.getEvalDetails());

    for (boolean u : new boolean[] {true, false}) {
      Map<String, Object> all = new HashMap<>(known);
      all.put("u", u);
      all.put("n", 1L);
      Val expected = env.program(ast).eval(all).getVal();
      Val actual = env.program(residual).eval(all).getVal();
      assertThat(isError(actual))
          .as("%s, u=%s", residual.getExpr(), u)
          .isEqualTo(isError(expected));
      if (!isError(expected)) {
        assertThat(actual).as("%s, u=%s", residual.getExpr(), u).isEqualTo(expected);
      }
    }
  }

  @Test
  void residualAst_Modified() {
    Env e =
        newEnv(
            declarations(
                Decls.newVar("x", Decls.newMapType(Decls.String, Decls.Int)),
                Decls.newVar("y", Decls.Int)));
    AstIssuesTuple astIss = e.parse("x == y");
    Program prg = e.program(astIss.getAst(), evalOptions(OptTrackState, OptPartialEval));
    for (int x = 123; x < 456; x++) {
      PartialActivation vars = partialVars(mapOf("x", x), attributePattern("y"));
      EvalResult outDet = prg.eval(vars);
      assertThat(outDet.getVal()).matches(UnknownT::isUnknown);
      Ast residual = e.residualAst(astIss.getAst(), outDet.getEvalDetails());
      String orig = astToString(astIss.getAst());
      assertThat(orig).isEqualTo("x == y");
      String expr = astToString(residual);
      String want = String.format("%d == y", x);
      assertThat(expr).isEqualTo(want);
    }
  }

  //  @SuppressWarnings("rawtypes")
  //  static void Example() {
  //    // Create the CEL environment with declarations for the input attributes and
  //    // the desired extension functions. In many cases the desired functionality will
  //    // be present in a built-in function.
  //    EnvOption decls =
  //        declarations(
  //            // Identifiers used within this expression.
  //            Decls.newVar("i", Decls.String),
  //            Decls.newVar("you", Decls.String),
  //            // Function to generate a greeting from one person to another.
  //            //    i.greet(you)
  //            Decls.newFunction(
  //                "greet",
  //                Decls.newInstanceOverload(
  //                    "string_greet_string", asList(Decls.String, Decls.String), Decls.String)));
  //    Env e = newEnv(decls);
  //
  //    // Compile the expression.
  //    AstIssuesTuple astIss = e.compile("i.greet(you)");
  //    assertThat(astIss.hasIssues()).isFalse();
  //
  //    // Create the program.
  //    ProgramOption funcs =
  //        functions(
  //            Overload.binary(
  //                "string_greet_string",
  //                (lhs, rhs) ->
  //                    stringOf(String.format("Hello %s! Nice to meet you, I'm %s.\n", rhs,
  // lhs))));
  //    Program prg = e.program(astIss.getAst(), funcs);
  //
  //    // Evaluate the program against some inputs. Note: the details return is not used.
  //    EvalResult out =
  //        prg.eval(
  //            mapOf(
  //                // Native values are converted to CEL values under the covers.
  //                "i",
  //                "CEL",
  //                // Values may also be lazily supplied.
  //                "you",
  //                (Supplier) () -> stringOf("world")));
  //
  //    System.out.println(out);
  //    // Output:Hello world! Nice to meet you, I'm CEL.
  //  }

  //  // ExampleGlobalOverload demonstrates how to define global overload function.
  //  @SuppressWarnings("rawtypes")
  //  static void Example_globalOverload() {
  //    // Create the CEL environment with declarations for the input attributes and
  //    // the desired extension functions. In many cases the desired functionality will
  //    // be present in a built-in function.
  //    EnvOption decls =
  //        declarations(
  //            // Identifiers used within this expression.
  //            Decls.newVar("i", Decls.String),
  //            Decls.newVar("you", Decls.String),
  //            // Function to generate shake_hands between two people.
  //            //    shake_hands(i,you)
  //            Decls.newFunction(
  //                "shake_hands",
  //                Decls.newOverload(
  //                    "shake_hands_string_string",
  //                    asList(Decls.String, Decls.String),
  //                    Decls.String)));
  //    Env e = newEnv(decls);
  //
  //    // Compile the expression.
  //    AstIssuesTuple astIss = e.compile("shake_hands(i,you)");
  //    assertThat(astIss.hasIssues()).isFalse();
  //
  //    // Create the program.
  //    ProgramOption funcs =
  //        functions(
  //            Overload.binary(
  //                "shake_hands_string_string",
  //                (lhs, rhs) -> {
  //                  if (!(lhs instanceof StringT)) {
  //                    return valOrErr(lhs, "unexpected type '%s' passed to shake_hands",
  // lhs.type());
  //                  }
  //                  if (!(rhs instanceof StringT)) {
  //                    return valOrErr(rhs, "unexpected type '%s' passed to shake_hands",
  // rhs.type());
  //                  }
  //                  StringT s1 = (StringT) lhs;
  //                  StringT s2 = (StringT) rhs;
  //                  return stringOf(String.format("%s and %s are shaking hands.\n", s1, s2));
  //                }));
  //    Program prg = e.program(astIss.getAst(), funcs);
  //
  //    // Evaluate the program against some inputs. Note: the details return is not used.
  //    EvalResult out = prg.eval(mapOf("i", "CEL", "you", (Supplier) () -> stringOf("world")));
  //
  //    System.out.println(out);
  //    // Output:CEL and world are shaking hands.
  //  }
}
