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

import static org.projectnessie.cel.common.types.Err.anyWithEmptyType;
import static org.projectnessie.cel.common.types.Err.newErr;
import static org.projectnessie.cel.common.types.Err.unknownType;
import static org.projectnessie.cel.common.types.pb.FieldDescription.newFieldDescription;

import com.google.protobuf.Any;
import com.google.protobuf.BoolValue;
import com.google.protobuf.ByteString;
import com.google.protobuf.BytesValue;
import com.google.protobuf.Descriptors.Descriptor;
import com.google.protobuf.Descriptors.FieldDescriptor;
import com.google.protobuf.DoubleValue;
import com.google.protobuf.Duration;
import com.google.protobuf.DynamicMessage;
import com.google.protobuf.FloatValue;
import com.google.protobuf.Int32Value;
import com.google.protobuf.Int64Value;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.ListValue;
import com.google.protobuf.Message;
import com.google.protobuf.NullValue;
import com.google.protobuf.StringValue;
import com.google.protobuf.Struct;
import com.google.protobuf.Timestamp;
import com.google.protobuf.UInt32Value;
import com.google.protobuf.UInt64Value;
import com.google.protobuf.Value;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import org.projectnessie.cel.common.ULong;
import org.projectnessie.cel.common.types.TimestampT;
import org.projectnessie.cel.common.types.ref.TypeDescription;

/**
 * Protocol Buffer message metadata used during CEL checking and evaluation.
 *
 * <p>A description combines an immutable protobuf {@link Descriptor}, its CEL field descriptions,
 * and the Java message representation used to construct and convert values. A descriptor-only
 * description uses the strongest known representation: canonical generated classes for recognized
 * well-known types, otherwise {@link DynamicMessage} until a generated message is registered.
 *
 * <p>Descriptions are registry-owned. Their representation binding and field map must be treated as
 * read-only by callers. Database copies share descriptions; a {@link Db} copies a shared
 * description before binding a different representation, so one copy may bind generated messages
 * while another retains dynamic messages.
 */
public final class PbTypeDescription extends Description implements TypeDescription {

  private final String typeName;
  private final Descriptor desc;
  private final Map<String, FieldDescription> fieldMap;
  private Class<?> reflectType;
  private Message zeroMsg;

  private PbTypeDescription(
      String typeName,
      Descriptor desc,
      Map<String, FieldDescription> fieldMap,
      Class<?> reflectType,
      Message zeroMsg) {
    this.typeName = typeName;
    this.desc = desc;
    this.fieldMap = fieldMap;
    this.reflectType = reflectType;
    this.zeroMsg = zeroMsg;
  }

  void updateReflectType(Message message) {
    Message newZero = message.getDefaultInstanceForType();
    Class<?> newReflectType = newZero.getClass();
    if (reflectType == newReflectType) {
      return;
    }
    this.zeroMsg = newZero;
    this.reflectType = newReflectType;
  }

  /**
   * Creates a descriptor using the strongest known message representation.
   *
   * <p>Recognized well-known types use canonical generated classes; other descriptors initially use
   * {@link DynamicMessage}.
   *
   * @param typeName fully qualified protobuf message name
   * @param desc matching protobuf message descriptor
   * @return a new type description containing all declared fields
   */
  public static PbTypeDescription newTypeDescription(String typeName, Descriptor desc) {
    DynamicMessage msgZero = DynamicMessage.getDefaultInstance(desc);
    Map<String, FieldDescription> fieldMap = new HashMap<>();
    List<FieldDescriptor> fields = desc.getFields();
    for (FieldDescriptor f : fields) {
      fieldMap.put(f.getName(), newFieldDescription(f));
    }
    return new PbTypeDescription(
        typeName, desc, fieldMap, reflectTypeOf(msgZero), zeroValueOf(msgZero));
  }

  /**
   * Returns an independently mutable description with the current protobuf representation binding.
   *
   * <p>Protobuf descriptors, messages, and field descriptions are immutable and can be shared. The
   * field map and the generated-versus-dynamic representation binding are registry-owned state and
   * must not be shared between registry copies.
   */
  PbTypeDescription copy() {
    return new PbTypeDescription(typeName, desc, new HashMap<>(fieldMap), reflectType, zeroMsg);
  }

  /**
   * Returns the field-name index.
   *
   * <p>The map is live registry state and must be treated as read-only.
   */
  public Map<String, FieldDescription> fieldMap() {
    return fieldMap;
  }

  /**
   * Looks up a field by its protobuf source name.
   *
   * @param name protobuf source field name
   * @return the description, or {@code null} if no such field is declared
   */
  public FieldDescription fieldByName(String name) {
    return fieldMap.get(name);
  }

