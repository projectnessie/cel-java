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
package org.projectnessie.cel.internal;

import java.util.function.Supplier;
import org.projectnessie.cel.ResourceLimits;

/**
 * Internal thread-confined construction-operation scope.
 *
 * <p>This type is public only for communication between CEL-Java packages. It is not a supported
 * application API.
 */
public final class OperationScope implements AutoCloseable {
  private static final ThreadLocal<OperationController> CURRENT = new ThreadLocal<>();
  private static final ThreadLocal<OperationController> JOIN = new ThreadLocal<>();

  private final OperationController previous;

  private OperationScope(OperationController controller) {
    previous = CURRENT.get();
    CURRENT.set(controller);
  }

  /** Installs a controller until the returned scope is closed. */
  public static OperationScope install(OperationController controller) {
    return new OperationScope(controller);
  }

  /** Returns the current controller or the shared unrestricted controller. */
  public static OperationController current() {
    var controller = CURRENT.get();
    return controller != null ? controller : OperationController.none();
  }

  /**
   * Returns the controller for a cancelable handle that a public factory hands to its caller.
   *
   * <p>A handle created inside a running controlled operation gets a {@linkplain
   * OperationController#childOf child} controller, so cancelling it or running it on another thread
   * cannot affect the enclosing operation. Only a factory called through {@link
   * #joining(OperationController, Supplier)} shares the running controller.
   */
  public static OperationController handleController(ResourceLimits limits) {
    var join = JOIN.get();
    if (join != null) {
      JOIN.remove();
    }
    var active = CURRENT.get();
    if (join != null && join == active && join.limits().equals(limits)) {
      return join;
    }
    return active != null && active.isControlled()
        ? OperationController.childOf(active, limits)
        : new OperationController(limits);
  }

  /**
   * Lets the first handle created by {@code factory} share the running {@code controller}.
   *
   * <p>Only for CEL-Java's own composition of controlled operations, such as a script execution
   * that evaluates its program within the same budget.
   */
  public static <T> T joining(OperationController controller, Supplier<T> factory) {
    JOIN.set(controller);
    try {
      return factory.get();
    } finally {
      JOIN.remove();
    }
  }

  @Override
  public void close() {
    // Reading CURRENT leaves an empty entry on every thread anyway, so removing it would only make
    // each evaluation recreate it.
    CURRENT.set(previous);
  }
}
