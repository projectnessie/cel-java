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

import java.util.Objects;
import java.util.function.Supplier;
import org.projectnessie.cel.EvalBudget;
import org.projectnessie.cel.OperationAbortedException;
import org.projectnessie.cel.OperationAbortedException.Phase;
import org.projectnessie.cel.OperationAbortedException.Reason;
import org.projectnessie.cel.ResourceLimits;

/**
 * Implements {@link EvalBudget} with one {@link OperationController} per scope, each continuing
 * from the consumption of the previous ones.
 *
 * <p>This type is public only for communication between CEL-Java modules. It is not a supported
 * application API.
 */
public final class OperationBudget implements EvalBudget {
  private final Supplier<OperationController> controllers;

  private volatile boolean cancelled;
  private volatile OperationAbortedException failure;
  // Guarded by this
  private BudgetScope active;
  private OperationUsage usage = OperationUsage.NONE;

  /** Creates a budget using production measurement sources. */
  public OperationBudget(ResourceLimits limits) {
    Objects.requireNonNull(limits, "limits");
    controllers = () -> OperationScope.handleController(limits);
  }

  /** Creates a budget with injectable controllers for repository tests. */
  public OperationBudget(Supplier<OperationController> controllers) {
    this.controllers = controllers;
  }

  /** Returns the implementation of a scope that an application passed to an evaluation. */
  public static BudgetScope scope(Scope scope) {
    Objects.requireNonNull(scope, "scope");
    if (scope instanceof BudgetScope budgetScope) {
      return budgetScope;
    }
    throw new IllegalArgumentException("scope was not opened by an EvalBudget");
  }

  @Override
  public synchronized Scope open() {
    if (active != null) {
      throw new IllegalStateException("another scope of this evaluation budget is still open");
    }
    check();
    var controller = controllers.get();
    controller.begin(Phase.EVALUATE, usage);
    active = new BudgetScope(controller);
    return active;
  }

  @Override
  public synchronized void cancel() {
    cancelled = true;
    if (active != null) {
      active.controller.cancel();
    }
  }

  @Override
  public void check() {
    var ended = failure;
    if (ended != null) {
      // A new exception shows where the ended budget was used; its cause shows where it ended.
      throw new OperationAbortedException(
          ended.getReason(),
          ended.getPhase(),
          ended.getResource().orElse(null),
          ended.getLimit().orElse(-1L),
          ended.getObserved().orElse(-1L),
          ended);
    }
    if (cancelled) {
      throw new OperationAbortedException(Reason.EXPLICIT_CANCELLATION, Phase.EVALUATE);
    }
  }

  private synchronized void close(BudgetScope scope) {
    active = null;
    var reported = failure != null;
    try {
      usage = scope.controller.usage();
      scope.controller.checkCompleted(usage);
    } catch (OperationAbortedException e) {
      if (!reported) {
        failure = e;
        throw e;
      }
    }
  }

  /** Runs evaluations on the thread that opened the scope. */
  public final class BudgetScope implements Scope {
    private final OperationController controller;
    private boolean closed;

    private BudgetScope(OperationController controller) {
      this.controller = controller;
    }

    /** Returns the controller of this scope for evaluation activation propagation. */
    public OperationController controller() {
      return controller;
    }

    /** Runs one evaluation within the budget. */
    public <T, E extends Exception> T execute(CheckedOperationAction<T, E> action) throws E {
      controller.assertThread();
      if (closed) {
        throw new IllegalStateException("evaluation budget scope is closed");
      }
      if (failure != null) {
        check();
      }
      try (var ignored = OperationScope.install(controller)) {
        controller.checkpoint(Phase.EVALUATE);
        var result = action.execute();
        controller.checkpoint();
        return result;
      } catch (OperationAbortedException e) {
        if (failure == null) {
          failure = e;
        }
        throw e;
      }
    }

    @Override
    public void close() {
      controller.assertThread();
      if (!closed) {
        closed = true;
        OperationBudget.this.close(this);
      }
    }
  }
}