  private static final int MAX_ANY_DEPTH = 100;

  /**
   * Converts a protobuf well-known message to the Java representation expected by CEL.
   *
   * <p>Ordinary messages are returned as messages. Wrapper messages become scalar or protobuf-null
   * values, timestamps and durations become their Java time representations, and {@link Any} values
   * whose payload types are registered are decoded using {@code db}. Dynamic messages without
   * populated extensions are converted when this description has a generated representation
   * binding.
   *
   * @param db descriptor database used to resolve {@link Any} payloads and extensions
   * @param m a {@link Message} matching this description
   * @return the unwrapped value, or a message when no well-known conversion applies
   * @throws RuntimeException if protobuf bytes cannot be parsed
   */
  public Object maybeUnwrap(Db db, Object m) {
    Message msg = (Message) m;
    Object payload = unpackAny(db, msg);
    if (payload != msg) {
      return payload instanceof Message payloadMsg ? unwrap(db, payloadMsg) : payload;
    }
    if (!(zeroMsg instanceof DynamicMessage)
        && msg instanceof DynamicMessage dyn
        && !hasExtensions(msg)) {
      try {
        // The message can lack required fields, like any other message from the host.
        msg =
            zeroMsg.getParserForType().parsePartialFrom(dyn.toByteString(), db.extensionRegistry());
      } catch (InvalidProtocolBufferException e) {
        return newErr(e, "invalid message of type '%s': %s", typeName, e.getMessage());
      }
    }
    return unwrap(db, msg);
  }

  /**
   * Returns the message inside of a {@code google.protobuf.Any}, also through several levels, or
   * the message itself if it is not an {@code Any}. The result is an error if the content is
   * invalid or has an unknown type.
   */
  static Object unpackAny(Db db, Message msg) {
    for (int depth = 0; isAny(msg); depth++) {
      if (depth == MAX_ANY_DEPTH) {
        return newErr("google.protobuf.Any is nested more than %d times", MAX_ANY_DEPTH);
      }
      String payloadTypeName = anyPayloadTypeName(msg);
      if (payloadTypeName.isEmpty()) {
        return anyWithEmptyType();
      }
      PbTypeDescription payloadType = db.describeType(payloadTypeName);
      if (payloadType == null) {
        return unknownType(payloadTypeName);
      }
      try {
        msg =
            DynamicMessage.parseFrom(
                payloadType.getDescriptor(), anyPayload(msg), db.extensionRegistry());
      } catch (InvalidProtocolBufferException e) {
        return newErr(
            e, "invalid google.protobuf.Any of type '%s': %s", payloadTypeName, e.getMessage());
      }
    }
    return msg;
  }

  static boolean isAny(Message msg) {
    return msg instanceof Any
        || (msg instanceof DynamicMessage
            && msg.getDescriptorForType().getFullName().equals("google.protobuf.Any"));
  }

  static String anyPayloadTypeName(Message any) {
    return typeNameFromUrl(
        any instanceof Any a
            ? a.getTypeUrl()
            : (String) any.getField(any.getDescriptorForType().findFieldByNumber(1)));
  }

  static ByteString anyPayload(Message any) {
    return any instanceof Any a
        ? a.getValue()
        : (ByteString) any.getField(any.getDescriptorForType().findFieldByNumber(2));
  }

  /** Returns the fully qualified protobuf message name. */
  @Override
  public String name() {
    return desc.getFullName();
  }

  /**
   * Creates a builder for this registry's generated or dynamic message representation.
   *
   * @return a new mutable builder
   */
  public Message.Builder newMessageBuilder() {
    return zeroMsg.newBuilderForType();
  }

  /** Returns the immutable protobuf descriptor for this message type. */
  public Descriptor getDescriptor() {
    return desc;
  }

  /** Returns the generated message class or {@link DynamicMessage} class bound by this registry. */
  @Override
  public Class<?> reflectType() {
    return reflectType;
  }

  /** Returns the immutable default instance for the bound message representation. */
  @Override
  public Message zero() {
    return zeroMsg;
  }

