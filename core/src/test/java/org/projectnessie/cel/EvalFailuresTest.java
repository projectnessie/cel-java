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
import static org.projectnessie.cel.common.types.BoolT.True;

import dev.cel.expr.conformance.proto3.TestAllTypes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.projectnessie.cel.checker.Decls;
import org.projectnessie.cel.common.types.Err;
import org.projectnessie.cel.common.types.UnknownT;
import org.projectnessie.cel.common.types.ref.Val;
import org.projectnessie.cel.extension.OptionalLib;
import org.projectnessie.cel.interpreter.Activation;
import org.projectnessie.cel.interpreter.AttributePattern;
import org.projectnessie.cel.interpreter.functions.Overload;

/** A failure is a CEL error in all modes, and {@code ||} and {@code &&} can absorb it. */
class EvalFailuresTest {

  private static final Env ENV =
      Env.newEnv(
          OptionalLib.optionals(),
          EnvOption.types(TestAllTypes.getDefaultInstance()),
          EnvOption.declarations(
              Decls.newVar("b", Decls.Bool),
              Decls.newVar("i", Decls.Int),
              Decls.newVar("full", Decls.Bool),
              Decls.newVar("unbound", message()),
              Decls.newVar("isNull", message()),
              Decls.newVar("m", message()),
              Decls.newVar("messages", Decls.newListType(message())),
              Decls.newVar("unknown", message()),
              Decls.newVar("error", message()),
              Decls.newVar("unsupported", Decls.newMapType(Decls.String, Decls.Dyn)),
              Decls.newVar("t", Decls.newTypeType(Decls.Int)),
              Decls.newVar("types", Decls.newListType(Decls.newTypeType(Decls.Int))),
              Decls.newFunction(
                  "fail",
                  Decls.newOverload(
                      "fail_int", List.of(Decls.Int), Decls.newMapType(Decls.String, Decls.Int)))));

  private static final List<ProgramOption[]> MODES =
      List.of(
          options(),
          options(EvalOption.OptOptimize),
          options(EvalOption.OptTrackState),
          options(EvalOption.OptExhaustiveEval),
          options(EvalOption.OptPartialEval));

  @ParameterizedTest
  @ValueSource(
      strings = {
        "has(unbound.single_string)",
        "has(isNull.single_string)",
        "has(messages[3].single_string)",
        "has(m.single_any.single_string)"
      })
  void presenceTest(String expression) {
    assertThat(evalInAllModes(expression)).allMatch(Err::isError);
    assertThat(evalInAllModes(expression + " || true")).allMatch(val -> val == True);
    assertThat(evalInAllModes("false || " + expression)).allMatch(Err::isError);
    assertThat(evalInAllModes("[1].all(x, " + expression + " || x == 1)"))
        .allMatch(val -> val == True);
  }

