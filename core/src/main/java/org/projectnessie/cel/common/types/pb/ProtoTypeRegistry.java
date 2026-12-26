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

import static org.projectnessie.cel.common.types.BoolT.BoolType;
import static org.projectnessie.cel.common.types.BoolT.True;
import static org.projectnessie.cel.common.types.BytesT.BytesType;
import static org.projectnessie.cel.common.types.DoubleT.DoubleType;
import static org.projectnessie.cel.common.types.DurationT.DurationType;
import static org.projectnessie.cel.common.types.Err.newErr;
import static org.projectnessie.cel.common.types.Err.noSuchField;
import static org.projectnessie.cel.common.types.Err.rangeError;
import static org.projectnessie.cel.common.types.Err.throwErrorAsIllegalStateException;
import static org.projectnessie.cel.common.types.Err.unknownType;
import static org.projectnessie.cel.common.types.Err.unsupportedRefValConversionErr;
import static org.projectnessie.cel.common.types.IntT.IntType;
import static org.projectnessie.cel.common.types.IntT.intOf;
import static org.projectnessie.cel.common.types.ListT.ListType;
import static org.projectnessie.cel.common.types.MapT.MapType;
import static org.projectnessie.cel.common.types.NullT.NullType;
import static org.projectnessie.cel.common.types.StringT.StringType;
import static org.projectnessie.cel.common.types.StringT.stringOf;
import static org.projectnessie.cel.common.types.TimestampT.TimestampType;
import static org.projectnessie.cel.common.types.TypeT.TypeType;
import static org.projectnessie.cel.common.types.TypeT.newObjectTypeValue;
import static org.projectnessie.cel.common.types.UintT.UintType;
import static org.projectnessie.cel.common.types.UintT.uintOf;
import static org.projectnessie.cel.common.types.pb.Db.collectFileDescriptorSet;
import static org.projectnessie.cel.common.types.pb.Db.newDb;
import static org.projectnessie.cel.common.types.pb.DefaultTypeAdapter.maybeUnwrapValue;
import static org.projectnessie.cel.common.types.pb.FileDescription.newFileDescription;
import static org.projectnessie.cel.common.types.pb.PbObjectT.newObject;
import static org.projectnessie.cel.common.types.pb.PbTypeDescription.typeNameFromMessage;
import static org.projectnessie.cel.common.types.pb.PbTypeDescription.unpackAny;
import static org.projectnessie.cel.common.types.pb.PbTypeDescription.unwrap;
import static org.projectnessie.cel.common.types.ref.TypeAdapterSupport.standardNativeToValue;

import com.google.api.expr.v1alpha1.Type;
import com.google.protobuf.Any;
import com.google.protobuf.BoolValue;
import com.google.protobuf.ByteString;
import com.google.protobuf.BytesValue;
import com.google.protobuf.Descriptors.Descriptor;
import com.google.protobuf.Descriptors.EnumDescriptor;
import com.google.protobuf.Descriptors.EnumValueDescriptor;
import com.google.protobuf.Descriptors.FieldDescriptor;
import com.google.protobuf.Descriptors.FieldDescriptor.JavaType;
import com.google.protobuf.Descriptors.FileDescriptor;
import com.google.protobuf.DoubleValue;
import com.google.protobuf.Duration;
import com.google.protobuf.DynamicMessage;
import com.google.protobuf.Empty;
import com.google.protobuf.FieldMask;
import com.google.protobuf.FloatValue;
import com.google.protobuf.Int32Value;
import com.google.protobuf.Int64Value;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.ListValue;
import com.google.protobuf.MapEntry;
import com.google.protobuf.Message;
import com.google.protobuf.Message.Builder;
import com.google.protobuf.StringValue;
import com.google.protobuf.Struct;
import com.google.protobuf.Timestamp;
import com.google.protobuf.UInt32Value;
import com.google.protobuf.UInt64Value;
import com.google.protobuf.UninitializedMessageException;
import com.google.protobuf.Value;
import com.google.protobuf.WireFormat;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import org.projectnessie.cel.OperationAbortedException;
import org.projectnessie.cel.common.ULong;
import org.projectnessie.cel.common.types.BoolT;
import org.projectnessie.cel.common.types.DoubleT;
import org.projectnessie.cel.common.types.IntT;
import org.projectnessie.cel.common.types.IteratorT;
import org.projectnessie.cel.common.types.MapT;
import org.projectnessie.cel.common.types.NullT;
import org.projectnessie.cel.common.types.TypeT;
import org.projectnessie.cel.common.types.Types;
import org.projectnessie.cel.common.types.UintT;
import org.projectnessie.cel.common.types.ref.FieldGetter;
import org.projectnessie.cel.common.types.ref.FieldTester;
import org.projectnessie.cel.common.types.ref.FieldType;
import org.projectnessie.cel.common.types.ref.StandardScalarFieldProvider;
import org.projectnessie.cel.common.types.ref.StandardScalarTypeAdapter;
import org.projectnessie.cel.common.types.ref.TypeAdapterSupport;
import org.projectnessie.cel.common.types.ref.TypeEnum;
import org.projectnessie.cel.common.types.ref.TypeRegistry;
import org.projectnessie.cel.common.types.ref.Val;
import org.projectnessie.cel.common.types.traits.Lister;
import org.projectnessie.cel.common.types.traits.Trait;
import org.projectnessie.cel.internal.OperationCheckpoints;

