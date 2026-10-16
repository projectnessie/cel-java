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

import static org.assertj.core.api.Assertions.assertThat;
import static org.projectnessie.cel.CEL.astToCheckedExpr;
import static org.projectnessie.cel.Env.newEnv;
import static org.projectnessie.cel.EnvOption.customTypeAdapter;
import static org.projectnessie.cel.EnvOption.customTypeProvider;
import static org.projectnessie.cel.EnvOption.declarations;
import static org.projectnessie.cel.EnvOption.types;
import static org.projectnessie.cel.common.containers.Container.defaultContainer;
import static org.projectnessie.cel.interpreter.AttributeFactory.newAttributeFactory;
import static org.projectnessie.cel.interpreter.Dispatcher.newDispatcher;
import static org.projectnessie.cel.interpreter.Interpreter.newInterpreter;
import static org.projectnessie.cel.interpreter.functions.Overload.standardOverloads;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.projectnessie.cel.Env.AstIssuesTuple;
import org.projectnessie.cel.checker.Decls;
import org.projectnessie.cel.common.types.ref.TypeRegistry;
import org.projectnessie.cel.types.jackson3.Jackson3Registry;

class Jackson3NativePlanShapeTest {
  @Test
  void plansExactListFieldSizeInEnabledAndEstablishedModes() {
    TypeRegistry registry = Jackson3Registry.newExactAggregateRegistry();
    var env =
        newEnv(
            customTypeAdapter(registry),
            customTypeProvider(registry),
            types(Input.class),
            declarations(Decls.newVar("input", Decls.newObjectType(Input.class.getName()))));
    AstIssuesTuple result = env.compile("size(input.numbers)");
    assertThat(result.hasIssues()).withFailMessage(result.getIssues()::toString).isFalse();
    var checked = astToCheckedExpr(result.getAst());

    Dispatcher dispatcher = newDispatcher();
    dispatcher.add(standardOverloads());
    AttributeFactory attributes = newAttributeFactory(defaultContainer, registry, registry);
    Interpreter establishedInterpreter =
        newInterpreter(dispatcher, defaultContainer, registry, registry, attributes, false);
    Interpreter enabledInterpreter =
        newInterpreter(dispatcher, defaultContainer, registry, registry, attributes, true);

    Interpretable enabled =
        ((ExprInterpreter) enabledInterpreter).checkedPlanner(checked).plan(checked.getExpr());
    Interpretable established = establishedInterpreter.newInterpretable(checked);

    assertThat(enabled).isExactlyInstanceOf(NativeIsland.class);
    Interpretable enabledRoot = ((NativeIsland) enabled).root();
    assertThat(enabledRoot).isExactlyInstanceOf(NativeListSourceSize.class);
    assertThat(((NativeListSourceSize) enabledRoot).arg)
        .isExactlyInstanceOf(NativeExactListFieldAttr.class);

    assertThat(established).isExactlyInstanceOf(EvalUnary.class);
    assertThat(((EvalUnary) established).arg)
        .isExactlyInstanceOf(EvalExactAggregateFieldAttr.class);
  }

  @SuppressWarnings("unused")
  public static final class Input {
    private final List<Long> numbers = List.of(1L, 2L);
    private final Map<String, Long> numbersByName = Map.of("one", 1L);
    private final Map<Boolean, Long> numbersByBoolean = Map.of(false, 0L, true, 1L);
    private final Map<Integer, Long> numbersByInteger = Map.of(-1, -1L, 1, 1L);
    private final Map<String, Nested> objects = Map.of("one", new Nested("value"));
    private final List<Nested> objectList = List.of(new Nested("value"));

    public List<Long> getNumbers() {
      return numbers;
    }

    public Map<String, Long> getNumbersByName() {
      return numbersByName;
    }

    public Map<Boolean, Long> getNumbersByBoolean() {
      return numbersByBoolean;
    }

    public Map<Integer, Long> getNumbersByInteger() {
      return numbersByInteger;
    }

    public Map<String, Nested> getObjects() {
      return objects;
    }

    public List<Nested> getObjectList() {
      return objectList;
    }

    public String getLookupKey() {
      return "one";
    }
  }

  @SuppressWarnings("unused")
  public static final class Nested {
    private final String value;
    private final int number;

    public Nested(String value) {
      this.value = value;
      this.number = 1;
    }

    public String getValue() {
      return value;
    }

    public int getNumber() {
      return number;
    }
  }
}
