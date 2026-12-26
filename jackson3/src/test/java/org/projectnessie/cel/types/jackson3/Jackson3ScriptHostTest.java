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
package org.projectnessie.cel.types.jackson3;

import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.projectnessie.cel.checker.Decls;
import org.projectnessie.cel.common.types.ObjectT;
import org.projectnessie.cel.tools.Script;
import org.projectnessie.cel.tools.ScriptException;
import org.projectnessie.cel.tools.ScriptExecutionException;
import org.projectnessie.cel.tools.ScriptHost;
import org.projectnessie.cel.types.jackson3.types.ClassWithEnum;
import org.projectnessie.cel.types.jackson3.types.ClassWithEnum.ClassEnum;
import org.projectnessie.cel.types.jackson3.types.MetaTest;
import org.projectnessie.cel.types.jackson3.types.MyPojo;
import org.projectnessie.cel.types.jackson3.types.ObjectListEnum;

public class Jackson3ScriptHostTest {

  @Test
  void simple() throws Exception {
    ScriptHost scriptHost =
        ScriptHost.newBuilder().registry(Jackson3Registry.newRegistry()).build();

    Script script =
        scriptHost
            .buildScript("param.author == 'foo@bar.baz'")
            .withDeclarations(Decls.newVar("param", Decls.newObjectType(MetaTest.class.getName())))
            .withTypes(MetaTest.class)
            .build();

    MetaTest cmMatch = MetaTest.builder().author("foo@bar.baz").build();
    MetaTest cmNoMatch = MetaTest.builder().author("foo@foo.foo").build();

    assertThat(script.executeWithActivation(Boolean.class, singletonMap("param", cmMatch)))
        .isTrue();
    assertThat(script.executeWithActivation(Boolean.class, singletonMap("param", cmNoMatch)))
        .isFalse();

    script =
        scriptHost
            .buildScript("param")
            .withDeclarations(Decls.newVar("param", Decls.newObjectType(MetaTest.class.getName())))
            .withTypes(MetaTest.class)
            .build();

    assertThat(script.executeWithActivation(Object.class, singletonMap("param", cmMatch)))
        .isEqualTo(cmMatch);
    assertThat(script.executeWithActivation(ObjectT.class, singletonMap("param", cmMatch)).value())
        .isEqualTo(cmMatch);
  }

  @Test
  void readmeExample() throws Exception {
    ScriptHost scriptHost =
        ScriptHost.newBuilder().registry(Jackson3Registry.newRegistry()).build();

    Script script =
        scriptHost
            .buildScript("inp.property == checkName")
            .withDeclarations(
                Decls.newVar("inp", Decls.newObjectType(MyPojo.class.getName())),
                Decls.newVar("checkName", Decls.String))
            .withTypes(MyPojo.class)
            .build();

    MyPojo pojo = new MyPojo();
    pojo.setProperty("test");

    String checkName = "test";

    Map<String, Object> arguments = new HashMap<>();
    arguments.put("inp", pojo);
    arguments.put("checkName", checkName);

    assertThat(script.executeWithActivation(Boolean.class, arguments)).isTrue();
  }

  @Test
  void complexInput() throws Exception {
    ScriptHost scriptHost =
        ScriptHost.newBuilder().registry(Jackson3Registry.newRegistry()).build();

    Script script =
        scriptHost
            .buildScript(
                "param.entries[0].type == org.projectnessie.cel.types.jackson3.types.ClassWithEnum.ClassEnum.VAL_2")
            .withDeclarations(
                Decls.newVar("param", Decls.newObjectType(ObjectListEnum.class.getName())))
            .withTypes(ObjectListEnum.class)
            .build();

    ObjectListEnum val =
        ObjectListEnum.builder()
            .addEntries(
                ObjectListEnum.Entry.builder()
                    .type(ClassEnum.VAL_2)
                    .holder(new ClassWithEnum("foo"))
                    .build())
            .build();

    assertThat(script.executeWithActivation(Boolean.class, singletonMap("param", val))).isTrue();

    // same as above, but use the 'container'

    script =
        scriptHost
            .buildScript("param.entries[0].type == ClassWithEnum.ClassEnum.VAL_2")
            .withDeclarations(
                Decls.newVar("param", Decls.newObjectType(ObjectListEnum.class.getName())))
            .withContainer("org.projectnessie.cel.types.jackson3.types")
            .withTypes(ObjectListEnum.class)
            .build();

    assertThat(script.executeWithActivation(Boolean.class, singletonMap("param", val))).isTrue();

    // return the enum

    script =
        scriptHost
            .buildScript("param.entries[0].type")
            .withDeclarations(
                Decls.newVar("param", Decls.newObjectType(ObjectListEnum.class.getName())))
            .withContainer("org.projectnessie.cel.types.jackson3.types")
            .withTypes(ObjectListEnum.class)
            .build();

    assertThat(script.executeWithActivation(Integer.class, singletonMap("param", val)))
        .isEqualTo(ClassEnum.VAL_2.ordinal());
  }

  public static class Child {
    public int number;
  }

  public static class Node {
    public int number = 1;
    public Child child;
    public List<Child> children = new ArrayList<>();

    public int getBroken() {
      throw new IllegalStateException("100% broken");
    }
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = ';',
      value = {
        "has(n.child.number); ",
        "has(n.broken); 100% broken",
        "has(n.children[0].number); ",
        "n.children.all(c, has(c.number)); "
      })
  void failingPresenceTest(String expression, String message) throws Exception {
    Node node = new Node();
    node.children.add(null);
    for (String absorbed : List.of(" || true", " || n.number == 1")) {
      assertThat(executeWithNode(expression + absorbed, node)).isTrue();
    }
    assertThat(executeWithNode("has(n.child) && has(n.child.number)", node)).isFalse();
    assertThatThrownBy(() -> executeWithNode(expression, node))
        .isInstanceOf(ScriptExecutionException.class)
        .hasMessageContaining(message == null ? "" : message);
  }

  private static Boolean executeWithNode(String expression, Node node) throws ScriptException {
    return ScriptHost.newBuilder()
        .registry(Jackson3Registry.newRegistry())
        .build()
        .buildScript(expression)
        .withDeclarations(Decls.newVar("n", Decls.newObjectType(Node.class.getName())))
        .withTypes(Node.class)
        .build()
        .executeWithActivation(Boolean.class, singletonMap("n", node));
  }
}
