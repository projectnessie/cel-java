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

import static java.util.Objects.requireNonNull;
import static org.projectnessie.cel.common.types.Err.newErr;

import org.projectnessie.cel.OperationAbortedException;
import org.projectnessie.cel.OperationAbortedException.Phase;
import org.projectnessie.cel.RegexEngine;
import org.projectnessie.cel.common.types.ref.Val;
import org.projectnessie.cel.internal.OperationCheckpoints;

/** Engine-specific regular-expression compilation hidden behind an interpreter-local contract. */
final class RegexSupport {
  private RegexSupport() {}

  static CompiledRegex compile(RegexEngine engine, String expression) {
    requireNonNull(engine, "engine");
    return switch (engine) {
      case JAVA -> {
        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(expression);
        yield input -> findJava(pattern, input);
      }
      case RE2 -> {
        com.google.re2j.Pattern pattern = com.google.re2j.Pattern.compile(expression);
        yield input -> pattern.matcher(input).find();
      }
    };
  }

  static boolean find(RegexEngine engine, String expression, String input) {
    requireNonNull(engine, "engine");
    return switch (engine) {
      case JAVA -> findJava(java.util.regex.Pattern.compile(expression), input);
      case RE2 -> com.google.re2j.Pattern.compile(expression).matcher(input).find();
    };
  }

  private static boolean findJava(java.util.regex.Pattern pattern, String input) {
    try {
      return pattern.matcher(input).find();
    } catch (StackOverflowError failure) {
      // The Java engine recurses for each repetition of a group with alternatives.
      throw new IllegalStateException("regular expression exceeds the stack of the thread");
    }
  }

  interface CompiledRegex {
    /**
     * Whether the input contains a match.
     *
     * @throws IllegalStateException if the engine needs more stack than the thread has
     */
    boolean find(String input);
  }

  /**
   * A constant pattern compiled while planning. An invalid pattern is kept as an error that
   * evaluation reports, as it would when compiling the pattern during evaluation.
   */
  record PlannedRegex(CompiledRegex pattern, Val error) {
    static PlannedRegex compile(RegexEngine engine, String expression) {
      try {
        OperationCheckpoints.checkpointNow(Phase.PLAN);
        CompiledRegex compiled = RegexSupport.compile(engine, expression);
        OperationCheckpoints.checkpointNow(Phase.PLAN);
        return new PlannedRegex(compiled, null);
      } catch (OperationAbortedException failure) {
        throw failure;
      } catch (Exception failure) {
        return new PlannedRegex(null, newErr(failure, "%s", failure.getMessage()));
      }
    }
  }
}
