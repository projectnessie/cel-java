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

import static org.projectnessie.cel.common.types.Err.throwErrorAsIllegalStateException;
import static org.projectnessie.cel.common.types.Types.boolOf;
import static org.projectnessie.cel.common.types.Util.isUnknownOrError;

import com.google.api.expr.v1alpha1.Type.PrimitiveType;
import com.google.api.expr.v1alpha1.Type.TypeKindCase;
import java.util.Map;
import org.projectnessie.cel.common.types.Err.ErrException;
import org.projectnessie.cel.common.types.IteratorT;
import org.projectnessie.cel.common.types.MapT;
import org.projectnessie.cel.common.types.ref.ExactAggregateTypeAdapter;
import org.projectnessie.cel.common.types.ref.Type;
import org.projectnessie.cel.common.types.ref.TypeAdapter;
import org.projectnessie.cel.common.types.ref.TypeEnum;
import org.projectnessie.cel.common.types.ref.Val;

/**
 * Checked map that looks up single keys in the host map, and converts only the selected value.
 *
 * <p>The planner uses it for the operand of a selection, an index, a presence test, or {@code in}.
 * Every other operation converts the whole map, which also checks all of its keys.
 */
final class CheckedHostMap extends MapT {
  private final Map<?, ?> hostMap;
  private final PrimitiveType keyType;
  private final CheckedValueMaterializer valueMaterializer;
  private final CheckedAggregateMaterializer mapMaterializer;
  private MapT converted;

  CheckedHostMap(
      Map<?, ?> hostMap,
      ExactAggregateTypeAdapter adapter,
      com.google.api.expr.v1alpha1.Type checkedType,
      CheckedAggregateMaterializer mapMaterializer) {
    this.hostMap = hostMap;
    com.google.api.expr.v1alpha1.Type key = checkedType.getMapType().getKeyType();
    this.keyType = key.getTypeKindCase() == TypeKindCase.PRIMITIVE ? key.getPrimitive() : null;
    this.valueMaterializer =
        new CheckedValueMaterializer(adapter, checkedType.getMapType().getValueType());
    this.mapMaterializer = mapMaterializer;
  }

  @Override
  public Val find(Val key) {
    if (!hasDeclaredType(key)) {
      // CEL compares numeric keys of different types.
      return converted().find(key);
    }
    Object value;
    try {
      value = lookup(key);
    } catch (ValueSignal failure) {
      // The map has equal keys. Converting it fails with the same error.
      throw new ErrException("message: %s", failure.value);
    }
    return value == NativeMapSources.ABSENT ? null : valueMaterializer.materialize(value);
  }

  private Object lookup(Val key) {
    return NativeMapSources.exactLookup(hostMap, key.value(), key);
  }

  private boolean hasDeclaredType(Val key) {
    if (keyType == null) {
      return false;
    }
    TypeEnum type = key.type().typeEnum();
    return switch (keyType) {
      case BOOL -> type == TypeEnum.Bool;
      case INT64 -> type == TypeEnum.Int;
      case UINT64 -> type == TypeEnum.Uint;
      case STRING -> type == TypeEnum.String;
      default -> false;
    };
  }

  private MapT converted() {
    if (converted == null) {
      Val map = mapMaterializer.materialize(hostMap);
      throwErrorAsIllegalStateException(map);
      converted = (MapT) map;
    }
    return converted;
  }

  @Override
  public Val contains(Val key) {
    if (isUnknownOrError(key)) {
      return key;
    }
    if (!hasDeclaredType(key)) {
      Val map = mapMaterializer.materialize(hostMap);
      return isUnknownOrError(map) ? map : ((MapT) map).contains(key);
    }
    try {
      return boolOf(lookup(key) != NativeMapSources.ABSENT);
    } catch (ValueSignal failure) {
      return failure.value;
    }
  }

  @Override
  public Val get(Val key) {
    return find(key);
  }

  @Override
  public Val size() {
    return converted().size();
  }

  @Override
  public int nativeSize() {
    return converted().nativeSize();
  }

  @Override
  public IteratorT iterator() {
    return converted().iterator();
  }

  @Override
  public Val equal(Val other) {
    return converted().equal(other);
  }

  @Override
  public Object value() {
    return converted().value();
  }

  @Override
  public Val convertToType(Type typeValue) {
    return converted().convertToType(typeValue);
  }

  @SuppressWarnings("removal")
  @Override
  public <T> T convertToNative(Class<T> targetType) {
    return converted().convertToNative(targetType);
  }

  @Override
  public <T> T toNative(TypeAdapter adapter, Class<T> targetType) {
    return converted().toNative(adapter, targetType);
  }

  @Override
  public boolean equals(Object other) {
    return this == other || converted().equals(other);
  }

  @Override
  public int hashCode() {
    return converted().hashCode();
  }

  @Override
  public String toString() {
    return converted().toString();
  }
}
