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
package org.projectnessie.cel.interpreter;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.projectnessie.cel.CEL.astToCheckedExpr;
import static org.projectnessie.cel.Env.newEnv;
import static org.projectnessie.cel.EnvOption.declarations;
import static org.projectnessie.cel.EvalOption.OptDisableNativeEval;
import static org.projectnessie.cel.EvalOption.OptExhaustiveEval;
import static org.projectnessie.cel.EvalOption.OptPartialEval;
import static org.projectnessie.cel.EvalOption.OptTrackState;
import static org.projectnessie.cel.ProgramOption.evalOptions;
import static org.projectnessie.cel.ProgramOption.regexEngine;
import static org.projectnessie.cel.checker.Decls.Bool;
import static org.projectnessie.cel.checker.Decls.Dyn;
import static org.projectnessie.cel.checker.Decls.String;
import static org.projectnessie.cel.checker.Decls.newVar;
import static org.projectnessie.cel.common.containers.Container.defaultContainer;
import static org.projectnessie.cel.common.types.BoolT.False;
import static org.projectnessie.cel.common.types.BoolT.True;
import static org.projectnessie.cel.common.types.Err.newErr;
import static org.projectnessie.cel.common.types.Overloads.MatchesString;
import static org.projectnessie.cel.common.types.UnknownT.isUnknown;
import static org.projectnessie.cel.common.types.UnknownT.unknownOf;
import static org.projectnessie.cel.interpreter.Activation.newActivation;
import static org.projectnessie.cel.interpreter.Activation.newPartialActivation;
import static org.projectnessie.cel.interpreter.AttributeFactory.newAttributeFactory;
import static org.projectnessie.cel.interpreter.AttributePattern.newAttributePattern;
import static org.projectnessie.cel.interpreter.Dispatcher.extendDispatcher;
import static org.projectnessie.cel.interpreter.Dispatcher.newDispatcher;
import static org.projectnessie.cel.interpreter.Interpreter.newInterpreter;
import static org.projectnessie.cel.interpreter.functions.Overload.standardOverloads;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.projectnessie.cel.Ast;
import org.projectnessie.cel.Env;
import org.projectnessie.cel.Program;
import org.projectnessie.cel.RegexEngine;
import org.projectnessie.cel.common.types.Err;
import org.projectnessie.cel.common.types.Overloads;
import org.projectnessie.cel.common.types.StringT;
import org.projectnessie.cel.common.types.ref.TypeAdapter;
import org.projectnessie.cel.common.types.ref.Val;
import org.projectnessie.cel.interpreter.functions.Overload;

class NativeConstantRegexTest {
  private final Env env =
      newEnv(
          declarations(
              newVar("input", String),
              newVar("pattern", String),
              newVar("guard", Bool),
              newVar("dynInput", Dyn)));

  @Test
  void plansOnlyExactStandardLiteralPattern() {
    Interpretable nativePlan = plan("input.matches('a.*')", true);
    Interpretable establishedPlan = plan("input.matches('a.*')", false);
    Interpretable dynamicPlan = plan("input.matches(pattern)", true);
    Interpretable decoratedPlan = plan("input.matches('a.*')", true, node -> node);

    assertThat(root(nativePlan)).isExactlyInstanceOf(NativeConstantRegex.class);
    assertThat(root(establishedPlan)).isExactlyInstanceOf(EvalRegex.class);
    assertThat(root(dynamicPlan)).isExactlyInstanceOf(EvalRegex.class);
    assertThat(root(decoratedPlan)).isExactlyInstanceOf(EvalRegex.class);
    assertThat(Coster.Cost.estimateCost(nativePlan))
        .isEqualTo(Coster.Cost.estimateCost(establishedPlan));

    Overload replacement = Overload.binary(MatchesString, (left, right) -> False);
    Interpretable replaced = planWithReplacement("input.matches('a.*')", replacement);
    assertThat(root(replaced)).isExactlyInstanceOf(EvalBinary.class);
    assertThat(replaced.eval(newActivation(Map.of("input", "abc"))).booleanValue()).isFalse();
  }

