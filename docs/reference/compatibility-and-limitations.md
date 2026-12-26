# Compatibility and limitations

This page collects boundaries that affect dependency selection, expression portability, and
security assumptions.

## Java and build requirements

Published CEL-Java libraries target Java 17. The repository build must run on Java 21 or newer; it
compiles library bytecode with a Java 17 release target. The two Quarkus smoke applications target
Java 21.

## Supported releases

Only the latest published CEL-Java release receives security fixes. Older releases are not
supported; see the [security policy](../../SECURITY.md).

CEL-Java does not promise binary compatibility between every pre-1.0 release. Keep CEL-Java modules
on one version through the BOM and test application expressions when upgrading.

## Upgrading from 0.8.0

Custom functions, libraries, type adapters and providers, `Val` types, activations, and decorators
that only use the public interfaces need no change, except for the entries below.

Dependencies and Java API:

- The artifact `cel-generated-antlr` no longer exists. Remove a direct dependency on it. The parser
  classes `ParseError` and `StringCharStream` are gone too.
- The BOM no longer manages `cel-conformance`, which is not meant for applications.
- The implementations nested in `Activation`, `AttributeFactory`, `Dispatcher`, `Interpretable`,
  `InterpretablePlanner`, and `Interpreter` are no longer public, for example `EvalConst`,
  `MapActivation`, and `AbsoluteAttribute`. Use the interfaces and their factory methods.
- `InterpretableDecorator.maybeBuildListLiteral` and `maybeBuildMapLiteral` cannot be called from
  other packages.
- An implementation of `ExprHelper` must also implement `literalNull` and the `fold` method with two
  iteration variables.
- `ObjectT` no longer implements `TypeAdapter`, and `TypeErrors.unknownType` is gone.

Behavior of the Java API:

- A list in a map converts to a `List` if the target is `Object`. It was an `Object[]`.
- A `Supplier` in the input map stays in that map. Its value replaced it.
- An `Env` cannot be changed after its first check. `EnvOption`s that are applied later throw an
  `IllegalStateException`.
- A type name cannot be registered again with another kind or other traits.
- A syntax error is always reported as an issue. `Env.compile` could throw a
  `NullPointerException`.
- `null` no longer converts to the number 0 for the target types `Integer` and `int`, which include
  32-bit integer fields in message literals. The conversion is an error.

Expressions that give another result. CEL-Java 0.8.0 differed from the CEL specification or from
cel-go in these cases, so check stored expressions that rely on the old results:

| Topic | Now | Before |
| --- | --- | --- |
| Time zone of a timestamp | Timestamps are always in UTC: `timestamp('2024-01-07T10:00:00+02:00').getHours()` is 8. Pass a time zone to the getter for local time. | 10, and the offset was part of the string and of `==` |
| `getDayOfWeek()` | 0 for Sunday | 7 for Sunday |
| Unknown time zones, for example `'No/Where'` or `'europe/berlin'` | Error | UTC |
| Dates and times that do not exist, for example February 30 or 24:00 | Error | The nearest valid time |
| Duration strings | The units `h`, `m`, `s`, `ms`, `us`, and `ns`, with fractions: `duration('1.5h')` | Days, such as `1d`, were valid. `ms`, `us`, and fractions except of seconds were errors. `-1h30m` was minus 30 minutes. |
| Text of a duration | `string(duration('1.5s'))` is `1.5s` | `1.500000s` |
| `==` for a timestamp or duration and a value of another type | `false` | Error |
| Positions in `charAt`, `indexOf`, `lastIndexOf`, and `substring` | Count code points, like `size` | Counted UTF-16 units, which differ after characters such as emoji |
| `split` | Keeps empty strings at the end: `'a,,'.split(',')` has three elements | Removed them |
| `<` and `>` for strings | Order by code point | Order by UTF-16 unit |
| `<`, `<=`, `>`, `>=` for a string and `null` | Error | `false` |
| Escapes for surrogates, such as `'\uD83D\uDE00'` | Syntax error. Use `'\U0001F600'`. | A string that is not valid Unicode |
| Unsigned 32-bit Protobuf values above 2^31 | The value in the message | A value near 2^64 |
| Numbers of more than 32 bits for a repeated enum field | Error | Cut off to 32 bits |
| `==` for Protobuf messages | Compares field by field. A message with a NaN is not equal to itself, and `Any` fields are equal if their content is. | `Message.equals` |
| `!-x`, `-!x` | Syntax error, as in the CEL grammar | A type error or an exception |
| `__result__` as the variable of a macro such as `map` | An issue when compiling | Accepted, with wrong results for `exists_one` |
| Map literals with a key that is not a `bool`, `int`, `uint`, or `string` | Error | Accepted, except for `null` |

Limits for expressions:

- The recursion limit of the parser, 250 levels, now also counts chains such as `a + b + c` and
  `a.b.c`, because later steps recurse over them. Chains of `&&` or `||` have no such limit. Longer
  chains could work before, or end with a `StackOverflowError`.
