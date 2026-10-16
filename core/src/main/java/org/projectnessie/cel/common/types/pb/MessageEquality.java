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

import static org.projectnessie.cel.common.types.pb.PbTypeDescription.anyPayload;
import static org.projectnessie.cel.common.types.pb.PbTypeDescription.anyPayloadTypeName;
import static org.projectnessie.cel.common.types.pb.PbTypeDescription.isAny;
import static org.projectnessie.cel.common.types.pb.PbTypeDescription.unpackAny;

import com.google.protobuf.Descriptors.EnumValueDescriptor;
import com.google.protobuf.Descriptors.FieldDescriptor;
import com.google.protobuf.Message;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.projectnessie.cel.internal.OperationCheckpoints;
import org.projectnessie.cel.internal.OperationController;

/**
 * Compares Protobuf messages as the CEL language definition requires. Unlike {@link
 * Message#equals(Object)}, {@code NaN} is not equal to itself, and {@code google.protobuf.Any}
 * fields are unpacked. Messages can also have descriptors from different descriptor pools.
 */
final class MessageEquality {

  private static final int MAX_ANY_DEPTH = 100;

  /** Knows the types of messages in {@code Any} fields, can be {@code null}. */
  private final Db db;

  private final OperationController controller = OperationCheckpoints.currentController();
  private int anyDepth;

  private MessageEquality(Db db) {
    this.db = db;
  }

  static boolean equal(Db db, Message left, Message right) {
    return new MessageEquality(db).messagesEqual(left, right);
  }

  private boolean messagesEqual(Message left, Message right) {
    controller.checkpoint();
    if (left.getDescriptorForType() != right.getDescriptorForType()
        && !left.getDescriptorForType()
            .getFullName()
            .equals(right.getDescriptorForType().getFullName())) {
      return false;
    }
    if (isAny(left) && isAny(right)) {
      return anysEqual(left, right);
    }
    // Both maps are sorted by field number.
    Map<FieldDescriptor, Object> leftFields = left.getAllFields();
    Map<FieldDescriptor, Object> rightFields = right.getAllFields();
    if (leftFields.size() != rightFields.size()) {
      return false;
    }
    Iterator<Map.Entry<FieldDescriptor, Object>> rightIterator = rightFields.entrySet().iterator();
    for (Map.Entry<FieldDescriptor, Object> leftField : leftFields.entrySet()) {
      Map.Entry<FieldDescriptor, Object> rightField = rightIterator.next();
      if (!fieldsEqual(
          leftField.getKey(), leftField.getValue(), rightField.getKey(), rightField.getValue())) {
        return false;
      }
    }
    return left.getUnknownFields().equals(right.getUnknownFields());
  }

  private boolean anysEqual(Message left, Message right) {
    if (db != null && anyDepth < MAX_ANY_DEPTH) {
      if (unpackAny(db, left) instanceof Message leftPayload
          && unpackAny(db, right) instanceof Message rightPayload) {
        anyDepth++;
        boolean equal = messagesEqual(leftPayload, rightPayload);
        anyDepth--;
        return equal;
      }
    }
    // The type is unknown or the content is invalid.
    return anyPayloadTypeName(left).equals(anyPayloadTypeName(right))
        && anyPayload(left).equals(anyPayload(right));
  }

  private boolean fieldsEqual(
      FieldDescriptor leftField, Object left, FieldDescriptor rightField, Object right) {
    if (leftField != rightField
        && (leftField.getNumber() != rightField.getNumber()
            || leftField.getJavaType() != rightField.getJavaType()
            || leftField.isRepeated() != rightField.isRepeated()
            || leftField.isMapField() != rightField.isMapField())) {
      return false;
    }
    if (leftField.isMapField()) {
      return mapsEqual((List<?>) left, (List<?>) right);
    }
    if (leftField.isRepeated()) {
      List<?> leftList = (List<?>) left;
      List<?> rightList = (List<?>) right;
      if (leftList.size() != rightList.size()) {
        return false;
      }
      Iterator<?> rightIterator = rightList.iterator();
      for (Object leftElement : leftList) {
        controller.checkpoint();
        if (!valuesEqual(leftField, leftElement, rightIterator.next())) {
          return false;
        }
      }
      return true;
    }
    return valuesEqual(leftField, left, right);
  }

  private boolean mapsEqual(List<?> left, List<?> right) {
    Map<Object, Message> leftEntries = entriesByKey(left);
    Map<Object, Message> rightEntries = entriesByKey(right);
    if (leftEntries.size() != rightEntries.size()) {
      return false;
    }
    for (Map.Entry<Object, Message> leftEntry : leftEntries.entrySet()) {
      controller.checkpoint();
      Message rightEntry = rightEntries.get(leftEntry.getKey());
      if (rightEntry == null
          || !valuesEqual(
              entryField(rightEntry, 2),
              entryValue(leftEntry.getValue(), 2),
              entryValue(rightEntry, 2))) {
        return false;
      }
    }
    return true;
  }

  private Map<Object, Message> entriesByKey(List<?> entries) {
    Map<Object, Message> byKey = new HashMap<>(entries.size() * 4 / 3 + 1);
    for (Object entry : entries) {
      controller.checkpoint();
      byKey.put(entryValue((Message) entry, 1), (Message) entry);
    }
    return byKey;
  }

  private static FieldDescriptor entryField(Message entry, int number) {
    return entry.getDescriptorForType().findFieldByNumber(number);
  }

  private static Object entryValue(Message entry, int number) {
    return entry.getField(entryField(entry, number));
  }

  private boolean valuesEqual(FieldDescriptor field, Object left, Object right) {
    return switch (field.getJavaType()) {
      case DOUBLE -> ((Double) left).doubleValue() == (Double) right;
      case FLOAT -> ((Float) left).floatValue() == (Float) right;
      case ENUM -> enumNumber(left) == enumNumber(right);
      case MESSAGE -> messagesEqual((Message) left, (Message) right);
      default -> left.equals(right);
    };
  }

  private static int enumNumber(Object value) {
    return value instanceof EnumValueDescriptor enumValue
        ? enumValue.getNumber()
        : ((Number) value).intValue();
  }
}
