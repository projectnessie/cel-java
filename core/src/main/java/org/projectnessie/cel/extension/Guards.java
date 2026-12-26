/*
 * Copyright (C) 2022 The Authors of CEL-Java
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
package org.projectnessie.cel.extension;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import org.projectnessie.cel.OperationAbortedException;
import org.projectnessie.cel.common.types.BoolT;
import org.projectnessie.cel.common.types.Err;
import org.projectnessie.cel.common.types.IntT;
import org.projectnessie.cel.common.types.IteratorT;
import org.projectnessie.cel.common.types.ListT;
import org.projectnessie.cel.common.types.StringT;
import org.projectnessie.cel.common.types.Util;
import org.projectnessie.cel.common.types.ref.Val;
import org.projectnessie.cel.common.types.traits.Lister;
import org.projectnessie.cel.internal.OperationCheckpoints;
import org.projectnessie.cel.interpreter.functions.BinaryOp;
import org.projectnessie.cel.interpreter.functions.FunctionOp;
import org.projectnessie.cel.interpreter.functions.QuaternaryOp;
import org.projectnessie.cel.interpreter.functions.TernaryOp;
import org.projectnessie.cel.interpreter.functions.UnaryOp;

/**
 * Adapters for common extension-function signatures.
 *
 * <p>Each adapter extracts the expected primitive values from CEL arguments, invokes the supplied
 * Java function, converts its result back to a CEL value, and converts a thrown {@link
 * RuntimeException} into a CEL error. An {@link org.projectnessie.cel.OperationAbortedException}
 * from cancellation or a resource limit is rethrown unchanged. Callers must register the adapter
 * only with a declaration whose checked argument types match the adapter name.
 */
public final class Guards {

  private Guards() {}

  public static BinaryOp callInStrIntOutStr(BiFunction<String, Integer, String> func) {
    return (lhs, rhs) -> {
      try {
        return StringT.stringOf(func.apply(((String) lhs.value()), getIntValue((IntT) rhs)));
      } catch (RuntimeException e) {
        if (e instanceof org.projectnessie.cel.OperationAbortedException aborted) {
          throw aborted;
        }
        return Err.newErr(e, "%s", e.getMessage());
      }
    };
  }

  public static FunctionOp callInStrIntIntOutStr(
      TriFunction<String, Integer, Integer, String> func) {
    return values -> {
      try {
        return StringT.stringOf(
            func.apply(
                ((String) values[0].value()),
                (getIntValue((IntT) values[1])),
                (getIntValue((IntT) values[2]))));
      } catch (RuntimeException e) {
        if (e instanceof org.projectnessie.cel.OperationAbortedException aborted) {
          throw aborted;
        }
        return Err.newErr(e, "%s", e.getMessage());
      }
    };
  }

  public static TernaryOp callInStrIntIntOutStrTernary(
      TriFunction<String, Integer, Integer, String> func) {
    return (first, second, third) -> {
      try {
        return StringT.stringOf(
            func.apply(
                (String) first.value(), getIntValue((IntT) second), getIntValue((IntT) third)));
      } catch (RuntimeException e) {
        if (e instanceof org.projectnessie.cel.OperationAbortedException aborted) {
          throw aborted;
        }
        return Err.newErr(e, "%s", e.getMessage());
      }
    };
  }

  public static BinaryOp callInStrStrOutInt(BiFunction<String, String, Integer> func) {
    return (lhs, rhs) -> {
      try {
        return IntT.intOf(func.apply(((String) lhs.value()), ((String) rhs.value())));
      } catch (RuntimeException e) {
        if (e instanceof org.projectnessie.cel.OperationAbortedException aborted) {
          throw aborted;
        }
        return Err.newErr(e, "%s", e.getMessage());
      }
    };
  }

  public static FunctionOp callInStrStrIntOutInt(
      TriFunction<String, String, Integer, Integer> func) {
    return values -> {
      try {
        return IntT.intOf(
            func.apply(
                ((String) values[0].value()),
                ((String) values[1].value()),
                (getIntValue((IntT) values[2]))));
      } catch (RuntimeException e) {
        if (e instanceof org.projectnessie.cel.OperationAbortedException aborted) {
          throw aborted;
        }
        return Err.newErr(e, "%s", e.getMessage());
      }
    };
  }

  public static TernaryOp callInStrStrIntOutIntTernary(
      TriFunction<String, String, Integer, Integer> func) {
    return (first, second, third) -> {
      try {
        return IntT.intOf(
            func.apply((String) first.value(), (String) second.value(), getIntValue((IntT) third)));
      } catch (RuntimeException e) {
        if (e instanceof org.projectnessie.cel.OperationAbortedException aborted) {
          throw aborted;
        }
        return Err.newErr(e, "%s", e.getMessage());
      }
    };
  }

  public static BinaryOp callInStrStrOutStrArr(BiFunction<String, String, String[]> func) {
    return (lhs, rhs) -> {
      try {
        return ListT.newStringArrayList(func.apply(((String) lhs.value()), ((String) rhs.value())));
      } catch (RuntimeException e) {
        if (e instanceof org.projectnessie.cel.OperationAbortedException aborted) {
          throw aborted;
        }
        return Err.newErr(e, "%s", e.getMessage());
      }
    };
  }

