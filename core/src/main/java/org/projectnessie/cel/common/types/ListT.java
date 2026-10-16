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
package org.projectnessie.cel.common.types;

import static java.util.Arrays.asList;
import static org.projectnessie.cel.common.types.BoolT.False;
import static org.projectnessie.cel.common.types.BoolT.True;
import static org.projectnessie.cel.common.types.DoubleT.doubleOf;
import static org.projectnessie.cel.common.types.Err.isError;
import static org.projectnessie.cel.common.types.Err.newErr;
import static org.projectnessie.cel.common.types.Err.newTypeConversionError;
import static org.projectnessie.cel.common.types.Err.noMoreElements;
import static org.projectnessie.cel.common.types.Err.noSuchOverload;
import static org.projectnessie.cel.common.types.Err.valOrErr;
import static org.projectnessie.cel.common.types.IntT.intOf;
import static org.projectnessie.cel.common.types.StringT.stringOf;
import static org.projectnessie.cel.common.types.Types.boolOf;
import static org.projectnessie.cel.common.types.Util.unequal;

import com.google.protobuf.Any;
import com.google.protobuf.ListValue;
import com.google.protobuf.Value;
import java.lang.reflect.Array;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.RandomAccess;
import org.projectnessie.cel.OperationAbortedException.Phase;
import org.projectnessie.cel.common.ULong;
import org.projectnessie.cel.common.operators.Operator;
import org.projectnessie.cel.common.types.ref.BaseVal;
import org.projectnessie.cel.common.types.ref.Type;
import org.projectnessie.cel.common.types.ref.TypeAdapter;
import org.projectnessie.cel.common.types.ref.TypeEnum;
import org.projectnessie.cel.common.types.ref.Val;
import org.projectnessie.cel.common.types.traits.Lister;
import org.projectnessie.cel.common.types.traits.Trait;
import org.projectnessie.cel.internal.OperationCheckpoints;

/**
 * Base class and factories for CEL list values.
 *
 * <p>Factories adapt elements lazily where possible. Array-backed lists retain their source array,
 * and {@link #newGenericList(TypeAdapter, List)} retains a live Java-list view. Callers must keep
 * retained sources stable while a CEL operation or program evaluation consumes them.
 */
public abstract class ListT extends BaseVal implements Lister {
  /** ListType singleton. */
  public static final Type ListType =
      TypeT.newTypeValue(
          TypeEnum.List,
          Trait.AdderType,
          Trait.ContainerType,
          Trait.IndexerType,
          Trait.IterableType,
          Trait.SizerType);

  /** Creates a CEL list backed by a string array. */
  public static Val newStringArrayList(String[] value) {
    return newGenericArrayList(v -> stringOf((String) v), value);
  }

  /**
   * Converts a list using the supplied adapter for its elements.
   *
   * <p>Built-in lists retain their inbound adapter for element access. Outbound conversion uses the
   * calling adapter, including for lists created by extension functions. Custom list
   * implementations retain their legacy conversion fallback.
   */
  @SuppressWarnings("removal")
  public static <T> T toNative(TypeAdapter adapter, ListT value, Class<T> targetType) {
    if (value instanceof BaseListT list) {
      return list.convertToNative(adapter, targetType);
    }
    return value.convertToNative(targetType);
  }

  /** Creates a CEL list backed by an object array and adapting elements on access. */
  public static Val newGenericArrayList(TypeAdapter adapter, Object[] value) {
    return new GenericListT(adapter, value);
  }

  /**
   * Returns a CEL list backed by a live view of {@code value}.
   *
   * <p>Mutations completed between CEL operations are visible through the returned value. The
   * caller must not mutate the list while a CEL operation or program evaluation is consuming it.
   */
  public static Val newGenericList(TypeAdapter adapter, List<?> value) {
    return new ListBackedListT(adapter, value);
  }

  /** Creates a CEL list backed by an {@code int[]} array. */
  public static Val newIntArrayList(TypeAdapter adapter, int[] value) {
    return new IntArrayListT(adapter, value);
  }

  /** Creates a CEL list backed by a {@code long[]} array. */
  public static Val newLongArrayList(TypeAdapter adapter, long[] value) {
    return new LongArrayListT(adapter, value);
  }

