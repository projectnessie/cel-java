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
package org.projectnessie.cel.types.jackson;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.introspect.AnnotatedMember;
import com.fasterxml.jackson.databind.ser.BeanPropertyWriter;
import com.fasterxml.jackson.databind.ser.PropertyWriter;
import com.google.protobuf.ByteString;
import com.google.protobuf.Duration;
import com.google.protobuf.Timestamp;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import org.projectnessie.cel.OperationAbortedException;
import org.projectnessie.cel.checker.Decls;
import org.projectnessie.cel.common.ULong;
import org.projectnessie.cel.common.types.TypeT;
import org.projectnessie.cel.common.types.pb.Checked;
import org.projectnessie.cel.common.types.ref.FieldGetter;
import org.projectnessie.cel.common.types.ref.Type;
import org.projectnessie.cel.common.types.ref.TypeDescription;
import org.projectnessie.cel.common.types.ref.Val;

final class JacksonTypeDescription implements TypeDescription {

  private final JavaType javaType;
  private final String name;
  private final Type type;
  private final com.google.api.expr.v1alpha1.Type pbType;

  private volatile Map<String, JacksonFieldType> fieldTypes;

  JacksonTypeDescription(JavaType javaType) {
    this.javaType = javaType;
    this.name = javaType.getRawClass().getName();
    this.type = TypeT.newObjectTypeValue(name);
    this.pbType = com.google.api.expr.v1alpha1.Type.newBuilder().setMessageType(name).build();
  }

  void initialize(JsonSerializer<?> ser, TypeQuery typeQuery) {
    if (fieldTypes != null) {
      throw new IllegalStateException(
          String.format("Jackson type '%s' is already initialized", name));
    }

    Map<String, JacksonFieldType> fields = new HashMap<>();
    Iterator<PropertyWriter> propIter = ser.properties();
    while (propIter.hasNext()) {
      PropertyWriter pw = propIter.next();
      String n = pw.getName();
      com.google.api.expr.v1alpha1.Type fieldType;
      try {
        fieldType = findTypeForJacksonType(pw.getType(), typeQuery);
      } catch (UnsupportedPropertyTypeException e) {
        // A property CEL cannot represent is not exposed, so the rest of the bean stays usable.
        continue;
      }
      FieldGetter getter = newFieldGetter(pw, n);

      JacksonFieldType ft =
          new JacksonFieldType(fieldType, target -> getter.getFrom(target) != null, getter, pw);
      fields.put(n, ft);
    }
    fieldTypes = Map.copyOf(fields);
  }

  boolean initialized() {
    return fieldTypes != null;
  }

  @FunctionalInterface
  interface TypeQuery {
    com.google.api.expr.v1alpha1.Type getType(JavaType javaType);
  }

  com.google.api.expr.v1alpha1.Type findTypeForJacksonType(JavaType type, TypeQuery typeQuery) {
    Class<?> rawClass = type.getRawClass();
    if (rawClass == Object.class || Val.class.isAssignableFrom(rawClass)) {
      // Untyped values and CEL values are adapted at runtime, like `Object[]` elements.
      return Checked.checkedDyn;
    } else if (rawClass == boolean.class || rawClass == Boolean.class) {
      return Checked.checkedBool;
    } else if (rawClass == long.class
        || rawClass == Long.class
        || rawClass == int.class
        || rawClass == Integer.class
        || rawClass == short.class
        || rawClass == Short.class
        || rawClass == byte.class
        || rawClass == Byte.class) {
      return Checked.checkedInt;
    } else if (rawClass == ULong.class) {
      return Checked.checkedUint;
    } else if (rawClass == byte[].class || rawClass == ByteString.class) {
      return Checked.checkedBytes;
    } else if (rawClass == double.class
        || rawClass == Double.class
        || rawClass == float.class
        || rawClass == Float.class) {
      return Checked.checkedDouble;
    } else if (rawClass == String.class) {
      return Checked.checkedString;
    } else if (rawClass == Duration.class || rawClass == java.time.Duration.class) {
      return Checked.checkedDuration;
    } else if (rawClass == Timestamp.class
        || Instant.class.isAssignableFrom(rawClass)
        || ZonedDateTime.class.isAssignableFrom(rawClass)) {
      return Checked.checkedTimestamp;
    } else if (Optional.class.isAssignableFrom(rawClass)) {
      return findTypeForJacksonType(elementType(type), typeQuery);
    } else if (rawClass.isArray()) {
      Class<?> componentType = rawClass.getComponentType();
      if (componentType.isPrimitive()
          && componentType != int.class
          && componentType != long.class
          && componentType != double.class) {
        throw new UnsupportedPropertyTypeException(
            String.format("Unsupported Java array type '%s'", rawClass.getTypeName()));
      }
      return Decls.newListType(findTypeForJacksonType(elementType(type), typeQuery));
    } else if (Map.class.isAssignableFrom(rawClass)) {
      // Check the key before descending, so an unsupported key does not register a stray type.
      if (!isSupportedMapKeyType(type.getKeyType())) {
        throw new UnsupportedPropertyTypeException(
            String.format("Unsupported CEL map key type for Java type '%s'", type.getKeyType()));
      }
      com.google.api.expr.v1alpha1.Type keyType =
          findTypeForJacksonType(type.getKeyType(), typeQuery);
      com.google.api.expr.v1alpha1.Type valueType =
          findTypeForJacksonType(type.getContentType(), typeQuery);
      return Decls.newMapType(keyType, valueType);
    } else if (Collection.class.isAssignableFrom(rawClass)) {
      com.google.api.expr.v1alpha1.Type valueType =
          findTypeForJacksonType(elementType(type), typeQuery);
      return Decls.newListType(valueType);
    } else if (type.isEnumType()) {
      return typeQuery.getType(type);
    } else {
      com.google.api.expr.v1alpha1.Type t = typeQuery.getType(type);
      if (t == null) {
        throw new UnsupportedOperationException(String.format("Unsupported Java Type '%s'", type));
      }
      return t;
    }
  }