/**
 * CEL type registry and value adapter for generated and dynamic Protocol Buffer messages.
 *
 * <p>A registry supplies protobuf message and enum declarations to the checker, creates protobuf
 * values for CEL object literals, and adapts protobuf messages for evaluation. {@link
 * #newRegistry(Message...)} includes CEL standard runtime types and protobuf well-known types. Pass
 * representative default message instances to register application schemas and their transitive
 * descriptor dependencies.
 *
 * <p>Ordinary application message descriptors initially use {@link
 * com.google.protobuf.DynamicMessage}; recognized protobuf well-known types use their canonical
 * generated representations. Registering an application generated message binds that Java
 * representation for new values and enables generated field access where available. {@link #copy()}
 * preserves the current binding in independent mutable registry state, so later registration in one
 * copy does not affect another.
 *
 * <p>Complete registration before sharing a registry with concurrent compilation or evaluation
 * callers. Concurrent evaluation may populate internal field-access caches, but registration and
 * copying are configuration operations and must not race with other registry access.
 *
 * <p>{@link #newExactAggregateRegistry(Message...)} is an explicit optimization contract for
 * supported protobuf aggregate fields. The ordinary registry remains the general-purpose choice;
 * callers must not assume that a particular expression or field uses an optimized evaluator.
 */
