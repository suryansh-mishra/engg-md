---
title: "Primitives, strings, boxing and overflow"
subtitle: "Java's number types are fixed-width and silent about overflow, strings are immutable sequences of 16-bit units, and boxed numbers are objects with an identity that == compares. Each rule has a bug waiting behind it."
description: "Learn fixed-width integer arithmetic and silent wraparound, exact-arithmetic alternatives, integer division and remainder signs, narrowing, floating-point error, Integer caching, null unboxing, string immutability and UTF-16 length, each with an executed test."
readingTime: "14 min"
---

Most defects that survive code review in business code come from a value that was not the size, sign, precision or identity the author assumed: a balance that wrapped negative, a percentage that rounded wrong, a comparison that said two equal numbers were different. This lesson covers the small set of number and string rules in Java that cause them. It assumes you know what a variable and a function are, and nothing about Java's types beyond that.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/primitives-strings-boxing-and-overflow.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/primitives-strings-boxing-and-overflow.svg" width="960" height="540" loading="lazy" alt="Left: an int number line as a circle where 2147483647 plus 1 wraps to negative 2147483648, with Math.addExact shown throwing instead. Middle: a row of boxes for byte, short, char, int and long with their ranges, and narrowing keeping only low bits. Right: two Integer references to 127 pointing at one cached object but two references to 1000 pointing at two objects, and a String of length 2 holding one code point." /></a>
  <figcaption>Figure 1. Integers are fixed-width and wrap; narrowing keeps low bits; boxed numbers compare by identity with ==; string length counts 16-bit units.</figcaption>
</figure>

## Primitive types and their limits

Java has eight *primitive* types: values stored directly, not as objects. The integer ones are fixed-width. The specification gives their ranges: `byte` -128 to 127, `short` -32768 to 32767, `int` -2147483648 to 2147483647, `long` -9223372036854775808 to 9223372036854775807, and `char`, an unsigned 16-bit value from 0 to 65535.[^jls-int] There is also `boolean`, `float` and `double`.

Because the width is fixed, the arithmetic is arithmetic *modulo* the width. If a result does not fit, Java does not raise an error. The specification says integer operators "do not indicate overflow or underflow in any way": the result is the low-order bits of the mathematical result.[^jls-ops] The first test shows it:

```java
public static int wrappingAdd(int left, int right) { return left + right; }
// wrappingAdd(Integer.MAX_VALUE, 1) == Integer.MIN_VALUE
```

On my run `Integer.MAX_VALUE + 1` printed `-2147483648`. A balance of two billion cents plus a deposit becomes a large negative number, and a later `if (balance < 0)` check might even catch it, by accident.

### Exact arithmetic

When wrapping would be a bug, use the exact methods, which "throw an exception if the result overflows":

```java
public static int exactAdd(int left, int right) { return Math.addExact(left, right); }
public static long addCents(long left, long right) { return Math.addExact(left, right); }
```

`Math.addExact(Integer.MAX_VALUE, 1)` throws `ArithmeticException`, as does `addExact` of `Long.MAX_VALUE` and 1.[^api-math] Money is held in `long` minor units (cents), added with `addExact`, never as `double`.

### Mixing widths

If you add an `int` and a `long`, the `int` is first widened to `long`, which is lossless. The classic trap is doing the arithmetic in `int` and widening afterwards. I ran both forms:

```java
long big   = Integer.MAX_VALUE + 1;     // -2147483648: the addition wrapped before widening
long bigOk = Integer.MAX_VALUE + 1L;    //  2147483648: the 1L forces long arithmetic
```

The first line prints `-2147483648`; widening the already-wrapped value does not recover it.

## Division, remainder and negative numbers

Integer division discards the fraction toward zero, and `%` is defined so that `(a/b)*b + (a%b)` equals `a`, which makes the remainder take the sign of the *dividend*.[^jls-div] The parameterized test checks four sign combinations:

| `dividend / divisor` | quotient | remainder |
| --- | --- | --- |
| 7 / 2 | 3 | 1 |
| -7 / 2 | -3 | -1 |
| 7 / -2 | -3 | 1 |
| -7 / -2 | 3 | -1 |