  @Test
  void establishedPlanningCompilesConstantPatternsOnce() {
    for (RegexEngine engine : RegexEngine.values()) {
      Interpretable constant = plan("input.matches('[')", false, engine);
      Interpretable dynamic = plan("input.matches(pattern)", false, engine);
      Activation constantInput = newActivation(Map.of("input", "abc"));
      Activation dynamicInput = newActivation(Map.of("input", "abc", "pattern", "["));

      assertThat(root(constant)).isExactlyInstanceOf(EvalRegex.class);
      // The invalid constant pattern is compiled once while planning, so every evaluation reports
      // the same deferred error; a dynamic pattern is compiled on each evaluation.
      Val first = constant.eval(constantInput);
      assertThat(first).isInstanceOf(Err.class);
      assertThat(constant.eval(constantInput)).isSameAs(first);
      Val dynamicFirst = dynamic.eval(dynamicInput);
      assertThat(dynamicFirst).isInstanceOf(Err.class).hasToString(first.toString());
      assertThat(dynamic.eval(dynamicInput)).isNotSameAs(dynamicFirst);
    }
  }

  @Test
  void validPatternsMatchEstablishedEvaluationForBothEngines() {
    for (String expression :
        List.of(
            "input.matches('a.*')",
            "input.matches('^a$')",
            "input.matches('z')",
            "input.matches('')")) {
      for (String input : List.of("", "a", "abc", "zzz")) {
        for (RegexEngine engine : RegexEngine.values()) {
          assertEquivalent(expression, Map.of("input", input), engine);
        }
      }
    }
  }

  @Test
  void invalidPatternFailureRetainsReachabilityAndLeftPrecedenceForBothEngines() {
    for (RegexEngine engine : RegexEngine.values()) {
      assertEquivalent("false && input.matches('[')", Map.of("input", "abc"), engine);
      assertEquivalent("true ? true : input.matches('[')", Map.of("input", "abc"), engine);

      Val reached = assertEquivalent("input.matches('[')", Map.of("input", "abc"), engine);
      assertThat(reached).isInstanceOf(Err.class);

      Val leftError = newErr("left failed");
      Val leftUnknown = unknownOf(71L);
      assertThat(assertEquivalent("input.matches('[')", Map.of("input", leftError), engine))
          .isSameAs(leftError);
      assertThat(assertEquivalent("input.matches('[')", Map.of("input", leftUnknown), engine))
          .isSameAs(leftUnknown);
    }
  }

  @Test
  void javaCompatibilityDefaultAndRe2DialectAreExplicit() {
    String expression = "input.matches('a(?=b)')";
    Map<String, String> variables = Map.of("input", "ab");

    assertThat(plan(expression, true).eval(newActivation(variables)).booleanValue()).isTrue();
    assertThat(
            plan(expression, true, RegexEngine.JAVA).eval(newActivation(variables)).booleanValue())
        .isTrue();
    assertThat(plan(expression, true, RegexEngine.RE2).eval(newActivation(variables)))
        .isInstanceOf(Err.class);
    assertThat(plan(expression, false, RegexEngine.RE2).eval(newActivation(variables)))
        .isInstanceOf(Err.class);

    Val dynamic =
        plan("input.matches(pattern)", true, RegexEngine.RE2)
            .eval(newActivation(Map.of("input", "ab", "pattern", "a(?=b)")));
    assertThat(dynamic).isInstanceOf(Err.class);
  }

  @Test
  void directEvalOfTheNativeNodeUsesTheSelectedEngine() {
    for (RegexEngine engine : RegexEngine.values()) {
      Interpretable node = root(plan("input.matches('a(?=b)')", true, engine));
      assertThat(node).isExactlyInstanceOf(NativeConstantRegex.class);
      Val direct = node.eval(newActivation(Map.of("input", "ab")));
      if (engine == RegexEngine.RE2) {
        assertThat(direct).isInstanceOf(Err.class);
      } else {
        assertThat(direct).isSameAs(True);
      }

      Val leftError = newErr("left failed");
      assertThat(node.eval(newActivation(Map.of("input", leftError)))).isSameAs(leftError);
    }
  }

