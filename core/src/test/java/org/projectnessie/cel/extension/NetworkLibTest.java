/*
 * Copyright (C) 2026 The Authors of CEL-Java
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.projectnessie.cel.Env.newEnv;
import static org.projectnessie.cel.common.types.BoolT.False;
import static org.projectnessie.cel.common.types.BoolT.True;
import static org.projectnessie.cel.common.types.IntT.intOf;
import static org.projectnessie.cel.common.types.StringT.stringOf;
import static org.projectnessie.cel.common.types.Types.boolOf;
import static org.projectnessie.cel.extension.NetworkLib.network;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.projectnessie.cel.Env;
import org.projectnessie.cel.Program;
import org.projectnessie.cel.Program.EvalResult;
import org.projectnessie.cel.common.types.Err;

class NetworkLibTest {

  @Test
  void canonicalizesIpStrings() {
    assertEvaluates("string(ip('2001:db8::68'))", stringOf("2001:db8::68"));
  }

  @ParameterizedTest
  @CsvSource({
    "::, ::",
    "::1, ::1",
    "1::, 1::",
    "0:0:0:0:0:0:0:0, ::",
    "0:0:0:1:0:0:0:0, 0:0:0:1::",
    "1:0:0:2:0:0:0:3, 1:0:0:2::3",
    "1:0:0:2:3:0:0:4, 1::2:3:0:0:4",
    "1:0:2:3:4:5:6:7, 1:0:2:3:4:5:6:7",
    "1:2:3:4:5:6:7::, 1:2:3:4:5:6:7:0",
    "2001:DB8::00aB, 2001:db8::ab",
    "::1.2.3.4, ::102:304",
    "64:ff9b::192.0.2.33, 64:ff9b::c000:221",
    "1:2:3:4:5:6:1.2.3.4, 1:2:3:4:5:6:102:304",
    "0.0.0.0, 0.0.0.0",
    "255.255.255.255, 255.255.255.255"
  })
  void readsAndPrintsAddresses(String text, String canonical) {
    assertEvaluates("isIP('" + text + "')", True);
    assertEvaluates("string(ip('" + text + "'))", stringOf(canonical));
    assertEvaluates("ip('" + canonical + "') == ip('" + text + "')", True);
    assertEvaluates("ip.isCanonical('" + text + "')", boolOf(text.equals(canonical)));
    assertEvaluates("string(cidr('" + text + "/0'))", stringOf(canonical + "/0"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        ":",
        ":::",
        ":1",
        "1:",
        "::1:",
        "1::2::3",
        "1:2:3:4:5:6:7",
        "1:2:3:4:5:6:7:",
        "1:2:3:4:5:6:7:8:9",
        "::1:2:3:4:5:6:7:8",
        "1:2:3:4:5:6:7:8::",
        "::00001",
        "::g",
        "::\uff11",
        "[::1]",
        "::1%eth0",
        "::1/64",
        "::ffff:1.2.3.4",
        "1:2:3:4:5:6:7:1.2.3.4",
        "1:2:3:4:5:1.2.3.4",
        "::1.2.3",
        "::1.2.3.4:5",
        "localhost:80",
        "zz:zz",
        "1.2.3",
        "1.2.3.4.5",
        "1.2.3.",
        "1.2.3.256",
        "1.2.3.04",
        "+1.2.3.4",
        "1.2.3.-0",
        "\uff11.2.3.4",
        " 1.2.3.4",
        "1.2.3.4:80"
      })
  void rejectsOtherText(String text) {
    assertEvaluates("isIP('" + text + "')", False);
    assertThat(evaluate("ip('" + text + "')").getVal()).isInstanceOf(Err.class);
    assertThat(evaluate("cidr('" + text + "/8')").getVal()).isInstanceOf(Err.class);
  }

  @Test
  void ipv4MappedAddresses() {
    assertEvaluates("ip('::ffff:7f00:1') == ip('127.0.0.1')", True);
    assertEvaluates("ip('::ffff:7f00:1').isLoopback()", True);
    assertThat(evaluate("cidr('::ffff:7f00:1/24')").getVal()).isInstanceOf(Err.class);
    assertThat(evaluate("cidr('::ffff:7f00:1/120')").getVal()).isInstanceOf(Err.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "+8", "-0", "08", "33", "1000", "\uff18", " 8", "8/8", "4294967304"})
  void rejectsPrefixLengths(String prefix) {
    assertThat(evaluate("cidr('10.0.0.0/" + prefix + "')").getVal()).isInstanceOf(Err.class);
  }

  @ParameterizedTest
  @CsvSource({
    "8.8.8.8, true",
    "10.0.0.1, true",
    "2001:db8::1, true",
    "fc00::1, true",
    "127.0.0.1, false",
    "127.8.9.10, false",
    "::1, false",
    "169.254.169.254, false",
    "fe80::1, false",
    "febf::1, false",
    "224.0.0.1, false",
    "ff02::1, false",
    "0.0.0.0, false",
    "::, false",
    "255.255.255.255, false"
  })
  void globalUnicast(String text, boolean expected) {
    assertEvaluates("ip('" + text + "').isGlobalUnicast()", boolOf(expected));
  }

  @ParameterizedTest
  @CsvSource({
    "224.0.0.1, true",
    "224.0.1.1, false",
    "ff02::1, true",
    "ff12::1, true",
    "ff05::1, false",
    "fe02::1, false"
  })
  void linkLocalMulticast(String text, boolean expected) {
    assertEvaluates("ip('" + text + "').isLinkLocalMulticast()", boolOf(expected));
  }

  @Test
  void checksIpProperties() {
    assertEvaluates("ip('192.168.0.1').family()", intOf(4));
    assertEvaluates("ip('fe80::1').isLinkLocalUnicast()", True);
  }

  @Test
  void checksCidrContainment() {
    assertEvaluates("cidr('192.168.0.0/24').containsIP('192.168.0.1')", True);
    assertEvaluates("cidr('192.168.0.0/24').containsCIDR('192.168.0.0/23')", False);
  }

  @Test
  void rejectsInvalidIpLiterals() {
    EvalResult result = evaluate("ip('192.168.0.1.0')");

    assertThat(result.getVal()).isInstanceOf(Err.class);
    assertThat(result.getVal().toString()).contains("parse error");
  }

  @Test
  void rejectsCidrArgumentToIsIpAtCheckTime() {
    Env env = newEnv(network());

    Env.AstIssuesTuple compiled = env.compile("isIP(cidr('192.168.0.0/24'))");

    assertThat(compiled.hasIssues()).isTrue();
    assertThat(compiled.getIssues().getErrors())
        .extracting(error -> error.getMessage())
        .containsExactly("found no matching overload for 'isIP' applied to '(net.CIDR)'");
  }

  private static void assertEvaluates(String expression, Object expectedValue) {
    assertThat(evaluate(expression).getVal()).isEqualTo(expectedValue);
  }

  private static EvalResult evaluate(String expression) {
    Env env = newEnv(network());
    Env.AstIssuesTuple parsed = env.parse(expression);
    assertThat(parsed.hasIssues()).isFalse();

    Env.AstIssuesTuple checked = env.check(parsed.getAst());
    assertThat(checked.hasIssues()).isFalse();

    Program program = env.program(checked.getAst());
    return program.eval(Map.of());
  }
}
