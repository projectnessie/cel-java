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

import static org.projectnessie.cel.common.types.Err.errDurationOutOfRange;
import static org.projectnessie.cel.common.types.Err.errDurationOverflow;
import static org.projectnessie.cel.common.types.Err.newTypeConversionError;
import static org.projectnessie.cel.common.types.Err.noSuchOverload;
import static org.projectnessie.cel.common.types.IntT.intOfCompare;
import static org.projectnessie.cel.common.types.StringT.stringOf;
import static org.projectnessie.cel.common.types.TimestampT.timestampOf;
import static org.projectnessie.cel.common.types.Types.boolOf;
import static org.projectnessie.cel.common.types.Util.unequal;

import com.google.protobuf.Any;
import com.google.protobuf.Value;
import java.math.BigInteger;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.projectnessie.cel.common.types.Overflow.OverflowException;
import org.projectnessie.cel.common.types.ref.BaseVal;
import org.projectnessie.cel.common.types.ref.Type;
import org.projectnessie.cel.common.types.ref.TypeEnum;
import org.projectnessie.cel.common.types.ref.Val;
import org.projectnessie.cel.common.types.traits.Adder;
import org.projectnessie.cel.common.types.traits.Comparer;
import org.projectnessie.cel.common.types.traits.Negater;
import org.projectnessie.cel.common.types.traits.Receiver;
import org.projectnessie.cel.common.types.traits.Subtractor;
import org.projectnessie.cel.common.types.traits.Trait;

/**
 * Duration type that implements ref.Val and supports add, compare, negate, and subtract operators.
 * This type is also a receiver which means it can participate in dispatch to receiver functions.
 */
