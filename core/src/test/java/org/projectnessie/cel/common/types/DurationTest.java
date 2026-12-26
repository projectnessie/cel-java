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

import static java.time.Duration.ofNanos;
import static java.time.Duration.ofSeconds;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.projectnessie.cel.common.types.BoolT.False;
import static org.projectnessie.cel.common.types.BoolT.True;
import static org.projectnessie.cel.common.types.DurationT.DurationType;
import static org.projectnessie.cel.common.types.DurationT.durationOf;
import static org.projectnessie.cel.common.types.Err.errDurationOutOfRange;
import static org.projectnessie.cel.common.types.IntT.IntNegOne;
import static org.projectnessie.cel.common.types.IntT.IntOne;
import static org.projectnessie.cel.common.types.IntT.IntType;
import static org.projectnessie.cel.common.types.IntT.IntZero;
import static org.projectnessie.cel.common.types.IntT.intOf;
import static org.projectnessie.cel.common.types.StringT.StringType;
import static org.projectnessie.cel.common.types.StringT.stringOf;
import static org.projectnessie.cel.common.types.TypeT.TypeType;
import static org.projectnessie.cel.common.types.UintT.UintType;

import com.google.protobuf.Any;
import com.google.protobuf.Value;
import java.time.DateTimeException;
import java.time.Duration;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.projectnessie.cel.common.types.ref.Val;

public class DurationTest {

  @Test
  void durationAdd() {
    Duration dur = ofSeconds(7506);
    DurationT d = durationOf(dur);

    assertThat(d.add(d).equal(durationOf(ofSeconds(15012)))).isSameAs(True);

    assertThat(durationOf(ofSeconds(Long.MAX_VALUE)).add(durationOf(ofSeconds(1L))))
        .matches(Err::isError);

    assertThat(durationOf(ofSeconds(Long.MIN_VALUE)).add(durationOf(ofSeconds(-1L))))
        .matches(Err::isError);

    assertThat(durationOf(ofNanos(Long.MAX_VALUE - 1)).add(durationOf(ofNanos(1L))).value())
        .isEqualTo(ofNanos(Long.MAX_VALUE));
    assertThat(durationOf(ofNanos(Long.MIN_VALUE + 1)).add(durationOf(ofNanos(-1L))).value())
        .isEqualTo(ofNanos(Long.MIN_VALUE));
    assertThat(durationOf(ofNanos(Long.MAX_VALUE)).add(durationOf(ofNanos(1L))))
        .isSameAs(errDurationOutOfRange);
    assertThat(durationOf(ofNanos(Long.MIN_VALUE)).add(durationOf(ofNanos(-1L))))
        .isSameAs(errDurationOutOfRange);
  }

  @Test
  void durationCompare() {
    DurationT d = durationOf(ofSeconds(7506));
    DurationT lt = durationOf(ofSeconds(-10));
    assertThat(d.compare(lt)).isSameAs(IntOne);
    assertThat(lt.compare(d)).isSameAs(IntNegOne);
    assertThat(d.compare(d)).isSameAs(IntZero);
    assertThat(d.compare(False)).matches(Err::isError);
  }

  @Test
  void durationConvertToNative() {
    DurationT dur = durationOf(Duration.ofSeconds(7506, 1000));

    com.google.protobuf.Duration val = dur.convertToNative(com.google.protobuf.Duration.class);
    assertThat(val)
        .isEqualTo(
            com.google.protobuf.Duration.newBuilder().setSeconds(7506).setNanos(1000).build());

    assertThat(val)
        .extracting(
            com.google.protobuf.Duration::getSeconds, com.google.protobuf.Duration::getNanos)
        .containsExactly(((Duration) dur.value()).getSeconds(), ((Duration) dur.value()).getNano());

    Duration valD = dur.convertToNative(Duration.class);
    assertThat(valD).isEqualTo(dur.value());
  }

  @Test
  void durationConvertToNative_Any() {
    DurationT d = durationOf(Duration.ofSeconds(7506, 1000));
    Any val = d.convertToNative(Any.class);
    Any want =
        Any.pack(com.google.protobuf.Duration.newBuilder().setSeconds(7506).setNanos(1000).build());
    assertThat(val).isEqualTo(want);
  }