public class ProtoTypeRegistry
    implements TypeRegistry, StandardScalarTypeAdapter, StandardScalarFieldProvider {
  private static final ProtoTypeRegistry DEFAULT_REGISTRY = newDefaultRegistry();

  private final Map<String, org.projectnessie.cel.common.types.ref.Type> revTypeMap;
  private final Map<String, Map<String, FieldType>> fieldTypeCache;
  private final Db pbdb;

  ProtoTypeRegistry(Map<String, org.projectnessie.cel.common.types.ref.Type> revTypeMap, Db pbdb) {
    this.revTypeMap = revTypeMap;
    this.fieldTypeCache = new ConcurrentHashMap<>();
    this.pbdb = pbdb;
  }

  /**
   * Creates a general-purpose registry and registers the supplied message schemas.
   *
   * <p>Each message registers its file descriptor and all transitive file dependencies. The
   * instances also select the generated or dynamic Java representation used for their message
   * types.
   *
   * @param types representative protobuf messages; an empty array creates a registry containing the
   *     standard and well-known types
   * @return an independent mutable registry
   * @throws NullPointerException if {@code types} or an element is null
   */
  public static ProtoTypeRegistry newRegistry(Message... types) {
    ProtoTypeRegistry p = DEFAULT_REGISTRY.copy();
    for (Message msgType : types) {
      p.registerMessage(msgType);
    }
    return p;
  }

  /**
   * Returns an opt-in protobuf registry whose supported aggregate fields expose certified exact
   * Java representations.
   *
   * <p>The returned registry remains a {@link ProtoTypeRegistry}. Unsupported aggregate fields and
   * all scalar fields retain the default protobuf behavior. Registration and representation binding
   * otherwise follow {@link #newRegistry(Message...)}.
   *
   * @param types representative protobuf messages to register
   * @return an independent registry with exact aggregate adaptation enabled
   * @throws NullPointerException if {@code types} or an element is null
   */
  public static TypeRegistry newExactAggregateRegistry(Message... types) {
    ProtoTypeRegistry p =
        new ExactProtoTypeRegistry(
            new HashMap<>(DEFAULT_REGISTRY.revTypeMap), DEFAULT_REGISTRY.pbdb.copy());
    for (Message msgType : types) {
      p.registerMessage(msgType);
    }
    return p;
  }

  private static ProtoTypeRegistry newDefaultRegistry() {
    ProtoTypeRegistry p = new ProtoTypeRegistry(new HashMap<>(), newDb());
    p.registerType(
        BoolType,
        BytesType,
        DoubleType,
        DurationType,
        IntType,
        ListType,
        MapType,
        NullType,
        StringType,
        TimestampType,
        TypeType,
        UintType);

    Set<FileDescriptor> pbDescriptors =
        new LinkedHashSet<>(
            Arrays.asList(
                DoubleValue.getDescriptor().getFile(),
                Empty.getDescriptor().getFile(),
                FieldMask.getDescriptor().getFile(),
                Timestamp.getDescriptor().getFile(),
                UInt64Value.getDescriptor().getFile(),
                Any.getDescriptor().getFile(),
                com.google.protobuf.NullValue.getDescriptor().getFile(),
                Struct.getDescriptor().getFile(),
                StringValue.getDescriptor().getFile(),
                ListValue.getDescriptor().getFile(),
                BytesValue.getDescriptor().getFile(),
                Value.getDescriptor().getFile(),
                // TODO Struct.FieldsEntry.getDescriptor().getFile(),
                Int32Value.getDescriptor().getFile(),
                UInt32Value.getDescriptor().getFile(),
                Duration.getDescriptor().getFile(),
                FloatValue.getDescriptor().getFile(),
                BoolValue.getDescriptor().getFile(),
                Int64Value.getDescriptor().getFile()));
    for (FileDescriptor fDesc : pbDescriptors) {
      FileDescription fd = FileDescription.newFileDescription(fDesc);
      p.registerAllTypes(fd);
    }

    // This block ensures that the well-known protobuf types are registered by default.
    for (FileDescription fd : p.pbdb.fileDescriptions()) {
      p.registerAllTypes(fd);
    }
    return p;
  }

  /**
   * Creates a registry without CEL runtime type registrations.
   *
   * <p>This advanced factory still has an isolated descriptor database initialized with protobuf
   * well-known descriptors. Prefer {@link #newRegistry(Message...)} unless building the complete
   * runtime type catalog explicitly.
   *
   * @return an independent mutable registry
   */
  public static ProtoTypeRegistry newEmptyRegistry() {
    return new ProtoTypeRegistry(new HashMap<>(), newDb());
  }

  /**
   * Copies the current registry into independent mutable state.
   *
   * <p>The copy retains registered runtime types, descriptors, and current generated/dynamic
   * representation bindings. Later registrations and field caches are isolated.
   *
   * @return an independent registry copy
   */
  @Override
  public ProtoTypeRegistry copy() {
    return newCopy(new HashMap<>(this.revTypeMap), pbdb.copy());
  }

  ProtoTypeRegistry newCopy(
      Map<String, org.projectnessie.cel.common.types.ref.Type> copiedTypes, Db copiedDb) {
    return new ProtoTypeRegistry(copiedTypes, copiedDb);
  }

  /**
   * Registers a protobuf message or CEL runtime type.
   *
   * @param t a {@link Message} or {@link org.projectnessie.cel.common.types.ref.Type}
   * @throws RuntimeException if the value has another type
   * @throws NullPointerException if {@code t} is null
   */
  @Override
  public void register(Object t) {
    if (t instanceof Message) {
      registerMessage((Message) t);
    } else if (t instanceof org.projectnessie.cel.common.types.ref.Type) {
      registerType((org.projectnessie.cel.common.types.ref.Type) t);
    } else {
      throw new RuntimeException(String.format("unsupported type: %s", t.getClass().getName()));
    }
  }

  /**
   * Resolves a registered protobuf enum constant.
   *
   * @param enumName fully qualified protobuf enum-constant name
   * @return its numeric value as a CEL integer, or a CEL error if unknown
   */
  @Override
  public Val enumValue(String enumName) {
    EnumValueDescription enumVal = pbdb.describeEnum(enumName);
    if (enumVal == null) {
      return newErr("unknown enum name '%s'", enumName);
    }
    return intOf(enumVal.value());
  }

  /**
   * Resolves checked type and runtime access metadata for a protobuf field.
   *
   * <p>The returned metadata supports both generated and descriptor-based access according to the
   * representation currently bound to this registry.
   *
   * @param messageType fully qualified registered protobuf message name
   * @param fieldName protobuf source field name or qualified extension name
   * @return field metadata, or {@code null} if the message type or field is unknown
   */
  @Override
  public FieldType findFieldType(String messageType, String fieldName) {
    Map<String, FieldType> messageFields = fieldTypeCache.get(messageType);
    if (messageFields == null) {
      Map<String, FieldType> newFields = new ConcurrentHashMap<>();
      Map<String, FieldType> existing = fieldTypeCache.putIfAbsent(messageType, newFields);
      messageFields = existing != null ? existing : newFields;
    }
    FieldType fieldType = messageFields.get(fieldName);
    if (fieldType != null) {
      return fieldType;
    }
    FieldType loaded = loadFieldType(messageType, fieldName);
    if (loaded == null) {
      return null;
    }
    FieldType existing = messageFields.putIfAbsent(fieldName, loaded);
    return existing != null ? existing : loaded;
  }

  private FieldType loadFieldType(String messageType, String fieldName) {
    FieldDescription field = findFieldDescription(messageType, fieldName);
    if (field == null) {
      return null;
    }
    FieldTester descriptorTester = field::hasField;
    FieldGetter descriptorGetter = descriptorValueGetter(field);
    PbTypeDescription type = pbdb.describeType(messageType);
    FieldGetter generatedGetter = type != null ? GeneratedFieldAccessor.create(type, field) : null;
    FieldGetter objectGetter = generatedGetter;
    if (objectGetter == null && type != null) {
      objectGetter = GeneratedFieldAccessor.createForObject(type, field);
    }
    FieldTester generatedTester =
        type != null ? GeneratedFieldAccessor.createTester(type, field) : null;
    FieldTester tester = descriptorTester;
    if (generatedTester != null) {
      Class<?> generatedType = type.reflectType();
      tester =
          target ->
              generatedType.isInstance(target)
                  ? generatedTester.isSet(target)
                  : field.hasField(target);
    }
    FieldGetter getter =
        generatedGetter != null
            ? bindGeneratedGetter(type, field, generatedGetter, tester, descriptorGetter)
            : descriptorGetter;
    FieldGetter optimizedObjectGetter =
        objectGetter != null
            ? bindGeneratedGetter(type, field, objectGetter, tester, descriptorGetter)
            : null;
    return new ProtoFieldType(
        field.checkedType(), tester, getter, generatedTester, optimizedObjectGetter);
  }

  private FieldGetter bindGeneratedGetter(
      PbTypeDescription type,
      FieldDescription field,
      FieldGetter generatedGetter,
      FieldTester tester,
      FieldGetter descriptorGetter) {
    Class<?> generatedType = type.reflectType();
    if (field.isWrapper() && !field.descriptor().isRepeated()) {
      return target ->
          generatedType.isInstance(target)
              ? !tester.isSet(target)
                  ? com.google.protobuf.NullValue.NULL_VALUE
                  : generatedGetter.getFrom(target)
              : field.getField(target, this);
    }
    UnaryOperator<Object> normalizer = generatedValueNormalizer(field);
    if (normalizer == null) {
      return target ->
          generatedType.isInstance(target)
              ? generatedGetter.getFrom(target)
              : descriptorGetter.getFrom(target);
    }
    return target ->
        generatedType.isInstance(target)
            ? normalizer.apply(generatedGetter.getFrom(target))
            : descriptorGetter.getFrom(target);
  }

  /**
   * Returns how values from a field's generated accessor are normalized, or {@code null} when they
   * are already in their CEL Java representation. Decided once per field, not per read.
   */
  UnaryOperator<Object> generatedValueNormalizer(FieldDescription field) {
    return field.generatedValueNeedsAdaptation()
        ? value -> field.adaptGeneratedValue(value, this)
        : null;
  }

  /** Returns a getter that reads a field through protobuf reflection and normalizes the value. */
  FieldGetter descriptorValueGetter(FieldDescription field) {
    return target -> field.getField(target, this);
  }

  FieldType findFieldTypeForObjectAccess(
      String messageType, String fieldName, boolean presenceTest) {
    FieldType fieldType = findFieldType(messageType, fieldName);
    if (!(fieldType instanceof ProtoFieldType protoFieldType)) {
      return null;
    }
    return presenceTest
        ? protoFieldType.objectPresenceFieldType
        : protoFieldType.objectGetterFieldType;
  }

  FieldDescription findFieldDescription(String messageType, String fieldName) {
    PbTypeDescription msgType = pbdb.describeType(messageType);
    if (msgType == null) {
      return null;
    }
    FieldDescription field = msgType.fieldByName(fieldName);
    if (field == null) {
      field = pbdb.describeExtension(messageType, fieldName);
    }
    return field;
  }

  /**
   * Resolves a registered CEL type, protobuf enum constant, or extension identifier.
   *
   * @param identName identifier to resolve
   * @return the runtime type/value, or {@code null} if the identifier is unknown
   */
  @Override
  public Val findIdent(String identName) {
    org.projectnessie.cel.common.types.ref.Type t = revTypeMap.get(identName);
    if (t != null) {
      return t;
    }
    EnumValueDescription enumVal = pbdb.describeEnum(identName);
    if (enumVal != null) {
      return intOf(enumVal.value());
    }
    if (pbdb.describeExtension(identName) != null) {
      return stringOf(identName);
    }
    return null;
  }

  /**
   * Resolves a registered protobuf message as a checked CEL type value.
   *
   * @param typeName fully qualified protobuf message name
   * @return the checked type value, or {@code null} if the message type is unknown
   */
  @Override
  public Type findType(String typeName) {
    if (pbdb.describeType(typeName) == null) {
      return null;
    }
    if (!typeName.isEmpty() && typeName.charAt(0) == '.') {
      typeName = typeName.substring(1);
    }
    return Type.newBuilder().setType(Type.newBuilder().setMessageType(typeName)).build();
  }

  /**
   * Constructs a registered protobuf message from CEL field values.
   *
   * <p>Field values are converted according to their protobuf descriptors. CEL null clears
   * supported singular message fields and is pruned from supported repeated/map well-known message
   * values according to protobuf conversion rules.
   *
   * @param typeName fully qualified registered protobuf message name
   * @param fields protobuf source field names and CEL values
   * @return the constructed protobuf-backed CEL object, or a CEL error for an unknown type, field,
   *     or invalid field conversion
   */
  @Override
  public Val newValue(String typeName, Map<String, Val> fields) {
    PbTypeDescription td = pbdb.describeType(typeName);
    if (td == null) {
      return unknownType(typeName);
    }
    Builder builder = td.newMessageBuilder();
    Val err = newValueSetFields(fields, td, builder);
    if (err != null) {
      return err;
    }
    Message msg;
    try {
      msg = builder.build();
    } catch (UninitializedMessageException e) {
      return newErr(e, "invalid message of type '%s': %s", typeName, e.getMessage());
    }
    return nativeToValue(msg);
  }

  private Val newValueSetFields(Map<String, Val> fields, PbTypeDescription td, Builder builder) {
    Map<String, FieldDescription> fieldMap = td.fieldMap();
    for (Entry<String, Val> nv : fields.entrySet()) {
      String name = nv.getKey();
      FieldDescription field = fieldMap.get(name);
      if (field == null) {
        return noSuchField(name);
      }

      FieldDescriptor pbDesc = field.descriptor();
      if (nv.getValue() == org.projectnessie.cel.common.types.NullT.NullValue
          && isNullClearedField(pbDesc)) {
        continue;
      }

      try {
        Object value;
        if (pbDesc.isMapField() && nv.getValue() instanceof MapT map) {
          value = toProtoMapStructure(field, map);
        } else {
          value = toNativeFieldValue(nv.getValue(), field);
          if (value.getClass().isArray()) {
            value = Arrays.asList((Object[]) value);
          }

          if (pbDesc.getJavaType() == JavaType.ENUM) {
            value = intToProtoEnumValues(field, value);
          }

          if (pbDesc.isMapField()) {
            value = toProtoMapStructure(pbDesc, value);
          } else if (pbDesc.getJavaType() == JavaType.MESSAGE) {
            if (value instanceof List<?> elements) {
              List<Object> converted = new ArrayList<>(elements.size());
              var controller = OperationCheckpoints.currentController();
              for (Object element : elements) {
                controller.checkpoint();
                converted.add(withFieldDescriptor(element, pbDesc));
              }
              value = converted;
            } else {
              value = withFieldDescriptor(value, pbDesc);
            }
          }
        }

        builder.setField(pbDesc, value);
      } catch (OperationAbortedException e) {
        throw e;
      } catch (RuntimeException e) {
        return newErr(e, "invalid value for field '%s': %s", name, e.getMessage());
      }
    }
    return null;
  }

  private Object toNativeFieldValue(Val value, FieldDescription field) {
    FieldDescriptor fieldDesc = field.descriptor();
    if (fieldDesc.isRepeated()
        && !fieldDesc.isMapField()
        && isNullPrunedMessageField(fieldDesc)
        && value instanceof Lister) {
      return toNativeRepeatedFieldValue((Lister) value, fieldDesc);
    }
    if (fieldDesc.getType() == FieldDescriptor.Type.UINT32
        || fieldDesc.getType() == FieldDescriptor.Type.FIXED32) {
      if (!fieldDesc.isRepeated()) {
        return toUint32FieldValue(value);
      }
      if (value instanceof Lister list) {
        int size = list.nativeSize();
        List<Object> converted = new ArrayList<>(size);
        for (IteratorT it = list.iterator(); it.hasNext() == True; ) {
          converted.add(toUint32FieldValue(it.next()));
        }
        return converted;
      }
    }
    return valueToNative(value, field.reflectType());
  }

  private Object toNativeRepeatedFieldValue(Lister value, FieldDescriptor fieldDesc) {
    Class<?> elementType = messageNativeType(fieldDesc);
    int size = value.nativeSize();
    List<Object> converted = new ArrayList<>(size);
    var controller = OperationCheckpoints.currentController();
    for (IteratorT it = value.iterator(); it.hasNext() == True; ) {
      controller.checkpoint();
      Val element = it.next();
      if (element == NullT.NullValue && isNullPrunedMessageField(fieldDesc)) {
        continue;
      }
      converted.add(valueToNative(element, elementType));
    }
    return converted;
  }

  /**
   * Returns a message value with the descriptor instance of its field. Generated builders reject a
   * message from another descriptor pool, and dynamic messages with it are never equal to others.
   * Well-known types keep their generated classes.
   */
  private Object withFieldDescriptor(Object value, FieldDescriptor field) {
    if (field.getJavaType() != JavaType.MESSAGE || !(value instanceof Message message)) {
      return value;
    }
    Descriptor type = field.getMessageType();
    Descriptor actual = message.getDescriptorForType();
    if (actual == type
        || !actual.getFullName().equals(type.getFullName())
        || Db.isBuiltIn(type.getFile())) {
      return value;
    }
    OperationCheckpoints.beforeAllocation(message.getSerializedSize());
    try {
      return DynamicMessage.newBuilder(type)
          .mergeFrom(message.toByteString(), pbdb.extensionRegistry())
          .buildPartial();
    } catch (InvalidProtocolBufferException e) {
      throw new IllegalArgumentException(e);
    }
  }

  private static boolean isNullClearedField(FieldDescriptor field) {
    if (field.getJavaType() != JavaType.MESSAGE || field.isRepeated() || field.isMapField()) {
      return false;
    }
    Type wellKnownType = Checked.CheckedWellKnowns.get(field.getMessageType().getFullName());
    return wellKnownType == null || isNullPrunedMessageField(field);
  }

  private static boolean isNullPrunedMessageField(FieldDescriptor field) {
    if (field.getJavaType() != JavaType.MESSAGE) {
      return false;
    }
    String typeName = field.getMessageType().getFullName();
    Type wellKnownType = Checked.CheckedWellKnowns.get(typeName);
    if (wellKnownType == null) {
      return false;
    }
    return wellKnownType.hasWrapper()
        || typeName.equals("google.protobuf.Duration")
        || typeName.equals("google.protobuf.Timestamp");
  }

  private static Class<?> messageNativeType(FieldDescriptor field) {
    return switch (field.getMessageType().getFullName()) {
      case "google.protobuf.Any" -> Any.class;
      case "google.protobuf.BoolValue" -> BoolValue.class;
      case "google.protobuf.BytesValue" -> BytesValue.class;
      case "google.protobuf.DoubleValue" -> DoubleValue.class;
      case "google.protobuf.Duration" -> Duration.class;
      case "google.protobuf.FieldMask" -> FieldMask.class;
      case "google.protobuf.FloatValue" -> FloatValue.class;
      case "google.protobuf.Int32Value" -> Int32Value.class;
      case "google.protobuf.Int64Value" -> Int64Value.class;
      case "google.protobuf.ListValue" -> ListValue.class;
      case "google.protobuf.StringValue" -> StringValue.class;
      case "google.protobuf.Struct" -> Struct.class;
      case "google.protobuf.Timestamp" -> Timestamp.class;
      case "google.protobuf.UInt32Value" -> UInt32Value.class;
      case "google.protobuf.UInt64Value" -> UInt64Value.class;
      case "google.protobuf.Value" -> Value.class;
      default -> Message.class;
    };
  }

  /** Converts a CEL map directly to protobuf map entries without an intermediate Java map. */
  private Object toProtoMapStructure(FieldDescription field, MapT value) {
    FieldDescriptor fieldDesc = field.descriptor();
    Descriptor entryType = fieldDesc.getMessageType();
    FieldDescriptor keyType = field.keyType.descriptor();
    FieldDescriptor valueType = field.valueType.descriptor();
    WireFormat.FieldType keyFieldType = WireFormat.FieldType.valueOf(keyType.getType().name());
    WireFormat.FieldType valueFieldType = WireFormat.FieldType.valueOf(valueType.getType().name());
    List<MapEntry<?, ?>> entries = new ArrayList<>(value.nativeSize());

    IteratorT iterator = value.iterator();
    var controller = OperationCheckpoints.currentController();
    while (iterator.hasNext() == True) {
      controller.checkpoint();
      Val key = iterator.next();
      Val mapValue = value.find(key);
      if (mapValue == NullT.NullValue && isNullPrunedMessageField(valueType)) {
        continue;
      }

      Object nativeKey = toNativeMapEntryValue(key, keyType);
      Object nativeValue =
          withFieldDescriptor(toNativeMapEntryValue(mapValue, valueType), valueType);
      entries.add(
          MapEntry.newDefaultInstance(
              entryType, keyFieldType, nativeKey, valueFieldType, nativeValue));
    }
    return entries;
  }

  private Object toNativeMapEntryValue(Val value, FieldDescriptor field) {
    return switch (field.getType()) {
      case DOUBLE ->
          value instanceof DoubleT ? valueToDouble(value) : valueToNative(value, Double.class);
      case FLOAT -> valueToNative(value, Float.class);
      case INT64, SINT64, SFIXED64 ->
          value instanceof IntT || value instanceof UintT
              ? valueToLong(value)
              : valueToNative(value, Long.class);
      case UINT64, FIXED64 -> valueToNative(value, ULong.class).longValue();
      case INT32, SINT32, SFIXED32 -> toNativeMapInt(value);
      case UINT32, FIXED32 -> toUnsignedInt(value);
      case BOOL ->
          value instanceof BoolT ? valueToBoolean(value) : valueToNative(value, Boolean.class);
      case STRING -> valueToNative(value, String.class);
      case BYTES -> valueToNative(value, ByteString.class);
      case ENUM -> {
        if (value == NullT.NullValue) {
          if (field.getEnumType().getFullName().equals("google.protobuf.NullValue")) {
            yield 0;
          }
          throw new IllegalArgumentException("null is only valid for google.protobuf.NullValue");
        }
        yield toNativeMapInt(value);
      }
      case MESSAGE -> valueToNative(value, messageNativeType(field));
      case GROUP -> throw new IllegalArgumentException("protobuf maps cannot contain group values");
    };
  }

  private int toNativeMapInt(Val value) {
    return value instanceof IntT || value instanceof UintT
        ? valueToInt(value)
        : valueToNative(value, Integer.class);
  }

  private Integer toUint32FieldValue(Val value) {
    return toUnsignedInt(value instanceof IntT ? uintOf(value.intValue()) : value);
  }

  private int toUnsignedInt(Val value) {
    long unsigned = valueToNative(value, ULong.class).longValue();
    if (Long.compareUnsigned(unsigned, 0xffff_ffffL) > 0) {
      throwErrorAsIllegalStateException(rangeError(Long.toUnsignedString(unsigned), "uint32"));
    }
    return (int) unsigned;
  }

  /**
   * Converts {@code value}, of the map-field {@code fieldDesc} from its Java {@link Map}
   * representation to the protobuf-y {@code {@link List}<{@link MapEntry}>} representation.
   */
  @SuppressWarnings({"unchecked", "rawtypes"})
  private Object toProtoMapStructure(FieldDescriptor fieldDesc, Object value) {
    Descriptor mesgType = fieldDesc.getMessageType();
    FieldDescriptor keyType = mesgType.findFieldByNumber(1);
    FieldDescriptor valueType = mesgType.findFieldByNumber(2);
    WireFormat.FieldType keyFieldType = WireFormat.FieldType.valueOf(keyType.getType().name());
    WireFormat.FieldType valueFieldType = WireFormat.FieldType.valueOf(valueType.getType().name());
    if (value instanceof Map) {
      List newList = new ArrayList();
      var controller = OperationCheckpoints.currentController();
      for (Map.Entry e : ((Map<?, ?>) value).entrySet()) {
        controller.checkpoint();
        Object v = e.getValue();
        Object k = e.getKey();

        // TODO improve the type-A-to-B-conversion
        // if (!(k instanceof String)) {
        //   return Err.newTypeConversionError(k.getClass().getName(), String.class.getName());
        // }
        if (valueFieldType == WireFormat.FieldType.MESSAGE) {
          if (isNullNativeValue(v) && isNullPrunedMessageField(valueType)) {
            continue;
          }
          if (!(v instanceof Message)) {
            v = valueToNative(nativeToValue(v), messageNativeType(valueType));
          }
          v = withFieldDescriptor(v, valueType);
        }

        MapEntry newEntry =
            MapEntry.newDefaultInstance(mesgType, keyFieldType, k, valueFieldType, v);
        newList.add(newEntry);
      }
      value = newList;
    }

    return value;
  }

  private static boolean isNullNativeValue(Object value) {
    return value == null || value == com.google.protobuf.NullValue.NULL_VALUE;
  }

  /**
   * Converts a value of type {@link Number} to {@link EnumValueDescriptor}, also works for arrays
   * and {@link List}s containing {@link Number}s.
   */
  @SuppressWarnings({"rawtypes", "unchecked"})
  private Object intToProtoEnumValues(FieldDescription field, Object value) {
    EnumDescriptor enumType = field.descriptor().getEnumType();
    if (value instanceof Number) {
      value = enumValue(enumType, value);
    } else if (value instanceof List list) {
      List newList = new ArrayList(list.size());
      var controller = OperationCheckpoints.currentController();
      for (Object o : list) {
        controller.checkpoint();
        newList.add(enumValue(enumType, o));
      }
      value = newList;
    } else if (value.getClass().isArray()) {
      int l = Array.getLength(value);
      EnumValueDescriptor[] newArr = new EnumValueDescriptor[l];
      for (int i = 0; i < l; i++) {
        newArr[i] = enumValue(enumType, Array.get(value, i));
      }
      value = newArr;
    }
    return value;
  }

  private static EnumValueDescriptor enumValue(EnumDescriptor enumType, Object number) {
    long value = ((Number) number).longValue();
    if (value != (int) value) {
      throwErrorAsIllegalStateException(rangeError(value, "Java int"));
    }
    return enumType.findValueByNumberCreatingIfUnknown((int) value);
  }

  /**
   * Registers the contents of a protocol buffer {@link FileDescriptor}.
   *
   * <p>This method registers declarations in that file only. Use {@link #registerMessage(Message)}
   * to traverse descriptor dependencies and bind a generated or dynamic message representation.
   * Repeated equivalent registration is idempotent.
   *
   * @param fileDesc descriptor whose declarations to register
   * @throws IllegalArgumentException if the descriptor declares a runtime type name with a
   *     conflicting kind or trait set
   * @throws NullPointerException if {@code fileDesc} is null
   */
  public void registerDescriptor(FileDescriptor fileDesc) {
    Objects.requireNonNull(fileDesc, "fileDesc");
    FileDescription description = pbdb.registeredDescription(fileDesc);
    if (description == null) {
      description = newFileDescription(fileDesc);
      validateTypeRegistrations(runtimeTypes(description));
    }
    registerAllTypes(pbdb.registerDescriptor(fileDesc, description));
  }

  /**
   * Registers a protocol buffer message and all of its descriptor dependencies.
   *
   * <p>The message's default instance selects its generated or dynamic representation. Registering
   * the same schema and representation repeatedly is idempotent. Binding a different representation
   * updates this registry and invalidates the affected field-access cache.
   *
   * <p>If the new representation comes from another descriptor pool, this registry also uses the
   * descriptors of that pool for all types in the files of the message and of its dependencies.
   * These types then use dynamic messages until their generated messages are registered again.
   *
   * @param message representative generated or dynamic message
   * @throws IllegalArgumentException if the descriptor set declares a runtime type name with a
   *     conflicting kind or trait set
   * @throws NullPointerException if {@code message} is null
   */
  public void registerMessage(Message message) {
    Objects.requireNonNull(message, "message");
    String messageType = typeNameFromMessage(message);
    PbTypeDescription existingDescription = pbdb.describeType(messageType);
    Class<?> existingRepresentation =
        existingDescription != null ? existingDescription.reflectType() : null;
    Class<?> registeredRepresentation = message.getDefaultInstanceForType().getClass();
    Set<FileDescriptor> descriptors = collectFileDescriptorSet(message);
    // Protobuf compares descriptors by identity. The fields and the builder of a message must
    // therefore come from the same descriptor pool, so another pool replaces the files.
    boolean replacePool =
        existingRepresentation != null
            && existingRepresentation != registeredRepresentation
            && pbdb.isFromOtherPool(message.getDescriptorForType().getFile());
    // Build and validate each file not registered yet once, then register those descriptions.
    Map<FileDescriptor, FileDescription> descriptions = new LinkedHashMap<>();
    List<org.projectnessie.cel.common.types.ref.Type> runtimeTypes = new ArrayList<>();
    for (FileDescriptor descriptor : descriptors) {
      FileDescription description = pbdb.registeredDescription(descriptor);
      if (description == null || (replacePool && pbdb.isFromOtherPool(descriptor))) {
        description = newFileDescription(descriptor);
        runtimeTypes.addAll(runtimeTypes(description));
      }
      descriptions.put(descriptor, description);
    }
    validateTypeRegistrations(runtimeTypes);
    for (Map.Entry<FileDescriptor, FileDescription> entry : descriptions.entrySet()) {
      if (replacePool && pbdb.isFromOtherPool(entry.getKey())) {
        pbdb.replaceDescriptor(entry.getKey(), entry.getValue());
      }
      registerAllTypes(pbdb.registerDescriptor(entry.getKey(), entry.getValue()));
    }
    FileDescription fd = pbdb.registerMessage(message);
    if (replacePool) {
      fieldTypeCache.clear();
    } else if (existingRepresentation != registeredRepresentation) {
      fieldTypeCache.remove(messageType);
    }
    registerAllTypes(fd);
  }

  /**
   * Registers runtime type definitions by name.
   *
   * <p>Equivalent definitions have the same runtime kind and complete trait set and are idempotent.
   * Conflicting definitions fail before any definition from this call is installed.
   *
   * @param types runtime types to register
   * @throws IllegalArgumentException if a type name has a conflicting runtime kind or trait set
   * @throws NullPointerException if {@code types} or any element is null
   */
  @Override
  public void registerType(org.projectnessie.cel.common.types.ref.Type... types) {
    Map<String, org.projectnessie.cel.common.types.ref.Type> additions =
        validateTypeRegistrations(Arrays.asList(Objects.requireNonNull(types, "types")));
    revTypeMap.putAll(additions);
  }

  private Map<String, org.projectnessie.cel.common.types.ref.Type> validateTypeRegistrations(
      Iterable<org.projectnessie.cel.common.types.ref.Type> types) {
    Map<String, org.projectnessie.cel.common.types.ref.Type> additions = new LinkedHashMap<>();
    for (org.projectnessie.cel.common.types.ref.Type input : types) {
      Objects.requireNonNull(input, "types element");
      String typeName = Objects.requireNonNull(input.typeName(), "typeName");
      org.projectnessie.cel.common.types.ref.Type existing = additions.get(typeName);
      if (existing == null) {
        existing = revTypeMap.get(typeName);
      }
      if (existing == null) {
        additions.put(typeName, input);
        continue;
      }
      TypeRegistration existingRegistration = TypeRegistration.of(existing);
      TypeRegistration inputRegistration = TypeRegistration.of(input);
      if (existingRegistration.typeEnum != inputRegistration.typeEnum) {
        throw new IllegalArgumentException(
            String.format(
                "type registration conflict for '%s': existing kind '%s', input kind '%s'",
                typeName, existingRegistration.typeEnum, inputRegistration.typeEnum));
      }
      if (!existingRegistration.traits.equals(inputRegistration.traits)) {
        throw new IllegalArgumentException(
            String.format(
                "type registration conflict for '%s': existing traits %s, input traits %s",
                typeName, existingRegistration.traits, inputRegistration.traits));
      }
    }
    return additions;
  }

  /**
   * Converts a Java or Protocol Buffer value to a CEL value.
   *
   * <p>Registered messages become protobuf-backed CEL objects. Protobuf wrapper, JSON, timestamp,
   * duration, and {@code Any} messages are unwrapped to their CEL representations where possible.
   * Unknown protobuf types and unsupported Java inputs produce CEL error values.
   *
   * @param value value to adapt
   * @return the converted CEL value or a CEL error
   */
  @Override
  public Val nativeToValue(Object value) {
    if (value instanceof Message v) {
      Object payload = unpackAny(pbdb, v);
      if (!(payload instanceof Message)) {
        return (Val) payload;
      }
      v = (Message) payload;
      String typeName = v.getDescriptorForType().getFullName();
      PbTypeDescription td = pbdb.describeType(typeName);
      if (td == null) {
        return unknownType(typeName);
      }
      Object unwrapped = v == value ? td.maybeUnwrap(pbdb, v) : unwrap(pbdb, v);
      if (unwrapped instanceof Val val) {
        return val;
      }
      if (unwrapped != null) {
        Object further = maybeUnwrapValue(unwrapped);
        if (further != unwrapped) {
          return nativeToValue(further);
        }

        Val val = standardNativeToValue(this, unwrapped);
        if (val != null) {
          return val;
        }
        if (unwrapped instanceof Message) {
          v = (Message) unwrapped;
        }
      }
      Val typeVal = findIdent(typeName);
      if (typeVal == null) {
        return unknownType(typeName);
      }

      return newObject(this, td, (TypeT) typeVal, v);
    }

    Val val = DefaultTypeAdapter.nativeToValue(pbdb, this, value);
    if (val != null) {
      return val;
    }

    return unsupportedRefValConversionErr(value);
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

  Db db() {
    return pbdb;
  }

  void registerAllTypes(FileDescription fd) {
    List<org.projectnessie.cel.common.types.ref.Type> runtimeTypes = runtimeTypes(fd);
    registerType(runtimeTypes.toArray(org.projectnessie.cel.common.types.ref.Type[]::new));
  }

  private static List<org.projectnessie.cel.common.types.ref.Type> runtimeTypes(
      FileDescription fd) {
    List<org.projectnessie.cel.common.types.ref.Type> types = new ArrayList<>();
    for (String typeName : fd.getTypeNames()) {
      org.projectnessie.cel.common.types.ref.Type canonical =
          Checked.CheckedWellKnowns.containsKey(typeName) ? Types.getTypeByName(typeName) : null;
      types.add(canonical != null ? canonical : newObjectTypeValue(typeName));
    }
    return types;
  }

  @Override
  public String toString() {
    return "ProtoTypeRegistry{" + "revTypeMap.size=" + revTypeMap.size() + ", pbdb=" + pbdb + '}';
  }

  private static final class ProtoFieldType extends FieldType {
    private final FieldType objectPresenceFieldType;
    private final FieldType objectGetterFieldType;

    private ProtoFieldType(
        Type type,
        FieldTester isSet,
        FieldGetter getFrom,
        FieldTester generatedTester,
        FieldGetter objectGetter) {
      super(type, isSet, getFrom);
      this.objectPresenceFieldType =
          generatedTester != null ? new FieldType(type, isSet, getFrom) : null;
      this.objectGetterFieldType =
          objectGetter != null ? new FieldType(type, isSet, objectGetter) : null;
    }
  }

  private record TypeRegistration(TypeEnum typeEnum, EnumSet<Trait> traits) {
    static TypeRegistration of(org.projectnessie.cel.common.types.ref.Type type) {
      TypeEnum typeEnum = Objects.requireNonNull(type.typeEnum(), "typeEnum");
      EnumSet<Trait> traits = EnumSet.noneOf(Trait.class);
      for (Trait trait : Trait.values()) {
        if (type.hasTrait(trait)) {
          traits.add(trait);
        }
      }
      return new TypeRegistration(typeEnum, traits);
    }
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || getClass() != o.getClass()) {
      return false;
    }
    ProtoTypeRegistry that = (ProtoTypeRegistry) o;
    return Objects.equals(revTypeMap, that.revTypeMap) && Objects.equals(pbdb, that.pbdb);
  }

  @Override
  public int hashCode() {
    return Objects.hash(revTypeMap, pbdb);
  }
}