(In the test source, `@ParameterizedTest` with `@CsvSource` runs the same test body once per row of input data.) So `-1 % 5` is `-1`, not `4`, and using it as an array index throws. For wrapping an index around a length, use `Math.floorMod`, whose result "has the same sign as the divisor y or is zero":[^api-math] `floorMod(-1, 5)` is 4 and `floorMod(7, 5)` is 2. Dividing by zero in integer arithmetic throws `ArithmeticException`; in floating point it produces infinity or NaN.

## Narrowing

Converting a wider integer type to a narrower one is a *narrowing primitive conversion*. The specification says it "simply discards all but the n lowest order bits", and that this "may cause the sign of the resulting value to differ from the sign of the input value".[^jls-narrow] The test asserts that `(int) (1L << 32)` is 0 and `(int) 0xFFFF_FFFFL` is -1. I also ran `(int) 3_000_000_000L`, which gives `-1294967296`. The safe form is `Math.toIntExact(long)`, which throws `ArithmeticException` when the value does not fit, so an id or count that grew past `int` fails loudly instead of corrupting data.

`Math.abs(Integer.MIN_VALUE)` is a related surprise. The negative range is one larger than the positive, so the absolute value cannot be represented, and the API documents that "the result is that same value, which is negative".[^api-math] The test asserts it. `Math.absExact` throws in that case instead.

## The subtraction comparison bug

This is the case the first-tests lesson promised, where a wrapped value is not caught. A comparison method must return a negative, zero or positive number. It is tempting to write:

```java
public static int brokenCompare(int left, int right) { return left - right; }
```

For small values it works. For `left = Integer.MAX_VALUE` and `right = -1` the true difference is 2147483648, which does not fit, so it wraps to a negative number, and the method claims the larger number is smaller. The test asserts `brokenCompare(Integer.MAX_VALUE, -1) < 0` while `Integer.compare(Integer.MAX_VALUE, -1) > 0`. A sort using the broken version can put elements in the wrong order for exactly the large inputs your tests never contained. Use `Integer.compare`, `Long.compare` or `Double.compare`. [Ordering, comparators and sorted collections](/java-lld/ordering-comparators-and-sorted-collections/) shows how an inconsistent ordering breaks a sorted collection.

## Floating point

`double` represents numbers in binary floating point, so most decimal fractions are approximations. The test asserts `0.1 + 0.2 == 0.3` is `false`; the sum printed on my run as `0.30000000000000004`. Never compare floating-point results with `==` and never hold money in them. Where decimal exactness matters, `java.math.BigDecimal` adds the decimals exactly (`new BigDecimal("0.1").add(new BigDecimal("0.2"))` printed `0.3`) at a cost in speed and verbosity; for most money logic in this course, whole `long` cents are simpler.

## Boxing, identity and null

Collections in the next module hold objects, not primitives, so each primitive has a *wrapper class*: `Integer` for `int`, `Long` for `long`, `Character` for `char`. The compiler converts automatically in both directions: boxing wraps an `int` into an `Integer`, unboxing unwraps it. Two rules produce bugs.

**Identity versus value.** `==` on two `Integer` variables compares references, not numbers. Boxing calls `Integer.valueOf`, which "will always cache values in the range -128 to 127, inclusive, and may cache other values outside of this range".[^api-integer] My probe printed true for two boxes of 127 and false for two boxes of 1000 on this JDK; the test asserts only what the API guarantees: identity is true for 127 and -128, and `equals` is true for 1000. Code that compares boxed numbers with `==` passes tests that use small numbers and fails in production with larger ones. Compare with `equals`, or unbox first.

**Unboxing null.** Converting a `null` `Integer` to `int` throws `NullPointerException`; the specification states that "if r is null, unboxing conversion throws a NullPointerException".[^jls-box] The test `unboxingNullThrowsNullPointerException` shows `unbox(null)` throwing. The failure often appears in an innocent-looking `int total = map.get(key)` when the key is absent.

## Strings

