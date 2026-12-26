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

import org.projectnessie.cel.OperationAbortedException.Phase;

/**
 * Internal cross-package access to the active operation controller.
 *
 * <p>This type is not a supported application API.
 */
public final class OperationCheckpoints {
  /**
   * Allocations below this size are left to ordinary checkpoints, which keeps small copies free of
   * any controller lookup.
   */
  public static final int ALLOCATION_CHECK_BYTES = 4096;

  private OperationCheckpoints() {}

  /** Returns the controller active on this thread, or the unrestricted controller. */
  public static OperationController currentController() {
    return OperationScope.current();
  }

  /** Performs a cheap, periodically polling checkpoint on the active operation, if any. */
  public static void checkpoint(Phase phase) {
    OperationScope.current().checkpoint(phase);
  }

  /** Performs an immediate checkpoint on the active operation, if any. */
  public static void checkpointNow(Phase phase) {
    OperationScope.current().checkpointNow(phase);
  }

  /**
   * Checks the active operation, if any, before a copy or result that allocates at least {@code
   * bytes}. A single such allocation can exceed the allocated-byte limit many times over, so
   * checking it afterwards is too late.
   */
  public static void beforeAllocation(long bytes) {
    if (bytes >= ALLOCATION_CHECK_BYTES) {
      OperationScope.current().beforeAllocation(bytes);
    }
  }

  /**
   * Checks the active operation, if any, before concatenating two strings. Operands may be {@code
   * null}, because a CEL string can be backed by a Java {@code null}.
   */
  public static void beforeConcat(String left, String right) {
    if (left == null || right == null) {
      beforeAllocation(left != null ? left.length() : right != null ? right.length() : 0L);
    } else if (!left.isEmpty() && !right.isEmpty()) {
      // Java shares the other operand if one is empty.
      beforeAllocation((long) left.length() + right.length());
    }
  }
}