  @Test
  void durationConvertToNative_Error() {
    Value val = durationOf(Duration.ofSeconds(7506, 1000)).convertToNative(Value.class);
    Value want = Value.newBuilder().setStringValue("7506.000001s").build();
    assertThat(val).isEqualTo(want);
  }

  @Test
  void durationConvertToNative_Json() {
    Value val = durationOf(Duration.ofSeconds(7506, 1000)).convertToNative(Value.class);
    Value want = Value.newBuilder().setStringValue("7506.000001s").build();
    assertThat(val).isEqualTo(want);
  }

  @Test
  void durationConvertToType_Identity() {
    DurationT d = durationOf(ofSeconds(7506, 1000));

    assertThat(d.convertToType(IntType).value()).isEqualTo(7506000001000L);
    assertThat(d.convertToType(DurationType).equal(d)).isSameAs(True);
    assertThat(d.convertToType(TypeType)).isSameAs(DurationType);
    assertThat(d.convertToType(UintType)).matches(Err::isError);
    assertThat(d.convertToType(StringType).value().toString()).isEqualTo("7506.000001s");
  }

  @Test
  void durationNegate() {
    Val neg = durationOf(ofSeconds(1234, 1)).negate();
    Duration want = ofSeconds(-1234, -1);
    assertThat(neg.value()).isEqualTo(want);
    assertThat(durationOf(ofSeconds(Long.MIN_VALUE)).negate()).matches(Err::isError);
    assertThat(durationOf(ofNanos(Long.MAX_VALUE)).negate().value())
        .isEqualTo(ofNanos(Long.MIN_VALUE + 1));
    assertThat(durationOf(ofNanos(Long.MIN_VALUE)).negate()).isSameAs(errDurationOutOfRange);
  }

  @Test
  void durationGetHours() {
    DurationT d = durationOf(ofSeconds(7506, 0));
    Val hr = d.receive(Overloads.TimeGetHours, Overloads.DurationToHours);
    assertThat(hr.equal(intOf(2))).isSameAs(True);
  }

  @Test
  void durationGetMinutes() {
    DurationT d = durationOf(ofSeconds(7506, 0));
    Val min = d.receive(Overloads.TimeGetMinutes, Overloads.DurationToMinutes);
    assertThat(min.equal(intOf(125))).isSameAs(True);
  }

  @Test
  void durationGetSeconds() {
    DurationT d = durationOf(ofSeconds(7506, 0));
    Val sec = d.receive(Overloads.TimeGetSeconds, Overloads.DurationToSeconds);
    assertThat(sec.equal(intOf(7506))).isSameAs(True);
  }

  @Test
  void durationGetMilliseconds() {
    DurationT d = durationOf(ofSeconds(7506, 321456789));
    Val min = d.receive(Overloads.TimeGetMilliseconds, Overloads.DurationToMilliseconds);
    assertThat(min.equal(intOf(321))).isSameAs(True);
  }

  @Test
  void durationSubtract() {
    DurationT d = durationOf(ofSeconds(7506, 0));

    assertThat(d.subtract(d).convertToType(IntType).equal(IntZero)).isSameAs(True);

    assertThat(durationOf(ofSeconds(Long.MAX_VALUE)).subtract(durationOf(ofSeconds(-1L))))
        .matches(Err::isError);

    assertThat(durationOf(ofSeconds(Long.MIN_VALUE)).subtract(durationOf(ofSeconds(1L))))
        .matches(Err::isError);

    assertThat(durationOf(ofNanos(Long.MAX_VALUE)).subtract(durationOf(ofNanos(-1L))))
        .isSameAs(errDurationOutOfRange);
    assertThat(durationOf(ofNanos(Long.MIN_VALUE)).subtract(durationOf(ofNanos(1L))))
        .isSameAs(errDurationOutOfRange);
  }