A `String` is an immutable sequence: "Strings are constant; their values cannot be changed after they are created", which is why they can be shared safely.[^api-string] `original.concat("!")` returns a new object and leaves `original` unchanged; the test asserts `"ok"` and `"ok!"` coexist.

`==` on strings is identity, like any reference. A string literal such as `"ready"` is a shared constant, and `new String("ready")` makes a distinct object, so `literal == constructed` is false while `literal.equals(constructed)` is true. The test asserts both. Always use `equals` for content.

Length is in *UTF-16 code units*. The API states a string is "in the UTF-16 format in which supplementary characters are represented by surrogate pairs" and that "index values refer to char code units, so a supplementary character uses two positions in a String".[^api-string] The emoji U+1F600 has `length()` 2 but `codePointCount` 1, as the test asserts. A `char` is a 16-bit unsigned integer, so it takes part in arithmetic: `'b' + 1` is the `int` 99, and `(char) ('b' + 1)` is `'c'`. User-visible "characters" can still span several code points (letters with combining accents, for example); that case is outside this lesson and is not tested here. Text encodings for bytes are covered in [text I/O, charsets and resource ownership](/java-lld/text-io-charsets-and-resource-ownership/).

## Edge cases

- **Compound assignment hides narrowing.** `byteValue += 1` casts back to `byte` automatically and wraps; `byteValue = byteValue + 1` does not compile.
- **`long` literals need `L`.** `3000000000` as an `int` literal is a compile error; `3_000_000_000L` is fine. Underscores in numbers are only for readability.
- **Integer division by a literal.** `5 / 2` is `2`; `5 / 2.0` is `2.5`; I ran both.
- **`NaN`.** A floating-point `NaN` is not equal to anything including itself, so use `Double.isNaN` or `Double.compare`.
- **String concatenation in loops** creates a new string each time; use `StringBuilder` for many appends.
- **Case conversion needs a locale.** `toUpperCase(Locale.ROOT)` avoids machine-dependent results, as in `Sku` from [identity, equality and hashCode](/java-lld/identity-equality-and-hashcode/).

## Trade-offs

| Need | Choice | Gain | Cost |
| --- | --- | --- | --- |
| Money amount | `long` cents with `addExact` | Exact, fast, fails on overflow | You format and convert yourself |
| Money with decimals/rounding rules | `BigDecimal` | Exact decimals, explicit rounding | Slower, verbose, easy to misuse `equals` |
| Counter that must not wrap | `Math.addExact` | Loud failure | Needs exception handling |
| Hash or cyclic counter | Plain `int` arithmetic | Wrap is intended | Must be commented as intentional |
| Number comparison | `Integer.compare` | Never overflows | None |
| Optional numeric value | `Integer` (nullable) | Can say "absent" | Unboxing can throw; `==` trap |

## Exercise: a safe counter and a bad comparator

Write `SafeMath` with `addPositive(int a, int b)` that rejects negative inputs with `IllegalArgumentException` and throws `ArithmeticException` on overflow without using `Math.addExact`, by checking `a > Integer.MAX_VALUE - b` first. Add `compareByDifference(int, int)` (the broken one) and `compareSafely(int, int)`.

Acceptance criteria: tests at `MAX_VALUE`, `MAX_VALUE - 1` plus 1, and 0; a test pair that shows the broken comparison giving the wrong sign for `(Integer.MAX_VALUE, -1)` while the safe one is correct; one test proving two `Integer` objects boxed from 1000 are `equals` but you do not assert anything about `==`; and a sentence explaining why you did not assert on `==`.

<details class="knowledge-check">
<summary>Check your answers</summary>

For the overflow check, with `b >= 0` the sum overflows exactly when `a > Integer.MAX_VALUE - b`; the subtraction cannot overflow because `b` is non-negative. So `addPositive(Integer.MAX_VALUE, 1)` throws, `addPositive(Integer.MAX_VALUE - 1, 1)` returns `Integer.MAX_VALUE`, and `addPositive(0, 0)` returns 0. `compareSafely` returns `Integer.compare(a, b)`. The broken comparison gives a negative number for `(MAX_VALUE, -1)` because the difference wraps, while the safe one gives a positive.