  @Test
  void constantPatternWithNonNativeLeftOperandUsesTheSelectedEngine() {
    String expression = "dynInput.matches('a(?=b)')";
    assertThat(root(plan(expression, true, RegexEngine.RE2))).isExactlyInstanceOf(EvalRegex.class);
    Map<String, Object> variables = Map.of("dynInput", "ab");
    assertThat(plan(expression, true, RegexEngine.RE2).eval(newActivation(variables)))
        .isInstanceOf(Err.class);
    assertThat(plan(expression, true, RegexEngine.JAVA).eval(newActivation(variables)))
        .isSameAs(True);
  }

  @Test
  void globalFunctionUsesTheSelectedEngine() {
    Map<String, Object> variables = Map.of("input", "ab", "dynInput", "ab", "pattern", "a(?=b)");
    for (boolean nativeEnabled : List.of(true, false)) {
      for (String expression :
          List.of(
              "matches(input, 'a(?=b)')",
              "matches(dynInput, 'a(?=b)')",
              "matches(input, pattern)",
              "matches('ab', 'a(?=b)')")) {
        assertThat(plan(expression, nativeEnabled, RegexEngine.JAVA).eval(newActivation(variables)))
            .as(expression)
            .isSameAs(True);
        assertThat(plan(expression, nativeEnabled, RegexEngine.RE2).eval(newActivation(variables)))
            .as(expression)
            .isInstanceOf(Err.class);
      }
    }
    assertThat(root(plan("matches(input, 'a(?=b)')", true, RegexEngine.RE2)))
        .isExactlyInstanceOf(NativeConstantRegex.class);
  }

  @Test
  void dialectDifferencesBeyondLookAroundAreEngineSpecific() {
    // Backreferences are Java-only; RE2 rejects the pattern.
    for (boolean nativeEnabled : List.of(true, false)) {
      assertThat(
              plan("input.matches('(a)\\\\1')", nativeEnabled, RegexEngine.JAVA)
                  .eval(newActivation(Map.of("input", "aa"))))
          .isSameAs(True);
      assertThat(
              plan("input.matches('(a)\\\\1')", nativeEnabled, RegexEngine.RE2)
                  .eval(newActivation(Map.of("input", "aa"))))
          .isInstanceOf(Err.class);
    }
    // Java's '$' also matches before a final line terminator; RE2's matches only at the end.
    Map<String, String> trailingNewline = Map.of("input", "a\n");
    for (RegexEngine engine : RegexEngine.values()) {
      Val result = assertEquivalent("input.matches('a$')", trailingNewline, engine);
      assertThat(result).isSameAs(engine == RegexEngine.JAVA ? True : False);
    }
  }

  @Test
  void functionLevelReplacementOfMatchesAppliesToUncheckedPlanning() {
    var parsed = env.parse("input.matches('a.*')");
    assertThat(parsed.hasIssues()).as(parsed.getIssues().toString()).isFalse();
    Dispatcher standards = newDispatcher();
    standards.add(standardOverloads());
    Dispatcher dispatcher = extendDispatcher(standards);
    dispatcher.add(Overload.binary(Overloads.Matches, (left, right) -> False));

    for (RegexEngine engine : RegexEngine.values()) {
      Interpretable plan =
          interpreter(dispatcher, true, engine)
              .newUncheckedInterpretable(parsed.getAst().getExpr());
      assertThat(root(plan)).isNotInstanceOf(NativeConstantRegex.class);
      assertThat(plan.eval(newActivation(Map.of("input", "abc")))).isSameAs(False);
    }
  }

