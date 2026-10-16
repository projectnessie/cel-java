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
package org.projectnessie.cel.extension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.projectnessie.cel.OperationAbortedException;
import org.projectnessie.cel.OperationAbortedException.Phase;
import org.projectnessie.cel.OperationAbortedException.Reason;
import org.projectnessie.cel.common.types.Err;
import org.projectnessie.cel.common.types.IntT;
import org.projectnessie.cel.common.types.ListT;
import org.projectnessie.cel.common.types.StringT;
import org.projectnessie.cel.common.types.ref.Val;

class GuardsTest {
  /** The names of the adapters list the types of the arguments, for example callInStrIntOutStr. */
  private static final Pattern NAME = Pattern.compile("callIn(.+)Out.+");

  private static final Pattern ARGUMENT = Pattern.compile("StrArr|Str|Int");

  static Stream<Named<Method>> adapters() {
    return Arrays.stream(Guards.class.getMethods())
        .filter(method -> method.getDeclaringClass() == Guards.class)
        .map(method -> Named.of(method.getName(), method));
  }

  @ParameterizedTest
  @MethodSource("adapters")
  void onlyAbortsLeaveAnAdapter(Method adapter) {
    var aborted = new OperationAbortedException(Reason.EXPLICIT_CANCELLATION, Phase.EVALUATE);
    assertThatThrownBy(() -> invoke(adapter, aborted)).isSameAs(aborted);

    assertThat(invoke(adapter, new IllegalStateException("broken")))
        .isInstanceOf(Err.class)
        .hasToString("broken");
  }

  /** Calls the adapter with a function that throws {@code failure}. */
  private static Object invoke(Method adapter, RuntimeException failure) {
    Object function =
        Proxy.newProxyInstance(
            GuardsTest.class.getClassLoader(),
            adapter.getParameterTypes(),
            (proxy, method, arguments) -> {
              throw failure;
            });
    var name = NAME.matcher(adapter.getName());
    assertThat(name.matches()).as(adapter.getName()).isTrue();
    List<Val> arguments = new ArrayList<>();
    ARGUMENT
        .matcher(name.group(1))
        .results()
        .map(MatchResult::group)
        .forEach(
            type ->
                arguments.add(
                    switch (type) {
                      case "StrArr" -> ListT.newStringArrayList(new String[] {"a", "b"});
                      case "Str" -> StringT.stringOf("abc");
                      default -> IntT.intOf(1);
                    }));
    try {
      Object operation = adapter.invoke(null, function);
      Method call = adapter.getReturnType().getMethod("invoke", parameterTypes(adapter));
      return call.getParameterCount() == 1 && call.getParameterTypes()[0] == Val[].class
          ? call.invoke(operation, (Object) arguments.toArray(Val[]::new))
          : call.invoke(operation, arguments.toArray());
    } catch (InvocationTargetException e) {
      throw (RuntimeException) e.getCause();
    } catch (ReflectiveOperationException e) {
      throw new AssertionError(e);
    }
  }

  private static Class<?>[] parameterTypes(Method adapter) {
    return Arrays.stream(adapter.getReturnType().getMethods())
        .filter(method -> method.getName().equals("invoke"))
        .findFirst()
        .orElseThrow()
        .getParameterTypes();
  }
}