public final class DurationT extends BaseVal
    implements Adder, Comparer, Negater, Receiver, Subtractor {

  /** DurationType singleton. */
  public static final Type DurationType =
      TypeT.newTypeValue(
          TypeEnum.Duration,
          Trait.AdderType,
          Trait.ComparerType,
          Trait.NegatorType,
          Trait.ReceiverType,
          Trait.SubtractorType);

  // Like Go's Duration, the supported range is the number of nanoseconds that an int64 can hold.
  // These are the whole seconds of the limits.
  public static final long minDurationSeconds = -9223372036L;
  public static final long maxDurationSeconds = 9223372036L;

  private static final int NANOS_PER_SECOND = 1_000_000_000;

  /** More digits before the decimal point are always out of range, even as nanoseconds. */
  private static final int MAX_INTEGER_DIGITS = 19;

  /** More digits after the decimal point are below a nanosecond, even as hours. */
  private static final int MAX_FRACTION_DIGITS = 30;

  /**
   * Parses a duration like {@code 1h30m}, {@code -1.5s}, or {@code 0}.
   *
   * <p>The sign applies to all components. The units are {@code h}, {@code m}, {@code s}, {@code
   * ms}, {@code us}, and {@code ns}. Use {@link #rangeCheck()} to check that the result is in the
   * supported range.
   *
   * @throws DateTimeException if the text isn't a duration
   */
  public static DurationT durationOf(String s) {
    int length = s.length();
    int pos = 0;
    boolean negative = false;
    if (length > 0 && (s.charAt(0) == '-' || s.charAt(0) == '+')) {
      negative = s.charAt(0) == '-';
      pos++;
    }
    if (pos == length) {
      throw invalidDuration(s);
    }
    if (pos == length - 1 && s.charAt(pos) == '0') {
      return new DurationT(Duration.ZERO);
    }
    BigInteger nanos = BigInteger.ZERO;
    while (pos < length) {
      int start = pos;
      pos = skipDigits(s, pos);
      int end = pos;
      int fractionStart = pos;
      if (pos < length && s.charAt(pos) == '.') {
        fractionStart = ++pos;
        pos = skipDigits(s, pos);
      }
      if (start == end && fractionStart == pos) {
        throw invalidDuration(s);
      }
      int fractionEnd = pos;
      long unit;
      if (s.startsWith("ns", pos)) {
        unit = 1L;
        pos += 2;
      } else if (s.startsWith("us", pos)
          || s.startsWith("\u00b5s", pos)
          || s.startsWith("\u03bcs", pos)) {
        unit = 1_000L;
        pos += 2;
      } else if (s.startsWith("ms", pos)) {
        unit = 1_000_000L;
        pos += 2;
      } else if (s.startsWith("s", pos)) {
        unit = NANOS_PER_SECOND;
        pos++;
      } else if (s.startsWith("m", pos)) {
        unit = 60L * NANOS_PER_SECOND;
        pos++;
      } else if (s.startsWith("h", pos)) {
        unit = 3600L * NANOS_PER_SECOND;
        pos++;
      } else {
        throw invalidDuration(s);
      }
      nanos = nanos.add(componentNanos(s, start, end, fractionStart, fractionEnd, unit));
    }
    BigInteger[] parts =
        (negative ? nanos.negate() : nanos)
            .divideAndRemainder(BigInteger.valueOf(NANOS_PER_SECOND));
    if (parts[0].bitLength() >= Long.SIZE - 1) {
      return new DurationT(Duration.ofSeconds(negative ? Long.MIN_VALUE : Long.MAX_VALUE));
    }
    return new DurationT(Duration.ofSeconds(parts[0].longValue(), parts[1].longValue()));
  }

  private static BigInteger componentNanos(
      String s, int start, int end, int fractionStart, int fractionEnd, long unit) {
    while (start < end && s.charAt(start) == '0') {
      start++;
    }
    BigInteger nanos = BigInteger.ZERO;
    if (end - start > MAX_INTEGER_DIGITS) {
      nanos = BigInteger.ONE.shiftLeft(Long.SIZE);
    } else if (end > start) {
      nanos = new BigInteger(s.substring(start, end));
    }
    nanos = nanos.multiply(BigInteger.valueOf(unit));
    if (fractionStart < fractionEnd) {
      BigInteger fraction =
          new BigInteger(
              s.substring(
                  fractionStart, Math.min(fractionEnd, fractionStart + MAX_FRACTION_DIGITS)));
      int digits = Math.min(fractionEnd - fractionStart, MAX_FRACTION_DIGITS);
      nanos =
          nanos.add(fraction.multiply(BigInteger.valueOf(unit)).divide(BigInteger.TEN.pow(digits)));
    }
    return nanos;
  }

  private static int skipDigits(String s, int pos) {
    while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
      pos++;
    }
    return pos;
  }

  private static DateTimeException invalidDuration(String s) {
    return new DateTimeException("Cannot parse duration '" + s + "'");
  }

  public static DurationT durationOf(com.google.protobuf.Duration d) {
    return new DurationT(Duration.ofSeconds(d.getSeconds(), d.getNanos()));
  }

  public static DurationT durationOf(Duration d) {
    return new DurationT(d);
  }

  private static final Map<String, Function<Duration, Val>> durationZeroArgOverloads =
      Map.of(
          Overloads.TimeGetHours,
          DurationT::timeGetHours,
          Overloads.TimeGetMinutes,
          DurationT::timeGetMinutes,
          Overloads.TimeGetSeconds,
          DurationT::timeGetSeconds,
          Overloads.TimeGetMilliseconds,
          DurationT::timeGetMilliseconds);

  private final Duration d;

  private DurationT(Duration d) {
    this.d = d;
  }

  /**
   * Returns this value or a CEL error when it is outside the range of CEL durations, about 292
   * years in both directions.
   */
  public Val rangeCheck() {
    try {
      // The result is not used, this only checks that it is an int64.
      d.toNanos();
      return this;
    } catch (ArithmeticException e) {
      return errDurationOutOfRange;
    }
  }

  /** Add implements traits.Adder.Add. */
  @Override
  public Val add(Val other) {
    switch (other.type().typeEnum()) {
      case Duration:
        try {
          return durationOf(Overflow.addDurationChecked(d, ((DurationT) other).d)).rangeCheck();
        } catch (OverflowException e) {
          return errDurationOverflow;
        }
      case Timestamp:
        try {
          return timestampOf(Overflow.addTimeDurationChecked((ZonedDateTime) other.value(), d));
        } catch (OverflowException e) {
          return errDurationOverflow;
        }
    }
    return noSuchOverload(this, "add", other);
  }

  /** Compare implements traits.Comparer.Compare. */
  @Override
  public Val compare(Val other) {
    if (!(other instanceof DurationT)) {
      return noSuchOverload(this, "compare", other);
    }
    Duration o = ((DurationT) other).d;
    return intOfCompare(d.compareTo(o));
  }

  /** ConvertToNative implements ref.Val.ConvertToNative. */
  @SuppressWarnings({"removal", "unchecked"})
  @Override
  public <T> T convertToNative(Class<T> typeDesc) {
    if (Duration.class.isAssignableFrom(typeDesc)) {
      return (T) d;
    }
    if (com.google.protobuf.Duration.class == typeDesc || typeDesc == Object.class) {
      return (T) pbVal();
    }
    if (Any.class == typeDesc) {
      return (T) Any.pack(pbVal());
    }
    if (Long.class == typeDesc) {
      return (T) Long.valueOf(toJavaLong());
    }
    if (String.class == typeDesc) {
      // CEL follows the proto3 to JSON conversion.
      return (T) toPbString();
    }
    if (typeDesc == Val.class || typeDesc == DurationT.class) {
      return (T) this;
    }
    if (typeDesc == Value.class) {
      // CEL follows the proto3 to JSON conversion.
      return (T) Value.newBuilder().setStringValue(toPbString()).build();
    }
    throw new RuntimeException(
        String.format(
            "native type conversion error from '%s' to '%s'", DurationType, typeDesc.getName()));
  }

  private com.google.protobuf.Duration pbVal() {
    return com.google.protobuf.Duration.newBuilder()
        .setSeconds(wholeSeconds(d))
        .setNanos(nanosOfSecond(d))
        .build();
  }

  /** Returns the seconds rounded toward zero. {@link Duration#getSeconds()} rounds down. */
  private static long wholeSeconds(Duration d) {
    return d.isNegative() && d.getNano() != 0 ? d.getSeconds() + 1 : d.getSeconds();
  }

  /** Returns the part below {@link #wholeSeconds}, which has the same sign. */
  private static int nanosOfSecond(Duration d) {
    return d.isNegative() && d.getNano() != 0 ? d.getNano() - NANOS_PER_SECOND : d.getNano();
  }

  private long toJavaLong() {
    try {
      return d.toNanos();
    } catch (ArithmeticException e) {
      return d.isNegative() ? Long.MIN_VALUE : Long.MAX_VALUE;
    }
  }

  /** Returns the seconds with the digits of the fraction that are needed, such as {@code -1.5s}. */
  private String toPbString() {
    long seconds = wholeSeconds(d);
    int nanos = Math.abs(nanosOfSecond(d));
    if (nanos == 0) {
      return seconds + "s";
    }
    String fraction = Integer.toString(NANOS_PER_SECOND + nanos).substring(1);
    int end = fraction.length();
    while (fraction.charAt(end - 1) == '0') {
      end--;
    }
    // Zero seconds have no sign.
    String sign = d.isNegative() ? "-" : "";
    return sign + Math.abs(seconds) + '.' + fraction.substring(0, end) + 's';
  }

  /** ConvertToType implements ref.Val.ConvertToType. */
  @Override
  public Val convertToType(Type typeValue) {
    return switch (typeValue.typeEnum()) {
      case String -> stringOf(toPbString());
      case Int -> IntT.intOf(toJavaLong());
      case Duration -> this;
      case Type -> DurationType;
      default -> newTypeConversionError(DurationType, typeValue);
    };
  }

  /** Equal implements ref.Val.Equal. */
  @Override
  public Val equal(Val other) {
    return switch (other.type().typeEnum()) {
      case Duration -> boolOf(d.equals(((DurationT) other).d));
      default -> unequal(other);
    };
  }

  /** Negate implements traits.Negater.Negate. */
  @Override
  public Val negate() {
    try {
      return durationOf(Overflow.negateDurationChecked(d)).rangeCheck();
    } catch (OverflowException e) {
      return errDurationOverflow;
    }
  }

  /** Receive implements traits.Receiver.Receive. */
  @Override
  public Val receive(String function, String overload, Val... args) {
    if (args.length == 0) {
      Function<Duration, Val> f = durationZeroArgOverloads.get(function);
      if (f != null) {
        return f.apply(d);
      }
    }
    return noSuchOverload(this, function, overload, args);
  }

  /** Subtract implements traits.Subtractor.Subtract. */
  @Override
  public Val subtract(Val other) {
    if (!(other instanceof DurationT)) {
      return noSuchOverload(this, "subtract", other);
    }
    try {
      return durationOf(Overflow.subtractDurationChecked(d, ((DurationT) other).d)).rangeCheck();
    } catch (OverflowException e) {
      return errDurationOverflow;
    }
  }

  /** Type implements ref.Val.Type. */
  @Override
  public Type type() {
    return DurationType;
  }

  /** Value implements ref.Val.Value. */
  @Override
  public Object value() {
    return d;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (o == null || getClass() != o.getClass()) {
      return false;
    }
    DurationT durationT = (DurationT) o;
    return Objects.equals(d, durationT.d);
  }

  @Override
  public int hashCode() {
    // Same value as Objects.hash(super.hashCode(), d), without the varargs array and boxing.
    return 31 * (31 + super.hashCode()) + Objects.hashCode(d);
  }

  public static Val timeGetHours(Duration duration) {
    return IntT.intOf(TimeUnit.SECONDS.toHours(wholeSeconds(duration)));
  }

  public static Val timeGetMinutes(Duration duration) {
    return IntT.intOf(TimeUnit.SECONDS.toMinutes(wholeSeconds(duration)));
  }

  public static Val timeGetSeconds(Duration duration) {
    return IntT.intOf(wholeSeconds(duration));
  }

  public static Val timeGetMilliseconds(Duration duration) {
    return IntT.intOf(TimeUnit.NANOSECONDS.toMillis(nanosOfSecond(duration)));
  }
}