  @Test
  void uncheckedPlanningUsesSelectedEngine() {
    var parsed = env.parse("input.matches('a(?=b)')");
    assertThat(parsed.hasIssues()).as(parsed.getIssues().toString()).isFalse();
    Dispatcher dispatcher = newDispatcher();
    dispatcher.add(standardOverloads());

    Val result =
        interpreter(dispatcher, false, RegexEngine.RE2)
            .newUncheckedInterpretable(parsed.getAst().getExpr())
            .eval(newActivation(Map.of("input", "ab")));

    assertThat(result).isInstanceOf(Err.class);
  }

  @Test
  void statefulProgramsRetainSelectedEngine() {
    Ast ast = compile("input.matches('a(?=b)')");

    Program tracked = env.program(ast, regexEngine(RegexEngine.RE2), evalOptions(OptTrackState));
    Program exhaustive =
        env.program(ast, regexEngine(RegexEngine.RE2), evalOptions(OptExhaustiveEval));

    assertThat(tracked.eval(Map.of("input", "ab")).getVal()).isInstanceOf(Err.class);
    assertThat(exhaustive.eval(Map.of("input", "ab")).getVal()).isInstanceOf(Err.class);
  }

  @Test
  void exceptionalNativeStringValuesUseEstablishedContinuation() {
    Val result = assertEquivalent("input.matches('a')", Map.of("input", StringT.stringOf(null)));

    assertThat(result).isInstanceOf(Err.class);
  }

  @Test
  void evaluatesInputOnce() {
    Interpretable plan = plan("input.matches('a.*')", true);
    AtomicInteger resolutions = new AtomicInteger();

    Val result =
        plan.eval(
            newActivation(
                (Function<String, Object>)
                    name -> {
                      assertThat(name).isEqualTo("input");
                      resolutions.incrementAndGet();
                      return "abc";
                    }));

    assertThat(result.booleanValue()).isTrue();
    assertThat(resolutions).hasValue(1);
  }

  @Test
  void partialEvaluationPreservesUnknown() {
    Ast ast = compile("input.matches('a.*')");
    Program nativeProgram = env.program(ast, evalOptions(OptPartialEval));
    Program establishedProgram =
        env.program(ast, evalOptions(OptPartialEval, OptDisableNativeEval));
    Activation partial = newPartialActivation(Map.of("input", "abc"), newAttributePattern("input"));

    Val nativeValue = nativeProgram.eval(partial).getVal();
    Val establishedValue = establishedProgram.eval(partial).getVal();
    assertThat(nativeValue).matches(value -> isUnknown(value));
    assertEquivalent(nativeValue, establishedValue, "partial");
  }

  @Test
  void oneProgramSupportsConcurrentEvaluation() throws Exception {
    Interpretable plan = plan("input.matches('value-[0-9]+')", true, RegexEngine.RE2);
    ExecutorService executor = Executors.newFixedThreadPool(4);
    try {
      List<Future<Boolean>> results = new ArrayList<>();
      for (int i = 0; i < 200; i++) {
        String input = "value-" + i;
        results.add(
            executor.submit(() -> plan.eval(newActivation(Map.of("input", input))).booleanValue()));
      }
      for (Future<Boolean> result : results) {
        assertThat(result.get(5, SECONDS)).isTrue();
      }
    } finally {
      executor.shutdownNow();
      assertThat(executor.awaitTermination(5, SECONDS)).isTrue();
    }
  }

  @Test
  void re2HandlesNestedQuantifiersWithoutBacktracking() {
    Interpretable plan = plan("input.matches('^(a+)+$')", true, RegexEngine.RE2);
    String input = "a".repeat(20_000) + "!";

    Val result =
        assertTimeout(
            Duration.ofSeconds(3), () -> plan.eval(newActivation(Map.of("input", input))));

    assertThat(result.booleanValue()).isFalse();
  }

