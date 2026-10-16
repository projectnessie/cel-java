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
package org.projectnessie.cel.common.types.pb;

import static org.projectnessie.cel.common.types.Err.newErr;
import static org.projectnessie.cel.common.types.Err.unknownType;
import static org.projectnessie.cel.common.types.TypeT.newObjectTypeValue;
import static org.projectnessie.cel.common.types.pb.PbTypeDescription.unpackAny;
import static org.projectnessie.cel.common.types.ref.TypeAdapterSupport.maybeNativeToValue;
import static org.projectnessie.cel.common.types.ref.TypeAdapterSupport.standardNativeToValue;

import com.google.api.expr.v1alpha1.Value;
import com.google.protobuf.Message;
import org.projectnessie.cel.common.ULong;
import org.projectnessie.cel.common.types.Err;
import org.projectnessie.cel.common.types.Types;
import org.projectnessie.cel.common.types.ref.StandardScalarTypeAdapter;
import org.projectnessie.cel.common.types.ref.Type;
import org.projectnessie.cel.common.types.ref.TypeAdapter;
import org.projectnessie.cel.common.types.ref.TypeAdapterSupport;
import org.projectnessie.cel.common.types.ref.Val;

/**
 * Default adapter for standard Java values and registered Protocol Buffer well-known types.
 *
 * <p>{@link #Instance} uses the shared default descriptor database. Applications that need custom
 * protobuf messages should use a {@link ProtoTypeRegistry}, which combines adaptation with
 * application-specific type registration.
 *
 * <p>Conversion failures are represented as CEL {@link Err} values rather than Java exceptions,
 * except where malformed or unexpected protobuf input causes the underlying protobuf conversion to
 * fail.
 */
public final class DefaultTypeAdapter implements StandardScalarTypeAdapter {

  /** Shared adapter for standard values and the built-in protobuf descriptor database. */
  public static final DefaultTypeAdapter Instance = new DefaultTypeAdapter(Db.defaultDb);

  private final Db db;

  private DefaultTypeAdapter(Db db) {
    this.db = db;
  }

  /**
   * Converts a Java value to its CEL representation.
   *
   * @return the converted value, or a CEL error when no conversion is supported
   */
  @Override
  public Val nativeToValue(Object value) {
    Val val = nativeToValue(db, this, value);
    if (val != null) {
      return val;
    }
    return Err.unsupportedRefValConversionErr(value);
  }

  @Override
  public Val nativeToValue(boolean value) {
    return TypeAdapterSupport.nativeToValue(value);
  }

  @Override
  public Val nativeToValue(byte value) {
    return TypeAdapterSupport.nativeToValue(value);
  }

  @Override
  public Val nativeToValue(short value) {
    return TypeAdapterSupport.nativeToValue(value);
  }

  @Override
  public Val nativeToValue(int value) {
    return TypeAdapterSupport.nativeToValue(value);
  }

  @Override
  public Val nativeToValue(long value) {
    return TypeAdapterSupport.nativeToValue(value);
  }

  @Override
  public Val nativeToValue(float value) {
    return TypeAdapterSupport.nativeToValue(value);
  }

  @Override
  public Val nativeToValue(double value) {
    return TypeAdapterSupport.nativeToValue(value);
  }

  /**
   * Attempts conversion using a particular protobuf descriptor database and adapter.
   *
   * <p>Already adapted values are returned unchanged. Protocol Buffer messages are unwrapped when
   * they represent CEL scalar or well-known values; other messages must be registered in {@code
   * db}. Unsupported inputs produce a CEL error.
   *
   * @param db descriptor database used to resolve protobuf message types
   * @param a adapter used for recursive conversion
   * @param value Java value to convert
   * @return the converted CEL value, or a CEL error if conversion is unsupported
   */
  public static Val nativeToValue(Db db, TypeAdapter a, Object value) {
    Val v = standardNativeToValue(a, value);
    if (v != null) {
      return v;
    }

    // additional specializations may be added upon request / need.
    if (value instanceof Val) {
      return (Val) value;
    }
    if (value instanceof Message msg) {
      value = unpackAny(db, msg);
      if (value instanceof Message payload) {
        String typeName = payload.getDescriptorForType().getFullName();
        PbTypeDescription type = db.describeType(typeName);
        if (type == null) {
          return unknownType(typeName);
        }
        value = type.maybeUnwrap(db, payload);
        if (value instanceof Message) {
          v = maybeNativeToValue(a, value);
          return v != null ? v : unsupportedConversion(value);
        }
      }
      return a.nativeToValue(value);
    }
    return unsupportedConversion(value);
  }

  private static Val unsupportedConversion(Object value) {
    return newErr("unsupported conversion from '%s' to value", value.getClass());
  }

  static Object maybeUnwrapValue(Object value) {
    if (value instanceof Value v) {
      switch (v.getKindCase()) {
        case BOOL_VALUE:
          return v.getBoolValue();
        case BYTES_VALUE:
          return v.getBytesValue();
        case DOUBLE_VALUE:
          return v.getDoubleValue();
        case INT64_VALUE:
          return v.getInt64Value();
        case LIST_VALUE:
          return v.getListValue();
        case NULL_VALUE:
          return v.getNullValue();
        case MAP_VALUE:
          return v.getMapValue();
        case STRING_VALUE:
          return v.getStringValue();
        case TYPE_VALUE:
          String typeName = v.getTypeValue();
          Type type = Types.getTypeByName(typeName);
          return type != null ? type : newObjectTypeValue(typeName);
        case UINT64_VALUE:
          return ULong.valueOf(v.getUint64Value());
        case OBJECT_VALUE:
          return v.getObjectValue();
      }
    }

    return value;
  }
}