  /** Creates a CEL list backed by a {@code double[]} array. */
  public static Val newDoubleArrayList(TypeAdapter adapter, double[] value) {
    return new DoubleArrayListT(adapter, value);
  }

  /** Creates a CEL list backed by an array of already adapted values. */
  public static Val newValArrayList(TypeAdapter adapter, Val[] value) {
    return new ValListT(adapter, value);
  }

  @Override
  public Type type() {
    return ListType;
  }

  abstract static class BaseListT extends ListT {
    protected final TypeAdapter adapter;

    BaseListT(TypeAdapter adapter) {
      this.adapter = adapter;
    }

    /** Checks the active operation before allocating the array of a concatenated list. */
    static void beforeConcat(int leftSize, int rightSize) {
      // References take 4 bytes, or 8 without compressed object pointers.
      OperationCheckpoints.beforeAllocation(4L * ((long) leftSize + rightSize));
    }

    final Val concatValues(int thisSize, Lister other) {
      // Concatenation is CEL evaluation; outbound conversion belongs to result export.
      int otherSize = other.nativeSize();
      beforeConcat(thisSize, otherSize);
      Val[] values = new Val[thisSize + otherSize];
      BaseListT left = forOnePass();
      Lister right = forOnePass(other);
      var controller = OperationCheckpoints.currentController();
      for (int i = 0; i < thisSize; i++) {
        controller.checkpoint();
        values[i] = left.getUnchecked(i);
      }
      for (int i = 0; i < otherSize; i++) {
        controller.checkpoint();
        values[thisSize + i] = elementAt(right, i);
      }
      return new ValListT(adapter, values, true);
    }

    abstract int currentSize();

    @SuppressWarnings("removal")
    @Override
    public <T> T convertToNative(Class<T> typeDesc) {
      return convertToNative(adapter, typeDesc);
    }

    @SuppressWarnings("unchecked")
    private <T> T convertToNative(TypeAdapter adapter, Class<T> typeDesc) {
      if (typeDesc.isArray()) {
        Object array = toJavaArray(adapter, typeDesc);

        return (T) array;
      }
      if (typeDesc == List.class || typeDesc == Object.class) {
        return (T) toJavaList(adapter);
      }
      if (typeDesc == ListValue.class) {
        return (T) toPbListValue(adapter);
      }
      if (typeDesc == Value.class) {
        return (T) toPbValue(adapter);
      }
      if (typeDesc == Any.class) {
        ListValue v = toPbListValue(adapter);
        //        Descriptor anyDesc = Any.getDescriptor();
        //        FieldDescriptor anyFieldTypeUrl = anyDesc.findFieldByName("type_url");
        //        FieldDescriptor anyFieldValue = anyDesc.findFieldByName("value");
        //        DynamicMessage dyn = DynamicMessage.newBuilder(Any.getDefaultInstance())
        //            .setField(anyFieldTypeUrl, )
        //            .setField(anyFieldValue, v.toByteString())
        //            .build();

        //        return (T) dyn;
        //        return (T)
        // Any.newBuilder().setTypeUrl("type.googleapis.com/google.protobuf.ListValue").setValue(dyn.toByteString()).build();
        return (T)
            Any.newBuilder()
                .setTypeUrl("type.googleapis.com/google.protobuf.ListValue")
                .setValue(v.toByteString())
                .build();
      }
      throw new IllegalArgumentException(
          String.format("Unsupported conversion of '%s' to '%s'", ListType, typeDesc.getName()));
    }

    private Value toPbValue(TypeAdapter adapter) {
      return Value.newBuilder().setListValue(toPbListValue(adapter)).build();
    }

    private ListValue toPbListValue(TypeAdapter adapter) {
      ListValue.Builder list = ListValue.newBuilder();
      int s = nativeSize();
      BaseListT values = forOnePass();
      var controller = OperationCheckpoints.currentController();
      for (int i = 0; i < s; i++) {
        controller.checkpoint();
        Val v = values.getUnchecked(i);
        Value e = adapter.valueToNative(v, Value.class);
        list.addValues(e);
      }
      return list.build();
    }

