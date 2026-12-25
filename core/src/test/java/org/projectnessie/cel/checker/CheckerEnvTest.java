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
package org.projectnessie.cel.checker;

import static java.util.Collections.singletonList;
import static org.projectnessie.cel.checker.CheckerEnv.newStandardCheckerEnv;
import static org.projectnessie.cel.common.containers.Container.name;
import static org.projectnessie.cel.common.containers.Container.newContainer;
import static org.projectnessie.cel.common.types.pb.ProtoTypeRegistry.newRegistry;

import com.google.api.expr.v1alpha1.Type;
import java.util.Arrays;
import java.util.List;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.projectnessie.cel.common.containers.Container;
import org.projectnessie.cel.common.types.Overloads;

public class CheckerEnvTest {

  @Test
  void overlappingIdentifier() {
    CheckerEnv env = newStandardCheckerEnv(Container.defaultContainer, newRegistry());
    Assertions.assertThatThrownBy(() -> env.add(Decls.newVar("int", Decls.newTypeType(null))))
        .hasMessage("overlapping identifier for name 'int'");
  }

  @Test
  void overlappingMacro() {
    CheckerEnv env = newStandardCheckerEnv(Container.defaultContainer, newRegistry());
    Assertions.assertThatThrownBy(
            () ->
                env.add(
                    Decls.newFunction(
                        "has", Decls.newOverload("has", singletonList(Decls.String), Decls.Bool))))
        .hasMessage("overlapping macro for name 'has' with 1 args");
  }

  @Test
  void overlappingReceiverMacro() {
    CheckerEnv env = newStandardCheckerEnv(Container.defaultContainer, newRegistry());
    // The params of an instance overload include the receiver, the macro's arg count does not:
    // filter() takes 2 args after the receiver, so the overload has 3 params.
    Assertions.assertThatThrownBy(
            () ->
                env.add(
                    Decls.newFunction(
                        "filter",
                        Decls.newInstanceOverload(
                            "filter_list_dyn_dyn",
                            Arrays.asList(Decls.Dyn, Decls.Dyn, Decls.Dyn),
                            Decls.Dyn))))
        .hasMessage("overlapping macro for name 'filter' with 2 args");
  }

  @Test
  void overlappingReceiverMacroWithTwoVars() {
    // all/exists/exists_one/existsOne/map have a 3-arg (two-variable) macro form, which collides
    // with instance overloads having 4 params (receiver included).
    for (String name : Arrays.asList("all", "exists", "exists_one", "existsOne", "map")) {
      CheckerEnv env = newStandardCheckerEnv(Container.defaultContainer, newRegistry());
      Assertions.assertThatThrownBy(
              () ->
                  env.add(
                      Decls.newFunction(
                          name,
                          Decls.newInstanceOverload(
                              name + "_receiver_dyn_dyn_dyn",
                              Arrays.asList(Decls.Dyn, Decls.Dyn, Decls.Dyn, Decls.Dyn),
                              Decls.Dyn))))
          .hasMessage("overlapping macro for name '" + name + "' with 3 args");
    }
  }

  @Test
  void overlappingReceiverMacroReportsArgCountWithoutReceiver() {
    // all/exists/exists_one/map also have a 2-arg macro form, which collides with instance
    // overloads having 3 params (receiver included). existsOne only has the 3-arg form.
    for (String name : Arrays.asList("all", "exists", "exists_one", "map")) {
      CheckerEnv env = newStandardCheckerEnv(Container.defaultContainer, newRegistry());
      Assertions.assertThatThrownBy(
              () ->
                  env.add(
                      Decls.newFunction(
                          name,
                          Decls.newInstanceOverload(
                              name + "_receiver_dyn_dyn",
                              Arrays.asList(Decls.Dyn, Decls.Dyn, Decls.Dyn),
                              Decls.Dyn))))
          .hasMessage("overlapping macro for name '" + name + "' with 2 args");
    }
  }

