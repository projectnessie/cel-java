# Running CEL-Spec conformance tests against CEL-Java

The CEL-Java conformance suite is a JUnit test suite that reads upstream CEL-Spec
simple testdata from the `submodules/cel-spec` Git submodule.

Run it with:

```shell
./gradlew :cel-conformance:test
```

The suite does not require Bazel, Go, a separate conformance server, or the old
upstream `simple_test` binary.

## Test selection

The curated conformance file list and skip list live in:

```text
conformance/src/test/java/org/projectnessie/cel/conformance/SimpleConformanceTest.java
```

Each skip uses the upstream conformance path:

```text
file/section/test
```

or a whole-section path:

```text
file/section
```

Unmatched skips fail the test suite, so stale skips are visible when upstream
testdata changes.

The list also contains the files for extension libraries, optionals, and type
deduction. Give a reason for each new skip.

## Evaluation modes

Every selected case runs in several modes: with native evaluation enabled and
disabled, optimized, with state tracking, exhaustive evaluation, and partial
evaluation, and with an exact aggregate registry. For an expected error, the
suite checks only that evaluation fails, not the text of the error.