The sentence: the API guarantees caching only from -128 to 127, so whether two boxes of 1000 are the same object is unspecified; a test asserting it either way would test one JDK's behaviour rather than a guarantee.

A frequent mistake is checking `a + b < 0` after the addition. That works for two non-negative operands only because a wrapped sum of two non-negative ints is always negative, but it fails for general signed inputs, so check before adding.

</details>

**Takeaway:** Fixed-width integers wrap silently, so use `addExact` and `toIntExact` where wrapping is a bug and `Integer.compare` for ordering. Keep money in whole `long` cents, compare boxed values and strings with `equals`, and remember that `String.length()` counts UTF-16 units, not user-perceived characters.

Evidence: [NumericFacts.java](/examples/java-lld/src/main/java/lld/m02/primitivesstringsboxingandoverflow/NumericFacts.java), [BoxingAndStrings.java](/examples/java-lld/src/main/java/lld/m02/primitivesstringsboxingandoverflow/BoxingAndStrings.java), [the test](/examples/java-lld/src/test/java/lld/m02/primitivesstringsboxingandoverflow/PrimitivesStringsBoxingAndOverflowTest.java). Run `mvn -Dtest='lld.m02.primitivesstringsboxingandoverflow.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 13 test executions, 0 failures. The printed values quoted from a probe (`0.30000000000000004`, `1000` boxes not identical, `-1294967296`, the `long big` pair, `5 / 2.0`) come from a scratch program run on the same JDK and are not part of the shipped tests. The `byte +=`, int-literal, NaN, `BigDecimal.equals` and exercise remarks were not run. Related: [exceptions and try-with-resources](/java-lld/exceptions-and-try-with-resources/), next [packages, access, static and nested types](/java-lld/packages-access-static-and-nested-types/).

## References

[^jls-int]: Oracle, [The Java Language Specification, Java SE 21 Edition](https://docs.oracle.com/javase/specs/jls/se21/html/jls-4.html), §4.2.1 Integral Types and Values: the ranges of `byte`, `short`, `int`, `long` and `char`.
[^jls-ops]: Oracle, JLS SE 21, §4.2.2 Integer Operations, with [§15.18.2 Additive Operators](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html): integer operators do not indicate overflow in any way; the result is the low-order bits of the mathematical result. Read earlier in this course's source set.
[^api-math]: Oracle, [Java SE 21 API, `java.lang.Math`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Math.html), as retrieved: `addExact(int, int)` and `addExact(long, long)` throw `ArithmeticException` on overflow; `toIntExact(long)`; `floorMod(int, int)` has the sign of the divisor or is zero; `abs(int)` of `Integer.MIN_VALUE` returns the same negative value while `absExact` throws.
[^jls-div]: Oracle, JLS SE 21, [§15.17.2 and §15.17.3](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html): integer division rounds toward zero; for integer operands `(a/b)*b + (a%b)` equals `a`; the result of floating-point remainder has the sign of the dividend. The sign claim for integer `%` follows from the identity and is confirmed by the executed table.
[^jls-narrow]: Oracle, JLS SE 21, [§5.1.3 Narrowing Primitive Conversion](https://docs.oracle.com/javase/specs/jls/se21/html/jls-5.html): narrowing of a signed integer discards all but the lowest-order bits and may change the sign.
[^api-integer]: Oracle, [Java SE 21 API, `java.lang.Integer`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Integer.html), `valueOf(int)`: always caches -128 to 127 inclusive and may cache other values.
[^jls-box]: Oracle, JLS SE 21, [§5.1.8 Unboxing Conversion](https://docs.oracle.com/javase/specs/jls/se21/html/jls-5.html): if the reference is null, unboxing conversion throws a `NullPointerException`.
[^api-string]: Oracle, [Java SE 21 API, `java.lang.String`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/String.html), as retrieved: strings are constant and immutable; UTF-16 representation with surrogate pairs; index values refer to `char` code units.