  @Test
  void javaMatchThatExceedsTheStackIsAnError() {
    // The Java engine recurses for each repetition of a group with alternatives.
    String pattern = "^([a-z]|-)+$";
    Map<String, Object> variables =
        Map.of("input", "a".repeat(200_000), "pattern", pattern, "guard", true);
    for (String match : List.of("input.matches('" + pattern + "')", "input.matches(pattern)")) {
      assertThat(assertEquivalent(match, variables))
          .as(match)
          .isInstanceOf(Err.class)
          .asString()
          .contains("stack");
      assertThat(assertEquivalent(match + " || guard", variables)).as(match).isEqualTo(True);
      assertThat(assertEquivalent(match, variables, RegexEngine.RE2)).as(match).isEqualTo(True);
    }
    assertThat(StringT.stringOf("a".repeat(200_000)).match(StringT.stringOf(pattern)))
        .isInstanceOf(Err.class);
  }

  private Val assertEquivalent(String expression, Object variables) {
    return assertEquivalent(expression, variables, RegexEngine.JAVA);
  }

  private Val assertEquivalent(String expression, Object variables, RegexEngine regexEngine) {
    Val nativeValue = plan(expression, true, regexEngine).eval(newActivation(variables));
    Val establishedValue = plan(expression, false, regexEngine).eval(newActivation(variables));
    assertEquivalent(nativeValue, establishedValue, expression);
    return nativeValue;
  }

  private static void assertEquivalent(Val nativeValue, Val establishedValue, String description) {
    assertThat(nativeValue.getClass()).as(description).isEqualTo(establishedValue.getClass());
    assertThat(nativeValue.toString()).as(description).isEqualTo(establishedValue.toString());
    assertThat(nativeValue.value()).as(description).isEqualTo(establishedValue.value());
  }

  private Ast compile(String expression) {
    var compiled = env.compile(expression);
    assertThat(compiled.hasIssues()).as(compiled.getIssues().toString()).isFalse();
    return compiled.getAst();
  }

  private Interpretable plan(
      String expression, boolean nativeEnabled, InterpretableDecorator... decorators) {
    return plan(expression, nativeEnabled, RegexEngine.JAVA, decorators);
  }

  private Interpretable plan(String expression, boolean nativeEnabled, RegexEngine regexEngine) {
    return plan(expression, nativeEnabled, regexEngine, new InterpretableDecorator[0]);
  }

  private Interpretable plan(
      String expression,
      boolean nativeEnabled,
      RegexEngine regexEngine,
      InterpretableDecorator... decorators) {
    Ast ast = compile(expression);
    Dispatcher dispatcher = newDispatcher();
    dispatcher.add(standardOverloads());
    return interpreter(dispatcher, nativeEnabled, regexEngine)
        .newInterpretable(astToCheckedExpr(ast), decorators);
  }

  private Interpretable planWithReplacement(String expression, Overload replacement) {
    Ast ast = compile(expression);
    Dispatcher standards = newDispatcher();
    standards.add(standardOverloads());
    Dispatcher dispatcher = extendDispatcher(standards);
    dispatcher.add(replacement);
    return interpreter(dispatcher, true, RegexEngine.RE2).newInterpretable(astToCheckedExpr(ast));
  }

  private Interpreter interpreter(Dispatcher dispatcher, boolean nativeEnabled) {
    return interpreter(dispatcher, nativeEnabled, RegexEngine.JAVA);
  }

  private Interpreter interpreter(
      Dispatcher dispatcher, boolean nativeEnabled, RegexEngine regexEngine) {
    TypeAdapter adapter = env.getTypeAdapter();
    AttributeFactory attributes =
        newAttributeFactory(defaultContainer, adapter, env.getTypeProvider());
    return newInterpreter(
        dispatcher,
        defaultContainer,
        env.getTypeProvider(),
        adapter,
        attributes,
        nativeEnabled,
        regexEngine);
  }

  private static Interpretable root(Interpretable plan) {
    return plan instanceof NativeIsland island ? island.root() : plan;
  }
}
