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

/** Plan shape checks for tests outside this package, independent of node class names. */
public final class PlanShapes {
  private PlanShapes() {}

  /** Whether the node adapts a native subtree back to established evaluation. */
  public static boolean isNativeIsland(Interpretable node) {
    return node instanceof NativeIsland;
  }

  /** Whether the node is a native island or evaluates to a native scalar. */
  public static boolean isNative(Interpretable node) {
    return node instanceof NativeIsland || NativeIsland.supports(node);
  }

  /** Whether the node is a membership test against a folded constant set. */
  public static boolean isConstantSetMembership(Interpretable node) {
    return node instanceof EvalSetMembership;
  }
}