  private static boolean isSupportedMapKeyType(JavaType keyType) {
    if (keyType == null) {
      return false;
    }
    Class<?> rawClass = keyType.getRawClass();
    return rawClass == boolean.class
        || rawClass == Boolean.class
        || rawClass == long.class
        || rawClass == Long.class
        || rawClass == int.class
        || rawClass == Integer.class
        || rawClass == short.class
        || rawClass == Short.class
        || rawClass == byte.class
        || rawClass == Byte.class
        || rawClass == ULong.class
        || rawClass == String.class
        || keyType.isEnumType();
  }

  /** A property type that CEL cannot represent, so the property is not exposed. */
  private static final class UnsupportedPropertyTypeException extends IllegalArgumentException {
    UnsupportedPropertyTypeException(String message) {
      super(message);
    }
  }

  private JavaType elementType(JavaType type) {
    JavaType elementType = type.getContentType();
    if (elementType == null && type.containedTypeCount() > 0) {
      elementType = type.containedType(0);
    }
    if (elementType == null) {
      throw new UnsupportedOperationException(
          String.format("Unsupported Java Type '%s' without element type", type));
    }
    return elementType;
  }

  private static FieldGetter newFieldGetter(PropertyWriter propertyWriter, String property) {
    if (!(propertyWriter instanceof BeanPropertyWriter beanPropertyWriter)) {
      return target -> {
        throw new UnsupportedOperationException(
            String.format(
                "Unknown property-writer '%s' for property '%s'",
                propertyWriter.getClass().getName(), property));
      };
    }

    if (propertyWriter.getClass() == BeanPropertyWriter.class) {
      FieldGetter directGetter = newDirectGetter(beanPropertyWriter);
      if (directGetter != null) {
        return directGetter;
      }
    }

    return target -> {
      try {
        return beanPropertyWriter.get(containedObject(target));
      } catch (Exception e) {
        throw getterFailure(e);
      }
    };
  }

  private static FieldGetter newDirectGetter(BeanPropertyWriter propertyWriter) {
    AnnotatedMember annotatedMember = propertyWriter.getMember();
    Member member = annotatedMember != null ? annotatedMember.getMember() : null;
    try {
      MethodHandle getter;
      if (member instanceof Method method) {
        getter = MethodHandles.lookup().unreflect(method);
      } else if (member instanceof Field field) {
        getter = MethodHandles.lookup().unreflectGetter(field);
      } else {
        return null;
      }
      MethodHandle objectGetter = getter.asType(MethodType.methodType(Object.class, Object.class));
      return target -> invokeGetter(objectGetter, containedObject(target));
    } catch (IllegalAccessException | RuntimeException e) {
      return null;
    }
  }

  private static Object invokeGetter(MethodHandle getter, Object target) {
    try {
      return (Object) getter.invokeExact(target);
    } catch (Throwable e) {
      throw getterFailure(e);
    }
  }

  /**
   * Wraps the exception of a getter, which evaluation reports as a CEL error. An aborted operation
   * and a JVM error are thrown unchanged, because an expression must not hide them.
   */
  private static RuntimeException getterFailure(Throwable failure) {
    Throwable cause =
        failure instanceof InvocationTargetException && failure.getCause() != null
            ? failure.getCause()
            : failure;
    if (cause instanceof OperationAbortedException aborted) {
      throw aborted;
    }
    if (cause instanceof Error error) {
      throw error;
    }
    return new RuntimeException(failure);
  }

  /**
   * Returns the object whose property is read. A selection such as {@code x.optional.name} passes
   * the {@code Optional}, although its checked type is the type of the contained object.
   */
  private static Object containedObject(Object target) {
    return target instanceof Optional<?> optional ? optional.orElse(null) : target;
  }

  Type type() {
    return type;
  }

  com.google.api.expr.v1alpha1.Type pbType() {
    return pbType;
  }

  JacksonFieldType fieldType(String fieldName) {
    Map<String, JacksonFieldType> fields = fieldTypes;
    if (fields == null) {
      throw new IllegalStateException(String.format("Jackson type '%s' is not initialized", name));
    }
    return fields.get(fieldName);
  }

  @Override
  public String name() {
    return name;
  }

  @Override
  public Class<?> reflectType() {
    return javaType.getRawClass();
  }
}