    private List<Object> toJavaList(TypeAdapter adapter) {
      return asList((Object[]) toJavaArray(adapter, Object[].class));
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private <T> Object toJavaArray(TypeAdapter adapter, Class<T> typeDesc) {
      int s = nativeSize();
      Class compType = typeDesc.getComponentType();
      if (compType == Enum.class) {
        // Note: cannot create `Enum` values of the right type here.
        compType = Object.class;
      }
      OperationCheckpoints.beforeAllocation(compType.isPrimitive() ? s : 4L * s);
      Object array = Array.newInstance(compType, s);

      BaseListT values = forOnePass();
      var controller = OperationCheckpoints.currentController();
      for (int i = 0; i < s; i++) {
        controller.checkpoint();
        Val v = values.getUnchecked(i);
        Object e = adapter.valueToNative(v, compType);
        Array.set(array, i, e);
      }
      return array;
    }

    @Override
    public Val convertToType(Type typeValue) {
      return switch (typeValue.typeEnum()) {
        case List -> this;
        case Type -> ListType;
        default -> newTypeConversionError(ListType, typeValue);
      };
    }

    @Override
    public IteratorT iterator() {
      return forOnePass().new ArrayListIteratorT(nativeSize());
    }

    abstract Val getUnchecked(int index);

    /**
     * Returns the list to use for one pass that reads every index at most once and in ascending
     * order.
     */
    BaseListT forOnePass() {
      return this;
    }

    static Lister forOnePass(Lister list) {
      return list instanceof BaseListT baseList ? baseList.forOnePass() : list;
    }

    static Val elementAt(Lister list, int index) {
      return list instanceof BaseListT baseList
          ? baseList.getUnchecked(index)
          : list.nativeGetAt(index);
    }

    @Override
    public Val nativeGetAt(int index) {
      int currentSize = nativeSize();
      if (index < 0 || index >= currentSize) {
        return newErr(
            "invalid_argument: index '%d' out of range in list of size '%d'", index, currentSize);
      }
      return getUnchecked(index);
    }

    @Override
    public Val equal(Val other) {
      if (!(other instanceof Lister o)) {
        return unequal(other);
      }
      int currentSize = nativeSize();
      if (currentSize != o.nativeSize()) {
        return False;
      }
      BaseListT left = forOnePass();
      Lister right = forOnePass(o);
      var controller = OperationCheckpoints.currentController();
      for (int i = 0; i < currentSize; i++) {
        controller.checkpoint(Phase.EVALUATE);
        Val e1 = left.getUnchecked(i);
        if (isError(e1)) {
          return e1;
        }
        Val e2 = elementAt(right, i);
        if (isError(e2)) {
          return e2;
        }
        if (!e1.type().equals(e2.type())) {
          e2 = e2.convertToType(e2.type());
          if (e2.type().typeEnum() == TypeEnum.Err) {
            return noSuchOverload(e1, Operator.Equals.id, e2);
          }
        }
        if (e1.equal(e2) != True) {
          return False;
        }
      }
      return True;
    }

    @Override
    public Val contains(Val value) {
      int currentSize = nativeSize();
      BaseListT values = forOnePass();
      var controller = OperationCheckpoints.currentController();
      for (int i = 0; i < currentSize; i++) {
        controller.checkpoint(Phase.EVALUATE);
        Val elem = values.getUnchecked(i);
        if (value.equal(elem) == True) {
          return True;
        }
      }
      return False;
    }

    @Override
    public Val size() {
      return intOf(nativeSize());
    }

    @Override
    public final int nativeSize() {
      return currentSize();
    }

    @Override
    public boolean equals(Object o) {
      if (this == o) {
        return true;
      }
      return o instanceof ListT list && equal(list) == True;
    }

    @Override
    public int hashCode() {
      int result = 1;
      int currentSize = nativeSize();
      BaseListT values = forOnePass();
      var controller = OperationCheckpoints.currentController();
      for (int i = 0; i < currentSize; i++) {
        controller.checkpoint();
        result = 31 * result + values.getUnchecked(i).hashCode();
      }
      return result;
    }

    int checkedIndex(Val index, int size) {
      switch (index.type().typeEnum()) {
        case Int:
        case Uint:
          break;
        case Double:
          double od = index.doubleValue();
          if (Math.rint(od) != od) {
            throw new InvalidIndexException(newErr("invalid_argument"));
          }
          if (od < 0 || od >= size) {
            // A large double cannot be converted to an int.
            throw indexOutOfRange(index, size);
          }
          break;
        default:
          throw new InvalidIndexException(
              valOrErr(index, "unsupported index type '%s' in list", index.type()));
      }
      long longIndex = index.intValue();
      if (longIndex < 0 || longIndex >= size) {
        throw indexOutOfRange(index, size);
      }
      return (int) longIndex;
    }

    private static InvalidIndexException indexOutOfRange(Val index, int size) {
      // Note: the conformance tests assert on 'invalid_argument'
      return new InvalidIndexException(
          newErr(
              "invalid_argument: index '%s' out of range in list of size '%d'",
              index instanceof UintT ? Long.toUnsignedString(index.intValue()) : index.value(),
              size));
    }

    private final class ArrayListIteratorT extends BaseIteratorT {
      private final int size;
      private int index;

      private ArrayListIteratorT(int size) {
        this.size = size;
      }

      @Override
      public Val hasNext() {
        return boolOf(index < size);
      }

      @Override
      public Val next() {
        if (index < size) {
          return getUnchecked(index++);
        }
        return noMoreElements();
      }
    }
  }

