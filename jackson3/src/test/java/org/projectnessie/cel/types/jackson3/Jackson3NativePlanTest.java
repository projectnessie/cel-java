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
package org.projectnessie.cel.types.jackson3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.projectnessie.cel.EnvOption.customTypeAdapter;
import static org.projectnessie.cel.EnvOption.customTypeProvider;
import static org.projectnessie.cel.EnvOption.declarations;
import static org.projectnessie.cel.EnvOption.types;
import static org.projectnessie.cel.EvalOption.OptDisableNativeEval;
import static org.projectnessie.cel.ProgramOption.evalOptions;
import static org.projectnessie.cel.common.types.BoolT.True;
import static org.projectnessie.cel.common.types.Err.isError;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.projectnessie.cel.Env;
import org.projectnessie.cel.Env.AstIssuesTuple;
import org.projectnessie.cel.checker.Decls;
import org.projectnessie.cel.common.types.ref.TypeRegistry;
import org.projectnessie.cel.common.types.ref.Val;
import org.projectnessie.cel.types.jackson3.types.CollectionsObject;
import org.projectnessie.cel.types.jackson3.types.InnerType;

/**
 * The Jackson 3 registry permits native planning, which must evaluate like the established plan.
 */
class Jackson3NativePlanTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "obj.stringList[0] + s",
        "obj.intList[1] + x",
        "obj.longList.exists(v, v > x)",
        "obj.stringBooleanMap['a'] || false",
        "obj.intLongMap[1] * x",
        "obj.intLongMap[2] * x",
        "obj.innerTypes[0].intProp + x",
        "obj.innerTypes.map(i, i.intProp)[1] > x",
        "x > 0 ? obj.stringList[1] : s",
        "obj.stringList.size() + obj.intList.size() == 4"
      })
  void nativePlanMatchesEstablishedPlan(String expression) {
    TypeRegistry registry = Jackson3Registry.newRegistry();
    Env env =
        Env.newEnv(
            customTypeProvider(registry),
            customTypeAdapter(registry),
            types(CollectionsObject.class),
            declarations(
                Decls.newVar("obj", Decls.newObjectType(CollectionsObject.class.getName())),
                Decls.newVar("x", Decls.Int),
                Decls.newVar("s", Decls.String)));
    AstIssuesTuple compiled = env.compile(expression);
    assertThat(compiled.hasIssues()).describedAs("%s", compiled.getIssues()).isFalse();

    Map<String, Object> vars = Map.of("obj", collections(), "x", 2L, "s", "!");
    Val nativeResult = env.program(compiled.getAst()).eval(vars).getVal();
    Val established =
        env.program(compiled.getAst(), evalOptions(OptDisableNativeEval)).eval(vars).getVal();
    if (isError(established)) {
      assertThat(nativeResult).describedAs(expression).hasToString(established.toString());
    } else {
      assertThat(nativeResult.equal(established)).describedAs(expression).isSameAs(True);
    }
  }

  private static CollectionsObject collections() {
    CollectionsObject collections = new CollectionsObject();
    collections.stringList = List.of("a", "b");
    collections.intList = List.of(1, 2);
    collections.longList = List.of(1L, 3L);
    collections.stringBooleanMap = Map.of("a", true);
    collections.intLongMap = Map.of(1, 5L);
    InnerType first = new InnerType();
    first.intProp = 1;
    InnerType second = new InnerType();
    second.intProp = 7;
    collections.innerTypes = List.of(first, second);
    return collections;
  }
}
