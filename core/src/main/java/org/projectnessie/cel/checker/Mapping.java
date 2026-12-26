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

import com.google.api.expr.v1alpha1.Type;
import com.google.api.expr.v1alpha1.Type.TypeKindCase;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * The types that are assigned to type parameters while an expression is checked.
 *
 * <p>The type is public for historical compatibility, but exposes no public construction or
 * mutation API and is not an external checker extension point.
 */
public final class Mapping {

  /** Number of types that a type may consist of, for example 3 for {@code map(string, int)}. */
  static final int MAX_TYPE_SIZE = 1_000;

  private static final int NO_LIMIT = Integer.MAX_VALUE;

  private final Map<String, Type> mapping = new HashMap<>();

  /** The changes of the current attempt, which are reverted if it fails. */
  private final List<Undo> undo = new ArrayList<>();

  private final int maxTypeSize;
  private long remainingSteps;

  private record Undo(String typeParam, Type previous) {}

  private Mapping(int maxTypeSize) {
    this.maxTypeSize = maxTypeSize;
  }

  /** A mapping for the types of declarations, whose size is not limited. */
  static Mapping newMapping() {
    return new Mapping(NO_LIMIT);
  }

  /**
   * A mapping for the types of expressions.
   *
   * <p>The size of a type can grow exponentially with the length of an expression. Each {@code
   * .map(i, {i: i})} doubles it, for example.
   */
  static Mapping newLimitedMapping() {
    return new Mapping(MAX_TYPE_SIZE);
  }

  /** Assigns a type to a type parameter. */
  void add(Type typeParam, Type type) {
    String name = typeParam.getTypeParam();
    undo.add(new Undo(name, mapping.put(name, type)));
  }

  /** Returns the type assigned to a type parameter, {@code null} for all other types. */
  Type find(Type type) {
    return type != null && type.getTypeKindCase() == TypeKindCase.TYPE_PARAM
        ? mapping.get(type.getTypeParam())
        : null;
  }

  /** Reverts all changes made by the function if it returns {@code false}. */
  boolean attempt(BooleanSupplier function) {
    undo.clear();
    // Each part of a type can be visited more than once, for each parameter that it is assigned to.
    remainingSteps = 10L * maxTypeSize;
    boolean success = function.getAsBoolean();
    if (!success) {
      for (int i = undo.size() - 1; i >= 0; i--) {
        Undo change = undo.get(i);
        if (change.previous() == null) {
          mapping.remove(change.typeParam());
        } else {
          mapping.put(change.typeParam(), change.previous());
        }
      }
    }
    undo.clear();
    return success;
  }

  /** Must be called before the parts of a type are visited to substitute its type parameters. */
  void startSubstitution() {
    remainingSteps = maxTypeSize;
  }

  /** Must be called for each visited part of a type. */
  void step() {
    if (--remainingSteps < 0) {
      throw new TypeSizeException(maxTypeSize);
    }
  }

  @Override
  public String toString() {
    StringBuilder result = new StringBuilder("{");

    mapping.forEach((k, v) -> result.append(k).append(" => ").append(v));

    result.append("}");
    return result.toString();
  }

  /** The type of an expression is too large. */
  static final class TypeSizeException extends RuntimeException {
    private TypeSizeException(int limit) {
      super(String.format("expression type size exceeds limit: %d", limit));
    }
  }
}