  private static final class InvalidIndexException extends RuntimeException {
    private final Val error;

    private InvalidIndexException(Val error) {
      this.error = error;
    }

    @Override
    public synchronized Throwable fillInStackTrace() {
      return this;
    }
  }

  static final class GenericListT extends BaseListT {
    private final Object[] array;

    GenericListT(TypeAdapter adapter, Object[] array) {
      super(adapter);
      this.array = array;
    }

    @Override
    int currentSize() {
      return array.length;
    }

    @Override
    public Object value() {
      return array;
    }

    @Override
    public Val add(Val other) {
      if (!(other instanceof Lister otherList)) {
        return noSuchOverload(this, "add", other);
      }
      return concatValues(array.length, otherList);
    }

    @Override
    public Val get(Val index) {
      int i;
      try {
        i = checkedIndex(index, array.length);
      } catch (InvalidIndexException e) {
        return e.error;
      }

      return getUnchecked(i);
    }

    @Override
    Val getUnchecked(int index) {
      return adapter.nativeToValue(array[index]);
    }

    @Override
    public String toString() {
      return "GenericListT{"
          + "array="
          + Arrays.toString(array)
          + ", adapter="
          + adapter
          + ", size="
          + nativeSize()
          + '}';
    }
  }

  static class ListBackedListT extends BaseListT {
    final List<?> list;

    ListBackedListT(TypeAdapter adapter, List<?> list) {
      super(adapter);
      this.list = list;
    }

    @Override
    int currentSize() {
      return list.size();
    }

    @Override
    public Object value() {
      return list;
    }

    @Override
    public Val add(Val other) {
      if (!(other instanceof Lister otherList)) {
        return noSuchOverload(this, "add", other);
      }
      return concatValues(list.size(), otherList);
    }

    @Override
    public Val get(Val index) {
      int i;
      try {
        i = checkedIndex(index, nativeSize());
      } catch (InvalidIndexException e) {
        return e.error;
      }

      return getUnchecked(i);
    }

    @Override
    Val getUnchecked(int index) {
      return adapter.nativeToValue(list.get(index));
    }

    @Override
    BaseListT forOnePass() {
      return list instanceof RandomAccess ? this : new IteratedListT(adapter, list);
    }
  }

  /** Reads a list without random access with its iterator, because each index would be a search. */
  private static final class IteratedListT extends ListBackedListT {
    private final Iterator<?> elements;

    IteratedListT(TypeAdapter adapter, List<?> list) {
      super(adapter, list);
      this.elements = list.iterator();
    }

    @Override
    Val getUnchecked(int index) {
      return adapter.nativeToValue(elements.next());
    }

    @Override
    BaseListT forOnePass() {
      return this;
    }
  }

  static final class ValListT extends BaseListT {
    private final Val[] array;
    // Concatenation snapshots keep raw uint values distinguishable from signed integers.
    private final boolean preserveUnsignedRepresentation;

    ValListT(TypeAdapter adapter, Val[] array) {
      this(adapter, array, false);
    }