  @Test
  void receiverOverloadsWithOtherAritiesDoNotOverlapMacros() {
    CheckerEnv env = newStandardCheckerEnv(Container.defaultContainer, newRegistry());

    // filter only has a 2-arg macro, so 1 and 3 args after the receiver are fine.
    env.add(
        Decls.newFunction(
            "filter",
            Decls.newInstanceOverload(
                "filter_receiver_dyn", Arrays.asList(Decls.Dyn, Decls.Dyn), Decls.Dyn),
            Decls.newInstanceOverload(
                "filter_receiver_dyn_dyn_dyn",
                Arrays.asList(Decls.Dyn, Decls.Dyn, Decls.Dyn, Decls.Dyn),
                Decls.Dyn)));

    // map has 2- and 3-arg macros, so 1 and 4 args after the receiver are fine.
    env.add(
        Decls.newFunction(
            "map",
            Decls.newInstanceOverload(
                "map_receiver_dyn", Arrays.asList(Decls.Dyn, Decls.Dyn), Decls.Dyn),
            Decls.newInstanceOverload(
                "map_receiver_dyn_dyn_dyn_dyn",
                Arrays.asList(Decls.Dyn, Decls.Dyn, Decls.Dyn, Decls.Dyn, Decls.Dyn),
                Decls.Dyn)));

    // existsOne only has a 3-arg macro, so 2 args after the receiver is fine.
    env.add(
        Decls.newFunction(
            "existsOne",
            Decls.newInstanceOverload(
                "existsOne_receiver_dyn_dyn",
                Arrays.asList(Decls.Dyn, Decls.Dyn, Decls.Dyn),
                Decls.Dyn)));

    // Global overloads only collide with global macros, regardless of the receiver arity.
    env.add(
        Decls.newFunction(
            "filter",
            Decls.newOverload(
                "filter_dyn_dyn", Arrays.asList(Decls.Dyn, Decls.Dyn), Decls.Dyn),
            Decls.newOverload(
                "filter_dyn_dyn_dyn",
                Arrays.asList(Decls.Dyn, Decls.Dyn, Decls.Dyn),
                Decls.Dyn)));
  }

  @Test
  void overlappingOverload() {
    CheckerEnv env = newStandardCheckerEnv(Container.defaultContainer, newRegistry());
    Type paramA = Decls.newTypeParamType("A");
    List<String> typeParamAList = singletonList("A");
    Assertions.assertThatThrownBy(
            () ->
                env.add(
                    Decls.newFunction(
                        Overloads.TypeConvertDyn,
                        Decls.newParameterizedOverload(
                            Overloads.ToDyn, singletonList(paramA), Decls.Dyn, typeParamAList))))
        .hasMessage(
            "overlapping overload for name 'dyn' (type '(type_param: \"A\") -> dyn' with overloadId: 'to_dyn' cannot be distinguished from '(type_param: \"A\") -> dyn' with overloadId: 'to_dyn')");
  }

  @Test
  void lexicalIdentifierShadowsContainerQualifiedIdentifier() {
    CheckerEnv env = newStandardCheckerEnv(newContainer(name("com.example")), newRegistry());
    env.add(Decls.newVar("com.example.y", Decls.Int));
    env.add(Decls.newVar("y", Decls.Bool));

    Assertions.assertThat(env.lookupIdent("y").getName()).isEqualTo("com.example.y");

    env = env.enterScope();
    env.add(Decls.newVar("y", Decls.String));

    Assertions.assertThat(env.lookupIdent("y").getName()).isEqualTo("y");
    Assertions.assertThat(env.lookupIdent(".com.example.y").getName()).isEqualTo("com.example.y");
  }

  @Test
  void overloadsWithDifferentArityOrStyleDoNotOverlap() {
    CheckerEnv env = newStandardCheckerEnv(Container.defaultContainer, newRegistry());

    env.add(
        Decls.newFunction(
            "custom",
            Decls.newOverload("custom_string", singletonList(Decls.String), Decls.String),
            Decls.newOverload(
                "custom_string_string", Arrays.asList(Decls.String, Decls.String), Decls.String),
            Decls.newInstanceOverload(
                "custom_receiver_string",
                Arrays.asList(Decls.String, Decls.String),
                Decls.String)));
  }
}