  public static FunctionOp callInStrStrIntOutStrArr(
      TriFunction<String, String, Integer, String[]> func) {
    return values -> {
      try {
        return ListT.newStringArrayList(
            func.apply(
                ((String) values[0].value()),
                ((String) values[1].value()),
                getIntValue((IntT) values[2])));
      } catch (RuntimeException e) {
        if (e instanceof org.projectnessie.cel.OperationAbortedException aborted) {
          throw aborted;
        }
        return Err.newErr(e, "%s", e.getMessage());
      }
    };
  }

  public static TernaryOp callInStrStrIntOutStrArrTernary(
      TriFunction<String, String, Integer, String[]> func) {
    return (first, second, third) -> {
      try {
        return ListT.newStringArrayList(
            func.apply((String) first.value(), (String) second.value(), getIntValue((IntT) third)));
      } catch (RuntimeException e) {
        if (e instanceof org.projectnessie.cel.OperationAbortedException aborted) {
          throw aborted;
        }
        return Err.newErr(e, "%s", e.getMessage());
      }
    };
  }

  public static FunctionOp callInStrStrStrOutStr(TriFunction<String, String, String, String> func) {
    return values -> {
      try {
        return StringT.stringOf(
            func.apply(
                ((String) values[0].value()),
                ((String) values[1].value()),
                ((String) values[2].value())));
      } catch (RuntimeException e) {
        if (e instanceof org.projectnessie.cel.OperationAbortedException aborted) {
          throw aborted;
        }
        return Err.newErr(e, "%s", e.getMessage());
      }
    };
  }

  public static TernaryOp callInStrStrStrOutStrTernary(
      TriFunction<String, String, String, String> func) {
    return (first, second, third) -> {
      try {
        return StringT.stringOf(
            func.apply((String) first.value(), (String) second.value(), (String) third.value()));
      } catch (RuntimeException e) {
        if (e instanceof org.projectnessie.cel.OperationAbortedException aborted) {
          throw aborted;
        }
        return Err.newErr(e, "%s", e.getMessage());
      }
    };
  }

  public static FunctionOp callInStrStrStrIntOutStr(
      QuadFunction<String, String, String, Integer, String> func) {
    return values -> {
      try {
        return StringT.stringOf(
            func.apply(
                ((String) values[0].value()),
                ((String) values[1].value()),
                ((String) values[2].value()),
                getIntValue((IntT) values[3])));
      } catch (RuntimeException e) {
        if (e instanceof org.projectnessie.cel.OperationAbortedException aborted) {
          throw aborted;
        }
        return Err.newErr(e, "%s", e.getMessage());
      }
    };
  }

  public static QuaternaryOp callInStrStrStrIntOutStrQuaternary(
      QuadFunction<String, String, String, Integer, String> func) {
    return (first, second, third, fourth) -> {
      try {
        return StringT.stringOf(
            func.apply(
                (String) first.value(),
                (String) second.value(),
                (String) third.value(),
                getIntValue((IntT) fourth)));
      } catch (RuntimeException e) {
        if (e instanceof org.projectnessie.cel.OperationAbortedException aborted) {
          throw aborted;
        }
        return Err.newErr(e, "%s", e.getMessage());
      }
    };
  }

  public static UnaryOp callInStrOutStr(UnaryOperator<String> func) {
    return val -> {
      try {
        return StringT.stringOf(func.apply(((String) val.value())));
      } catch (RuntimeException e) {
        if (e instanceof org.projectnessie.cel.OperationAbortedException aborted) {
          throw aborted;
        }
        return Err.newErr(e, "%s", e.getMessage());
      }
    };
  }

  public static UnaryOp callInStrArrayOutStr(Function<String[], String> func) {
    return val -> withStrings(val, func);
  }

  public static BinaryOp callInStrArrayStrOutStr(BiFunction<String[], String, String> func) {
    return (lhs, rhs) -> withStrings(lhs, strings -> func.apply(strings, (String) rhs.value()));
  }

  /**
   * Calls a function with the elements of a list of strings. An element that is an error or unknown
   * is the result.
   */
  private static Val withStrings(Val list, Function<String[], String> func) {
    try {
      // Val.value() returns an array for some lists and a java.util.List for others.
      List<String> strings = new ArrayList<>();
      IteratorT elements = ((Lister) list).iterator();
      var controller = OperationCheckpoints.currentController();
      while (elements.hasNext() == BoolT.True) {
        controller.checkpoint();
        Val element = elements.next();
        if (Util.isUnknownOrError(element)) {
          return element;
        }
        if (!(element instanceof StringT)) {
          return Err.newTypeConversionError(element.type(), StringT.StringType);
        }
        strings.add((String) element.value());
      }
      return StringT.stringOf(func.apply(strings.toArray(new String[0])));
    } catch (OperationAbortedException e) {
      throw e;
    } catch (RuntimeException e) {
      return Err.newErr(e, "%s", e.getMessage());
    }
  }

  private static int getIntValue(IntT value) {
    Long longValue = (Long) value.value();
    if (longValue > Integer.MAX_VALUE || (longValue < Integer.MIN_VALUE)) {
      throw new RuntimeException(String.format("Integer %d value overflow", longValue));
    }
    return longValue.intValue();
  }
}