    ValListT(TypeAdapter adapter, Val[] array, boolean preserveUnsignedRepresentation) {
      super(adapter);
      this.array = array;
      this.preserveUnsignedRepresentation = preserveUnsignedRepresentation;
    }

    @Override
    int currentSize() {
      return array.length;
    }

    @Override
    public Object value() {
      Object[] nativeArray = new Object[array.length];
      var controller = OperationCheckpoints.currentController();
      for (int i = 0; i < array.length; i++) {
        controller.checkpoint();
        nativeArray[i] =
            preserveUnsignedRepresentation && array[i] instanceof UintT
                ? ULong.valueOf(array[i].intValue())
                : array[i].value();
      }
      return nativeArray;
    }

    @Override
    public Val add(Val other) {
      if (!(other instanceof Lister otherLister)) {
        return noSuchOverload(this, "add", other);
      }
      boolean preserveUnsigned =
          preserveUnsignedRepresentation
              || other instanceof ValListT values && values.preserveUnsignedRepresentation;
      if (other instanceof ValListT valListT) {
        Val[] otherArray = valListT.array;
        beforeConcat(array.length, otherArray.length);
        Val[] newArray = Arrays.copyOf(array, array.length + otherArray.length);
        System.arraycopy(otherArray, 0, newArray, array.length, otherArray.length);
        return new ValListT(adapter, newArray, preserveUnsigned);
      } else {
        int otherSize = otherLister.nativeSize();
        beforeConcat(array.length, otherSize);
        Val[] newArray = Arrays.copyOf(array, array.length + otherSize);
        Lister right = forOnePass(otherLister);
        var controller = OperationCheckpoints.currentController();
        for (int i = 0; i < otherSize; i++) {
          controller.checkpoint();
          newArray[array.length + i] = elementAt(right, i);
        }
        return new ValListT(adapter, newArray, preserveUnsigned);
      }
    }

    @Override
    public Val get(Val index) {
      int i;
      try {
        i = checkedIndex(index, array.length);
      } catch (InvalidIndexException e) {
        return e.error;
      }
      return getUnchecked(i);
    }

    @Override
    Val getUnchecked(int index) {
      return array[index];
    }

    @Override
    public String toString() {
      return "ValListT{"
          + "array="
          + Arrays.toString(array)
          + ", adapter="
          + adapter
          + ", size="
          + nativeSize()
          + '}';
    }
  }

  abstract static class PrimitiveArrayListT extends BaseListT {
    PrimitiveArrayListT(TypeAdapter adapter) {
      super(adapter);
    }

    @Override
    public Val add(Val other) {
      if (!(other instanceof Lister otherLister)) {
        return noSuchOverload(this, "add", other);
      }
      int thisSize = nativeSize();
      int otherSize = otherLister.nativeSize();
      beforeConcat(thisSize, otherSize);
      Val[] newArray = new Val[thisSize + otherSize];
      var controller = OperationCheckpoints.currentController();
      for (int i = 0; i < thisSize; i++) {
        controller.checkpoint();
        newArray[i] = getUnchecked(i);
      }
      Lister right = forOnePass(otherLister);
      for (int i = 0; i < otherSize; i++) {
        controller.checkpoint();
        newArray[thisSize + i] = elementAt(right, i);
      }
      return new ValListT(adapter, newArray);
    }
  }

  static final class IntArrayListT extends PrimitiveArrayListT {
    private final int[] array;

    IntArrayListT(TypeAdapter adapter, int[] array) {
      super(adapter);
      this.array = array;
    }

    @Override
    int currentSize() {
      return array.length;
    }

    @Override
    public Object value() {
      return array;
    }

    @Override
    public Val get(Val index) {
      int i;
      try {
        i = checkedIndex(index, array.length);
      } catch (InvalidIndexException e) {
        return e.error;
      }
      return getUnchecked(i);
    }

    @Override
    Val getUnchecked(int index) {
      return intOf(array[index]);
    }

    @Override
    public Val contains(Val value) {
      if (value instanceof IntT intValue) {
        long needle = intValue.intValue();
        if (needle >= Integer.MIN_VALUE && needle <= Integer.MAX_VALUE) {
          int intNeedle = (int) needle;
          var controller = OperationCheckpoints.currentController();
          for (int element : array) {
            controller.checkpoint();
            if (element == intNeedle) {
              return True;
            }
          }
          return False;
        }
        return False;
      }
      return super.contains(value);
    }

