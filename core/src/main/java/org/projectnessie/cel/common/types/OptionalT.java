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
package org.projectnessie.cel.common.types;

import static org.projectnessie.cel.common.types.BoolT.False;
import static org.projectnessie.cel.common.types.BoolT.True;
import static org.projectnessie.cel.common.types.Err.newErr;
import static org.projectnessie.cel.common.types.Err.newTypeConversionError;
import static org.projectnessie.cel.common.types.Err.noSuchOverload;
import static org.projectnessie.cel.common.types.IntT.IntZero;
import static org.projectnessie.cel.common.types.TypeT.TypeType;
import static org.projectnessie.cel.common.types.TypeT.newObjectTypeValue;
import static org.projectnessie.cel.common.types.Util.isUnknownOrError;

import com.google.protobuf.Message;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.Objects;
import org.projectnessie.cel.common.types.ref.BaseVal;
import org.projectnessie.cel.common.types.ref.Type;
import org.projectnessie.cel.common.types.ref.TypeEnum;
import org.projectnessie.cel.common.types.ref.Val;
import org.projectnessie.cel.common.types.traits.Container;
import org.projectnessie.cel.common.types.traits.FieldTester;
import org.projectnessie.cel.common.types.traits.Indexer;
import org.projectnessie.cel.common.types.traits.Mapper;
import org.projectnessie.cel.common.types.traits.Receiver;
import org.projectnessie.cel.common.types.traits.Sizer;
import org.projectnessie.cel.common.types.traits.Trait;

/**
 * Runtime value for CEL {@code optional_type} values.
 *
 * <p>An optional distinguishes absence from a present CEL value, including a present CEL null.
 * Optional access helpers return either a present optional, {@link #none()}, or a CEL error value
 * when the operand does not support the requested operation.
 */
public final class OptionalT extends BaseVal implements FieldTester, Indexer, Receiver {
  public static final String OptionalTypeName = "optional_type";
  public static final Type OptionalType =
      newObjectTypeValue(
          OptionalTypeName, Trait.FieldTesterType, Trait.IndexerType, Trait.ReceiverType);

  private static final OptionalT None = new OptionalT(null, false);

  private final Val value;
  private final boolean present;

  private OptionalT(Val value, boolean present) {
    this.value = value;
    this.present = present;
  }

  /** Returns the singleton absent optional. */
  public static OptionalT none() {
    return None;
  }

  /** Returns a present optional containing the non-null CEL value. */
  public static OptionalT of(Val value) {
    return new OptionalT(Objects.requireNonNull(value, "value"), true);
  }

  /** Returns an absent optional for a CEL zero value, otherwise a present optional. */
  public static OptionalT ofNonZeroValue(Val value) {
    return isZeroValue(value) ? none() : of(value);
  }

  /** Applies optional field selection to a CEL operand. */
  public static Val optionalSelect(Val operand, Val field) {
    return optionalAccess(operand, field);
  }

  /** Applies optional indexing to a CEL operand. */
  public static Val optionalIndex(Val operand, Val index) {
    return optionalAccess(operand, index);
  }

  /** Returns whether this optional contains a value. */
  public boolean hasValue() {
    return present;
  }

  /** Returns the contained CEL value, or {@code null} when absent. */
  public Val getValue() {
    return value;
  }

  @Override
  @SuppressWarnings("removal")
  public <T> T convertToNative(Class<T> typeDesc) {
    if (typeDesc == Val.class || typeDesc == OptionalT.class) {
      return typeDesc.cast(this);
    }
    if (typeDesc == Object.class) {
      return typeDesc.cast(value());
    }
    throw new RuntimeException(
        String.format(
            "native type conversion error from '%s' to '%s'", OptionalType, typeDesc.getName()));
  }

  @Override
  public Val convertToType(Type typeValue) {
    if (typeValue.equals(OptionalType)) {
      return this;
    }
    if (typeValue == TypeType) {
      return OptionalType;
    }
    return newTypeConversionError(OptionalType, typeValue);
  }

  @Override
  public Val equal(Val other) {
    if (!(other instanceof OptionalT optional)) {
      return False;
    }
    if (!present || !optional.present) {
      return present == optional.present ? True : False;
    }
    return value.equal(optional.value);
  }

