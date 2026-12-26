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

import org.projectnessie.cel.interpreter.Activation.PartialActivation;

/** Finds the partial activation whose unknown patterns apply to a name. */
final class PartialActivations {
  private PartialActivations() {}

  /**
   * Returns the partial activation that a reference to one of {@code names} resolves against, or
   * {@code null}.
   *
   * <p>Comprehension scopes wrap the evaluation input, so the partial activation can be below them.
   * A scope that binds one of the names shadows the input, so its patterns do not apply.
   */
  static PartialActivation find(Activation activation, String... names) {
    Activation current = activation;
    while (current != null) {
      if (current instanceof PartialActivation partial) {
        return partial;
      }
      String local;
      if (current instanceof VarActivation scope) {
        local = scope.name;
      } else if (current instanceof NativeLoopBinding binding) {
        local = binding.variable();
      } else {
        return null;
      }
      for (String name : names) {
        if (name.equals(local)) {
          return null;
        }
      }
      current = current.parent();
    }
    return null;
  }
}