    @Override
    public Val equal(Val other) {
      if (other instanceof IntArrayListT intList) {
        if (array.length != intList.array.length) {
          return False;
        }
        var controller = OperationCheckpoints.currentController();
        if (!controller.isControlled()) {
          return boolOf(Arrays.equals(array, intList.array));
        }
        for (int i = 0; i < array.length; i++) {
          controller.checkpoint();
          if (array[i] != intList.array[i]) {
            return False;
          }
        }
        return True;
      }
      if (other instanceof LongArrayListT longList) {
        if (array.length != longList.array.length) {
          return False;
        }
        var controller = OperationCheckpoints.currentController();
        for (int i = 0; i < array.length; i++) {
          controller.checkpoint();
          if (array[i] != longList.array[i]) {
            return False;
          }
        }
        return True;
      }
      return super.equal(other);
    }
  }

  static final class LongArrayListT extends PrimitiveArrayListT {
    private final long[] array;

    LongArrayListT(TypeAdapter adapter, long[] array) {
      super(adapter);
      this.array = array;
    }

    @Override
    int currentSize() {
      return array.length;
    }

    @Override
    public Object value() {
      return array;
    }

    @Override
    public Val get(Val index) {
      int i;
      try {
        i = checkedIndex(index, array.length);
      } catch (InvalidIndexException e) {
        return e.error;
      }
      return getUnchecked(i);
    }

    @Override
    Val getUnchecked(int index) {
      return intOf(array[index]);
    }

    @Override
    public Val contains(Val value) {
      if (value instanceof IntT intValue) {
        long needle = intValue.intValue();
        var controller = OperationCheckpoints.currentController();
        for (long element : array) {
          controller.checkpoint();
          if (element == needle) {
            return True;
          }
        }
        return False;
      }
      return super.contains(value);
    }

    @Override
    public Val equal(Val other) {
      if (other instanceof LongArrayListT longList) {
        if (array.length != longList.array.length) {
          return False;
        }
        var controller = OperationCheckpoints.currentController();
        if (!controller.isControlled()) {
          return boolOf(Arrays.equals(array, longList.array));
        }
        for (int i = 0; i < array.length; i++) {
          controller.checkpoint();
          if (array[i] != longList.array[i]) {
            return False;
          }
        }
        return True;
      }
      if (other instanceof IntArrayListT intList) {
        return intList.equal(this);
      }
      return super.equal(other);
    }
  }

  static final class DoubleArrayListT extends PrimitiveArrayListT {
    private final double[] array;

    DoubleArrayListT(TypeAdapter adapter, double[] array) {
      super(adapter);
      this.array = array;
    }

    @Override
    int currentSize() {
      return array.length;
    }

    @Override
    public Object value() {
      return array;
    }

    @Override
    public Val get(Val index) {
      int i;
      try {
        i = checkedIndex(index, array.length);
      } catch (InvalidIndexException e) {
        return e.error;
      }
      return getUnchecked(i);
    }

    @Override
    Val getUnchecked(int index) {
      return doubleOf(array[index]);
    }

    @Override
    public Val contains(Val value) {
      if (value instanceof DoubleT doubleValue) {
        double needle = doubleValue.doubleValue();
        var controller = OperationCheckpoints.currentController();
        for (double element : array) {
          controller.checkpoint();
          if (element == needle) {
            return True;
          }
        }
        return False;
      }
      return super.contains(value);
    }

    @Override
    public Val equal(Val other) {
      if (other instanceof DoubleArrayListT doubleList) {
        if (array.length != doubleList.array.length) {
          return False;
        }
        var controller = OperationCheckpoints.currentController();
        for (int i = 0; i < array.length; i++) {
          controller.checkpoint();
          if (array[i] != doubleList.array[i]) {
            return False;
          }
        }
        return True;
      }
      return super.equal(other);
    }
  }

  /** NewJSONList returns a traits.Lister based on structpb.ListValue instance. */
  public static Val newJSONList(TypeAdapter adapter, ListValue l) {
    return newGenericList(adapter, l.getValuesList());
  }
}