  @ParameterizedTest
  @CsvSource({
    "0, 0s",
    "-0, 0s",
    "1h30m, 5400s",
    "-1h30m, -5400s",
    "+1h, 3600s",
    "1.5h, 5400s",
    "-23.4s, -23.4s",
    "-0.5s, -0.5s",
    "1h34us, 3600.000034s",
    "1m1ms, 60.001s",
    "1s500ms, 1.5s",
    "300ms, 0.3s",
    "5us, 0.000005s",
    "5\u00b5s, 0.000005s",
    "5\u03bcs, 0.000005s",
    "1ns, 0.000000001s",
    "-1ns, -0.000000001s",
    "1.000000001s, 1.000000001s",
    ".5s, 0.5s",
    "5.s, 5s",
    "007s, 7s",
    "1.9999999999s, 1.999999999s",
    "2562047us, 2.562047s",
    "9223372036.854775807s, 9223372036.854775807s",
    "9223372036854775807ns, 9223372036.854775807s",
    "-9223372036854775808ns, -9223372036.854775808s"
  })
  void parseAndPrint(String text, String expected) {
    Val duration = stringOf(text).convertToType(DurationType);
    assertThat(duration).isInstanceOf(DurationT.class);
    assertThat(duration.convertToType(StringType).value()).isEqualTo(expected);
    assertThat(duration.convertToNative(Value.class).getStringValue()).isEqualTo(expected);
    // The text is itself a duration.
    assertThat(stringOf(expected).convertToType(DurationType)).isEqualTo(duration);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "", "-", "+", ".", "s", ".s", "1", "0.5", "00", "1d", "1D", "1H", "1DT2H", "T5s", "PT1s",
        "1w", "1m-5s", "--1s", " 1s", "1s ", "1 s", "1.2.3s", "1e3s", "1,5s", "1sec", "\u0661s"
      })
  void rejectsOtherText(String text) {
    assertThatThrownBy(() -> durationOf(text)).isInstanceOf(DateTimeException.class);
    assertThat(stringOf(text).convertToType(DurationType)).matches(Err::isError);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "9223372036854775808ns",
        "-9223372036854775809ns",
        "9223372036.854775808s",
        "2562048h",
        "-2562048h",
        "9223372036s1s",
        "99999999999999999999h",
        "-99999999999999999999999999999999999999999999h1ns"
      })
  void outOfRange(String text) {
    assertThat(stringOf(text).convertToType(DurationType)).isSameAs(errDurationOutOfRange);
  }

  @ParameterizedTest
  @CsvSource({
    // duration, hours, minutes, seconds, milliseconds
    "-1.5s, 0, 0, -1, -500",
    "-1.234s, 0, 0, -1, -234",
    "-3599.5s, 0, -59, -3599, -500",
    "-3600s, -1, -60, -3600, 0",
    "-0.0005s, 0, 0, 0, 0",
    "3599.5s, 0, 59, 3599, 500"
  })
  void partsAreRoundedTowardZero(
      String text, long hours, long minutes, long seconds, long milliseconds) {
    DurationT duration = durationOf(text);
    assertThat(duration.receive(Overloads.TimeGetHours, Overloads.DurationToHours))
        .isEqualTo(intOf(hours));
    assertThat(duration.receive(Overloads.TimeGetMinutes, Overloads.DurationToMinutes))
        .isEqualTo(intOf(minutes));
    assertThat(duration.receive(Overloads.TimeGetSeconds, Overloads.DurationToSeconds))
        .isEqualTo(intOf(seconds));
    assertThat(duration.receive(Overloads.TimeGetMilliseconds, Overloads.DurationToMilliseconds))
        .isEqualTo(intOf(milliseconds));
  }

  @Test
  void negativeProtobufDuration() {
    com.google.protobuf.Duration message =
        com.google.protobuf.Duration.newBuilder().setSeconds(-1).setNanos(-500_000_000).build();
    DurationT duration = durationOf(message);
    assertThat(duration.value()).isEqualTo(Duration.ofMillis(-1500));
    assertThat(duration.convertToNative(com.google.protobuf.Duration.class)).isEqualTo(message);
  }

  @Test
  void textDoesNotDependOnTheLocale() {
    Locale locale = Locale.getDefault();
    try {
      Locale.setDefault(Locale.forLanguageTag("fa-IR-u-nu-arabext"));
      assertThat(durationOf("90m").convertToType(StringType)).isEqualTo(stringOf("5400s"));
      assertThat(durationOf("1.5s").convertToType(StringType)).isEqualTo(stringOf("1.5s"));
    } finally {
      Locale.setDefault(locale);
    }
  }
}