- The type of an expression can consist of at most 1,000 parts, so that a short expression cannot
  produce a type of exponential size.

## CEL language and protocol baseline

The repository’s conformance module runs test data from the pinned CEL specification submodule.
The current language-definition baseline used for enum behavior is CEL-Spec v0.25.2.

Protocol representations such as `ParsedExpr` and `CheckedExpr` are useful interchange structures,
but an `Ast` is not advertised as a version-independent serialized-script format. Checked
expressions require their reference and type maps, and newer expression forms or source-position
details may not round-trip through older protocol consumers.

Pin compatible protocol and CEL-Java versions and test the particular syntax/features used before
persisting or exchanging ASTs.

## Protocol Buffer runtime selection

Regular modular deployments must include exactly one generated artifact:

- `cel-generated-pb` for the current Protobuf runtime;
- `cel-generated-pb3` for the Protobuf 3 runtime line.

Both define the same generated CEL protocol classes. They cannot coexist on one classpath. See
[Artifacts](artifacts.md).

Protocol Buffer enums are CEL `int` values under the project’s language baseline. The optional
strong-enum interpretation from newer CEL work is not enabled because it is mutually incompatible
with integer enum semantics.

## Regular expressions

CEL-Java defaults to `RegexEngine.JAVA` to retain compatibility with existing CEL-Java expressions.
Java’s regular-expression syntax and backtracking behavior are therefore the default semantics of
the standard `matches` function. The Java engine recurses for some patterns, for example
`^([a-z]|-)+$`. If an input of a few thousand characters exceeds the stack of the thread, `matches`
is an evaluation error.

`RegexEngine.RE2` opts into RE2/J. It provides RE2 syntax and non-backtracking execution, but some
Java constructs—such as backreferences and lookaround—are not part of RE2. Switching engines can
make an existing pattern invalid or change its accepted syntax. Configure and test the engine as
part of the application’s expression contract.

## Numeric conversions

CEL numeric types are distinct:

- `int` is signed 64-bit;
- `uint` is unsigned 64-bit;
- `double` is IEEE-754 double precision.

CEL-Java follows its pinned CEL conformance behavior for conversions, including truncation of
in-range finite `double` values toward zero when converting to `int` or `uint`. Out-of-range,
infinite, and NaN conversions produce CEL errors.

Integer result conversions to Java `int` and 32-bit wrappers are range checked. Conversion from CEL
`double` to Java `float` follows Java narrowing-cast behavior and can produce infinity for a finite
value outside the float range.

## Java object access

The default type system does not expose arbitrary Java classes through unrestricted reflection.
Use explicitly registered Protocol Buffer messages, a Jackson registry, or a custom
adapter/provider.

Jackson 2 and Jackson 3 are separate integration modules. Register every root or recursively
referenced application class that the chosen registry requires before checking. Jackson property
names—not necessarily Java field names—are the CEL field names.

## Native evaluation

Native evaluation means direct evaluation over supported Java-native representations. It does not
mean Java source generation, bytecode generation, JNI, ahead-of-time compilation, or CPU-native
code.

It is an internal planning choice for eligible checked expressions, with fallback to established
CEL value evaluation. Applications must not depend on a particular node being native-eligible.
Options that require complete interpreter observation select established planning. See
[Native evaluation](../internals/native-evaluation.md).

## Resource safety

CEL restricts side effects and does not provide general recursion, but that does not make every
expression or input cheap. Input-dependent comprehensions, large aggregate traversal, dynamic
regular expressions, and custom overloads can consume significant CPU and memory.

CEL-Java has parser recursion and source-size limits plus opt-in controlled operations for
cooperative cancellation, monotonic elapsed time, executing-thread CPU/allocation, and structural
AST limits. It does not provide a general evaluation step, retained-heap, result-size, or
comprehension-iteration budget. The cost API reports a heuristic interval; it does not enforce one.

Applications that accept untrusted expressions or unbounded input must apply their own controls:
expression admission and feature policy, input-size limits, controlled operations, an appropriate
isolation boundary, and limits around custom functions. Cancellation is cooperative and cannot
preempt arbitrary Java callbacks. See
[Resource controls and cancellation](../advanced/resource-controls-and-cancellation.md).

## Input mutation

Inputs to `Program.eval(...)` or `Script.execute(...)`, including values reachable from a supplied
map, must not be mutated while evaluation is running. CEL-Java may retain or lazily adapt aggregates
and object metadata. Concurrent collection classes do not create a stable logical snapshot.

## Parser options

The low-level parser defaults to recursion depth 250 and 100,000 Unicode code points. Its
`errorRecoveryLimit` property is currently stored but not enforced. None of these settings limits
runtime evaluation.

## Extension availability

CEL-Java includes optional, string, math, network, encoder, and Protocol Buffer extension
libraries; see [Bundled extensions](../guides/extensions.md). The CEL JSON conversion extension is
not currently provided as a bundled library.