  @Test
  void presenceTestOfUnknown() {
    for (String expression :
        List.of(
            "has(m.single_string)",
            "has(messages[0].single_string)",
            "has(m.standalone_message.bb)")) {
      Program program =
          ENV.program(compile(expression), ProgramOption.evalOptions(EvalOption.OptPartialEval));
      Val result =
          program
              .eval(
                  Activation.newPartialActivation(
                      variables(),
                      AttributePattern.newAttributePattern("m"),
                      AttributePattern.newAttributePattern("messages")))
              .getVal();
      assertThat(result).describedAs(expression).matches(UnknownT::isUnknown);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "(b ? 1 : 1 / i) == 1",
        "(!b ? 1 / i : 1) == 1",
        "true || (b ? 1 : 1 / i) == 1",
        "(m.repeated_int32.size() > 0 ? m.repeated_int32[0] : 7) == 7",
        "(b ? m.single_int32 : unbound.single_int32) == 0",
        "(1 / i > 0 ? 1 : 2) == 1 || true"
      })
  void failureInTheOtherBranch(String expression) {
    assertThat(evalInAllModes(expression)).allMatch(val -> val == True);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "!b ? 1 : 1 / i",
        "b ? 1 / i : 1",
        "b ? m.repeated_int32[0] : 7",
        "1 / i > 0 ? 1 : 2",
        "1 / i > 0 ? 1 / i : 1 / i"
      })
  void failureInTheSelectedBranch(String expression) {
    assertThat(evalInAllModes(expression)).allMatch(Err::isError);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = ';',
      value = {
        "full; disk 95% full",
        "full || i == 1; disk 95% full",
        "fail(i).a == 1; discount 50% off",
        "fail(i).a == 1 || i == 1; discount 50% off"
      })
  void percentInExceptionMessage(String expression, String message) {
    assertThat(evalInAllModes(expression))
        .allMatch(Err::isError)
        .allSatisfy(val -> assertThat(val.toString()).contains(message));
    assertThat(evalInAllModes(expression + " || i == 0")).allMatch(val -> val == True);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        // Variables that have a type as their value.
        "t == int && int == t",
        "types == [int, string]",
        "types.exists(x, x == type('a')) && !types.exists(x, x == bool)",
        "[int, string].map(x, x) == [int, string]",
        "[int, string].filter(x, x == t) == [int]",
        "[int, string].all(x, [x].all(y, x == y))",
        "[type(i)].map(x, x)[0] == int",
        // A loop variable can have the name of a type.
        "[string].map(int, int) == [string]",
        "[string].all(int, int == string)",
        "[int].map(int, int) == [int]",
        "[int].all(x, [string].all(int, int != x))"
      })
  void variablesWithTypes(String expression) {
    assertThat(evalInAllModes(expression)).describedAs(expression).allMatch(val -> val == True);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "unknown.single_string",
        "unknown.single_int64 == 1",
        "unknown.repeated_int64",
        "unknown.standalone_message.bb",
        "has(unknown.single_string)"
      })
  void fieldOfUnknown(String expression) {
    assertThat(evalInAllModes(expression)).allMatch(val -> val.equals(UnknownT.unknownOf(77)));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = ';',
      value = {
        "error.single_string; not available",
        "error.repeated_int64; not available",
        // An optional does not contain an error.
        "unsupported[?'a']; unsupported conversion from 'class java.lang.Object' to value",
        "unsupported.?a.hasValue(); unsupported conversion from 'class java.lang.Object' to value",
        // A large index is not an int.
        "[1, 2][dyn(1e300)]; index '1.0E300' out of range in list of size '2'",
        "[1, 2][dyn(-1e300)]; index '-1.0E300' out of range in list of size '2'",
        "[1, 2][dyn(double('Infinity'))]; index 'Infinity' out of range in list of size '2'",
        "[1, 2][dyn(2.0)]; index '2.0' out of range in list of size '2'",
        "[1, 2][dyn(1.5)]; invalid_argument",
        "[1, 2][dyn(double('NaN'))]; invalid_argument",
        "[1, 2][dyn(18446744073709551615u)]; index '18446744073709551615' out of range"
      })
  void errorOfAccess(String expression, String message) {
    assertThat(evalInAllModes(expression))
        .allMatch(Err::isError)
        .allSatisfy(val -> assertThat(val.toString()).contains(message));
  }

  private static List<Val> evalInAllModes(String expression) {
    List<Val> results = new ArrayList<>();
    for (ProgramOption[] options : MODES) {
      results.add(ENV.program(compile(expression), options).eval(variables()).getVal());
    }
    return results;
  }

  private static Map<String, Object> variables() {
    Map<String, Object> variables = new HashMap<>();
    variables.put("b", true);
    variables.put("i", 0L);
    variables.put("isNull", null);
    variables.put("m", TestAllTypes.getDefaultInstance());
    variables.put("messages", List.of());
    variables.put("unknown", UnknownT.unknownOf(77));
    variables.put("error", Err.newErr("not available"));
    variables.put("unsupported", Map.of("a", new Object()));
    variables.put("t", org.projectnessie.cel.common.types.IntT.IntType);
    variables.put(
        "types",
        List.of(
            org.projectnessie.cel.common.types.IntT.IntType,
            org.projectnessie.cel.common.types.StringT.StringType));
    variables.put(
        "full",
        (java.util.function.Supplier<Object>)
            () -> {
              throw new IllegalStateException("disk 95% full");
            });
    return variables;
  }

  private static Ast compile(String expression) {
    Env.AstIssuesTuple compiled = ENV.compile(expression);
    assertThat(compiled.hasIssues())
        .describedAs("%s: %s", expression, compiled.getIssues())
        .isFalse();
    return compiled.getAst();
  }

  private static com.google.api.expr.v1alpha1.Type message() {
    return Decls.newObjectType(TestAllTypes.getDescriptor().getFullName());
  }

  private static ProgramOption[] options(EvalOption... options) {
    return new ProgramOption[] {
      ProgramOption.evalOptions(options),
      ProgramOption.functions(
          Overload.unary(
              "fail",
              value -> {
                throw new IllegalArgumentException("discount 50% off");
              }))
    };
  }
}