  @Override
  public String toString() {
    return "PbTypeDescription{name: '"
        + typeName
        + '\''
        + ", fieldMap: "
        + fieldMap
        + ", reflectType: "
        + reflectType
        + '}';
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || getClass() != o.getClass()) {
      return false;
    }
    PbTypeDescription that = (PbTypeDescription) o;
    return Objects.equals(typeName, that.typeName) && Objects.equals(desc, that.desc);
  }

  @Override
  public int hashCode() {
    return Objects.hash(typeName, desc);
  }

  private static final Map<Class<?>, Function<Message, Object>> MessageToObjectExact =
      new IdentityHashMap<>();

  static {
    MessageToObjectExact.put(BoolValue.class, msg -> ((BoolValue) msg).getValue());
    MessageToObjectExact.put(BytesValue.class, msg -> ((BytesValue) msg).getValue());
    MessageToObjectExact.put(DoubleValue.class, msg -> ((DoubleValue) msg).getValue());
    MessageToObjectExact.put(FloatValue.class, msg -> ((FloatValue) msg).getValue());
    MessageToObjectExact.put(Int32Value.class, msg -> ((Int32Value) msg).getValue());
    MessageToObjectExact.put(Int64Value.class, msg -> ((Int64Value) msg).getValue());
    MessageToObjectExact.put(StringValue.class, msg -> ((StringValue) msg).getValue());
    MessageToObjectExact.put(
        UInt32Value.class,
        msg -> ULong.valueOf(Integer.toUnsignedLong(((UInt32Value) msg).getValue())));
    MessageToObjectExact.put(
        UInt64Value.class, msg -> ULong.valueOf(((UInt64Value) msg).getValue()));
    MessageToObjectExact.put(Duration.class, msg -> asJavaDuration((Duration) msg));
    MessageToObjectExact.put(Timestamp.class, msg -> asJavaTimestamp((Timestamp) msg));
  }

  /**
   * Converts a generated or dynamic well-known protobuf message to its CEL Java representation.
   *
   * <p>Dynamic messages use the supplied description to recover the registered message type.
   * Ordinary application messages are returned unchanged.
   */
  static Object unwrap(Db db, Message msg) {
    Function<Message, Object> conv = MessageToObjectExact.get(msg.getClass());
    if (conv != null) {
      return conv.apply(msg);
    }

    if (msg instanceof Any || msg instanceof DynamicMessage) {
      return unwrapDynamic(db, msg);
    }
    if (msg instanceof Value v) {
      return switch (v.getKindCase()) {
        case BOOL_VALUE -> v.getBoolValue();
        case LIST_VALUE -> v.getListValue();
        case NULL_VALUE -> v.getNullValue();
        case NUMBER_VALUE -> v.getNumberValue();
        case STRING_VALUE -> v.getStringValue();
        case STRUCT_VALUE -> v.getStructValue();
        default -> NullValue.NULL_VALUE;
      };
    }

    return msg;
  }

  private static boolean hasExtensions(Message message) {
    for (FieldDescriptor field : message.getAllFields().keySet()) {
      if (field.isExtension()) {
        return true;
      }
    }
    return false;
  }

  // The type adapter returns an error for a message that java.time cannot represent.

  private static Object asJavaDuration(Duration d) {
    try {
      return java.time.Duration.ofSeconds(d.getSeconds(), d.getNanos());
    } catch (ArithmeticException e) {
      return d;
    }
  }

  private static Object asJavaTimestamp(Timestamp t) {
    try {
      return Instant.ofEpochSecond(t.getSeconds(), t.getNanos()).atZone(TimestampT.ZoneIdZ);
    } catch (ArithmeticException | DateTimeException e) {
      return t;
    }
  }

  /**
   * unwrapDynamic unwraps a reflected protobuf Message value.
   *
   * <p>Returns the unwrapped value and 'true' if unwrapped, otherwise the input value and 'false'.
   */
  static Object unwrapDynamic(Db db, Message msg) {
    // In order to ensure that these wrapped types match the expectations of the CEL type system
    // the dynamicpb.Message must be merged with an protobuf instance of the well-known type
    // value.
    String typeName = msg.getDescriptorForType().getFullName();
    switch (typeName) {
      case "google.protobuf.Any":
        return unwrapDynamicAny(db, msg);
      case "google.protobuf.BoolValue":
      case "google.protobuf.BytesValue":
      case "google.protobuf.DoubleValue":
      case "google.protobuf.FloatValue":
      case "google.protobuf.Int32Value":
      case "google.protobuf.Int64Value":
      case "google.protobuf.StringValue":
        // The msg value is ignored when dealing with wrapper types as they have a null or value
        // behavior, rather than the standard zero value behavior of other proto message types.
        if (msg == msg.getDefaultInstanceForType()) {
          return NullValue.NULL_VALUE;
        }
        FieldDescriptor valueField = msg.getDescriptorForType().findFieldByName("value");
        return msg.getField(valueField);
      case "google.protobuf.UInt32Value":
      case "google.protobuf.UInt64Value":
        // The msg value is ignored when dealing with wrapper types as they have a null or value
        // behavior, rather than the standard zero value behavior of other proto message types.
        if (msg == msg.getDefaultInstanceForType()) {
          return NullValue.NULL_VALUE;
        }
        valueField = msg.getDescriptorForType().findFieldByName("value");
        Object value = msg.getField(valueField);
        return ULong.valueOf(
            value instanceof Integer i ? Integer.toUnsignedLong(i) : ((Number) value).longValue());
      case "google.protobuf.Duration":
        return asJavaDuration(Duration.newBuilder().mergeFrom(msg).build());
      case "google.protobuf.ListValue":
        return ListValue.newBuilder().mergeFrom(msg).build();
      case "google.protobuf.NullValue":
        return NullValue.NULL_VALUE;
      case "google.protobuf.Struct":
        return Struct.newBuilder().mergeFrom(msg).build();
      case "google.protobuf.Timestamp":
        return asJavaTimestamp(Timestamp.newBuilder().mergeFrom(msg).build());
      case "google.protobuf.Value":
        return unwrap(db, Value.newBuilder().mergeFrom(msg).build());
    }
    return msg;
  }

  private static Object unwrapDynamicAny(Db db, Message refMsg) {
    // Note, Any values require further unwrapping; however, this unwrapping may or may not
    // be to a well-known type. If the unwrapped value is a well-known type it will be further
    // unwrapped before being returned to the caller. Otherwise, the dynamic protobuf object
    // represented by the Any will be returned.
    return unpackAny(db, refMsg) instanceof Message payload ? unwrapDynamic(db, payload) : refMsg;
  }

  /**
   * Returns the protobuf type name represented by a message.
   *
   * <p>For {@link Any}, this returns the payload type name from its type URL. Other messages return
   * their descriptor's fully qualified name.
   *
   * @param message message to inspect
   * @return the protobuf type name, possibly empty for an empty {@link Any} type URL
   */
  public static String typeNameFromMessage(Message message) {
    if (isAny(message)) {
      return anyPayloadTypeName(message);
    }
    return message.getDescriptorForType().getFullName();
  }

  /**
   * Extracts the type name suffix from a protobuf type URL.
   *
   * @param typeUrl type URL or an already unprefixed type name
   * @return the substring after the first slash, or the entire input when no slash is present
   */
  public static String typeNameFromUrl(String typeUrl) {
    return typeUrl.substring(typeUrl.lastIndexOf('/') + 1);
  }

  /**
   * reflectTypeOf intercepts the reflect.Type call to ensure that dynamicpb.Message types preserve
   * well-known protobuf reflected types expected by the CEL type system.
   */
  static Class<?> reflectTypeOf(Object val) {
    if (val instanceof Message) {
      val = zeroValueOf((Message) val);
    }
    return val.getClass();
  }

  /**
   * zeroValueOf will return the strongest possible proto.Message representing the default protobuf
   * message value of the input msg type.
   */
  static Message zeroValueOf(Message msg) {
    if (msg == null) {
      return null;
    }
    String typeName = msg.getDescriptorForType().getFullName();
    return zeroValueMap.getOrDefault(typeName, msg);
  }

  private static final Map<String, Message> zeroValueMap = new HashMap<>();

  static {
    zeroValueMap.put("google.protobuf.Any", Any.getDefaultInstance());
    zeroValueMap.put("google.protobuf.Duration", Duration.getDefaultInstance());
    zeroValueMap.put("google.protobuf.ListValue", ListValue.getDefaultInstance());
    zeroValueMap.put("google.protobuf.Struct", Struct.getDefaultInstance());
    zeroValueMap.put("google.protobuf.Value", Value.getDefaultInstance());
    zeroValueMap.put("google.protobuf.Timestamp", Timestamp.getDefaultInstance());
    zeroValueMap.put("google.protobuf.BoolValue", BoolValue.getDefaultInstance());
    zeroValueMap.put("google.protobuf.BytesValue", BytesValue.getDefaultInstance());
    zeroValueMap.put("google.protobuf.DoubleValue", DoubleValue.getDefaultInstance());
    zeroValueMap.put("google.protobuf.FloatValue", FloatValue.getDefaultInstance());
    zeroValueMap.put("google.protobuf.Int32Value", Int32Value.getDefaultInstance());
    zeroValueMap.put("google.protobuf.Int64Value", Int64Value.getDefaultInstance());
    zeroValueMap.put("google.protobuf.StringValue", StringValue.getDefaultInstance());
    zeroValueMap.put("google.protobuf.UInt32Value", UInt32Value.getDefaultInstance());
    zeroValueMap.put("google.protobuf.UInt64Value", UInt64Value.getDefaultInstance());
  }
}
