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
import com.fasterxml.jackson.databind.ser.PropertyWriter;
import com.google.api.expr.v1alpha1.Type;
import java.util.List;
import java.util.Optional;
import org.projectnessie.cel.common.types.ref.FieldGetter;
import org.projectnessie.cel.common.types.ref.FieldTester;
import org.projectnessie.cel.common.types.ref.FieldType;

final class JacksonFieldType extends FieldType {

  private final PropertyWriter propertyWriter;
  private final boolean requiresAdaptation;

  JacksonFieldType(
      Type type, FieldTester isSet, FieldGetter getFrom, PropertyWriter propertyWriter) {
    super(type, isSet, getFrom);
    this.propertyWriter = propertyWriter;
    this.requiresAdaptation = requiresAdaptation(propertyWriter.getType());
  }

  PropertyWriter propertyWriter() {
    return propertyWriter;
  }

  /**
   * Returns whether this property's Java type contains a Java enum (as a list or array element, map
   * key, or map value), an {@code Optional} at any level, or a set of numbers narrower than {@code
   * Long}/{@code Double}. CEL values for those exist only through adaptation: enums become
   * ordinals, empty optionals become null, and set membership compares CEL numbers.
   */
  boolean requiresAdaptation() {
    return requiresAdaptation;
  }

  private static boolean requiresAdaptation(JavaType type) {
    if (type == null) {
      return false;
    }
    if (type.isEnumType()
        || type.isReferenceType()
        || Optional.class.isAssignableFrom(type.getRawClass())
        || (type.isMapLikeType() && type.getKeyType() != null && type.getKeyType().isEnumType())
        || (type.isCollectionLikeType()
            && !List.class.isAssignableFrom(type.getRawClass())
            && isNarrowNumber(type.getContentType()))) {
      return true;
    }
    return requiresAdaptation(type.getContentType());
  }

  /**
   * Exact sets must hold the canonical boxed type ({@code Long} for CEL int, {@code Double} for CEL
   * double) so that a hash miss is definitive; a set of narrower numbers needs adaptation.
   */
  private static boolean isNarrowNumber(JavaType type) {
    if (type == null) {
      return false;
    }
    Class<?> raw = type.getRawClass();
    return raw == Byte.class || raw == Short.class || raw == Integer.class || raw == Float.class;
  }
}
