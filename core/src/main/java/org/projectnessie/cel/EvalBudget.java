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
package org.projectnessie.cel;

import org.projectnessie.cel.internal.OperationBudget;

/**
 * Cooperative resource limits shared by many evaluations, for example all rows of an aggregate.
 *
 * <p>One budget is much cheaper than separate limits for each short evaluation, and it bounds their
 * total consumption. Evaluate within a {@link Scope}, which binds the budget to the current thread:
 *
 * <pre>{@code
 * var budget = EvalBudget.of(limits);
 * for (var batch : batches) {
 *   try (var scope = budget.open()) {
 *     for (var row : batch) {
 *       program.eval(row, scope);
 *     }
 *   }
 * }
 * }</pre>
 *
 * <p>Consumption adds up over all scopes of a budget, which may be opened on different threads, but
 * only one at a time. Everything the thread does while a scope is open counts, including the
 * caller's own work between evaluations. Time between scopes does not count.
 *
 * <p>An {@link OperationAbortedException} from an evaluation or from closing a scope ends the
 * budget: all further use throws an exception with the same reason. CEL error values do not.
 *
 * <p>A budget holds no resources and does not need to be closed.
 */
public interface EvalBudget {
  /**
   * Creates an unused budget.
   *
   * @param limits limits for the total consumption; AST limits do not apply to evaluation. {@link
   *     ResourceLimits#unlimited()} creates a budget that can only be cancelled.
   * @return new budget
   * @throws NullPointerException if {@code limits} is {@code null}
   */
  static EvalBudget of(ResourceLimits limits) {
    return new OperationBudget(limits);
  }

  /**
   * Starts measuring on the current thread. Use the scope in a try-with-resources statement.
   *
   * @return scope for evaluations on the current thread
   * @throws IllegalStateException if another scope of this budget is still open
   * @throws OperationAbortedException if this budget has ended, or if measuring cannot start
   *     because a requested thread counter is unavailable or the thread is interrupted
   */
  Scope open();

  /**
   * Requests cooperative cancellation of the current and all later evaluations.
   *
   * <p>This method is thread-safe and idempotent. It does not interrupt the evaluating thread.
   */
  void cancel();

  /**
   * Throws if this budget has ended or was cancelled.
   *
   * <p>Calling this method is optional, because evaluating and closing a scope check the limits
   * themselves. It can avoid preparing another batch in vain. It may be called from any thread, and
   * does not measure the consumption of a scope that is still open.
   *
   * @throws OperationAbortedException if this budget has ended or was cancelled
   */
  void check();

  /**
   * Evaluations on one thread that count against an {@link EvalBudget}.
   *
   * <p>A scope can be used and closed only on the thread that opened it. Applications do not
   * implement this interface.
   *
   * @see Program#eval(Object, Scope)
   */
  interface Scope extends AutoCloseable {
    /**
     * Stops measuring and checks the limits a final time. Closing a scope again has no effect.
     *
     * @throws OperationAbortedException if a limit was exceeded or the budget was cancelled, unless
     *     an evaluation has already reported it
     * @throws IllegalStateException if called on another thread than the one that opened the scope
     */
    @Override
    void close();
  }
}