  @Override
  public Type type() {
    return OptionalType;
  }

  @Override
  public Object value() {
    return present ? value.value() : null;
  }

  @Override
  public Val isSet(Val field) {
    if (!present) {
      return False;
    }
    if (value instanceof OptionalT optionalT) {
      return optionalT.isSet(field);
    }
    if (value instanceof FieldTester fieldTester) {
      Val present = fieldTester.isSet(field);
      return isMissingAccess(present) ? False : present;
    }
    if (value instanceof Container container) {
      return container.contains(field);
    }
    return noSuchOverload(value, "has", field);
  }

  @Override
  public Val get(Val index) {
    return present ? optionalAccess(value, index) : none();
  }

  @Override
  public Val receive(String function, String overload, Val... args) {
    return switch (function) {
      case "hasValue" ->
          args.length == 0
              ? (present ? True : False)
              : noSuchOverload(this, function, overload, args);
      case "value" -> value(args, function, overload);
      case "or" -> or(args, function, overload);
      case "orValue" -> orValue(args, function, overload);
      default -> noSuchOverload(this, function, overload, args);
    };
  }

  private Val value(Val[] args, String function, String overload) {
    if (args.length != 0) {
      return noSuchOverload(this, function, overload, args);
    }
    return present ? value : newErr("optional.none() has no value");
  }

  private Val or(Val[] args, String function, String overload) {
    if (args.length != 1 || !(args[0] instanceof OptionalT)) {
      return noSuchOverload(this, function, overload, args);
    }
    return present ? this : args[0];
  }

  private Val orValue(Val[] args, String function, String overload) {
    if (args.length != 1) {
      return noSuchOverload(this, function, overload, args);
    }
    return present ? value : args[0];
  }

  private static boolean isZeroValue(Val value) {
    return switch (value.type().typeEnum()) {
      case Null -> true;
      case Bool -> value == False || !value.booleanValue();
      case Int, Uint -> value.intValue() == 0L;
      case Double -> value.doubleValue() == 0.0d;
      case Duration -> Duration.ZERO.equals(value.value());
      case Timestamp ->
          value.value() instanceof ZonedDateTime timestamp
              && timestamp.toInstant().equals(Instant.EPOCH);
      case String, Bytes, List, Map ->
          value instanceof Sizer sizer && sizer.size().equal(IntZero) == True;
      case Object -> value.value() instanceof Message message && message.getAllFields().isEmpty();
      default -> false;
    };
  }

  private static Val optionalAccess(Val operand, Val index) {
    if (operand instanceof OptionalT optionalT) {
      return optionalT.get(index);
    }
    if (operand instanceof FieldTester fieldTester && index.type().typeEnum() == TypeEnum.String) {
      Val present = fieldTester.isSet(index);
      if (present == False) {
        return none();
      }
      if (present != True) {
        return isMissingAccess(present) ? none() : present;
      }
    }
    if (operand instanceof Mapper mapper) {
      Val value = mapper.find(index);
      if (value == null) {
        return none();
      }
      return isUnknownOrError(value) ? value : of(value);
    }
    if (operand instanceof Indexer indexer) {
      Val value = indexer.get(index);
      if (isMissingAccess(value)) {
        return none();
      }
      return isUnknownOrError(value) ? value : of(value);
    }
    return noSuchOverload(operand, "optional access", index);
  }

  private static boolean isMissingAccess(Val value) {
    if (!(value instanceof Err)) {
      return false;
    }
    String error = value.toString();
    return error.startsWith("no such key")
        || error.startsWith("no such field")
        || (error.startsWith("invalid_argument: index ")
            && error.contains(" out of range in list "))
        || error.startsWith("index out of bounds");
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof Val)) {
      return false;
    }
    return equal((Val) o) == True;
  }

  @Override
  public int hashCode() {
    // Same value as Objects.hash(OptionalType[, value]), without the varargs array.
    int h = 31 + OptionalType.hashCode();
    return present ? 31 * h + value.hashCode() : h;
  }

  @Override
  public String toString() {
    return present ? String.format("optional.of(%s)", value) : "optional.none()";
  }
}
