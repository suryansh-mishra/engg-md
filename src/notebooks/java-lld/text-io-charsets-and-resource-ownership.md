---
title: "Text I/O, charsets and resource ownership"
subtitle: "Bytes become text only through a charset, files and readers must be closed by whoever owns them, and input needs limits you choose before the data arrives."
description: "Read and write text with an explicit UTF-8 charset, see strict versus lenient decoding on malformed bytes, decide who closes a reader, and bound lines and line length so bad input cannot exhaust memory."
readingTime: "13 min"
---

Programs read files, network messages and test fixtures. Three decisions hide in every such read: how bytes turn into characters, who is responsible for closing the source, and how much input you are willing to accept. Getting any of them implicit is the usual cause of "works on my machine" bugs, leaked file handles and out-of-memory crashes. This lesson makes each explicit, using a small text reader that is fully tested.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/text-io-charsets-and-resource-ownership.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/text-io-charsets-and-resource-ownership.svg" width="960" height="540" loading="lazy" alt="Left: the byte pair C3 A9 flows through two decoders; UTF-8 yields the single character e-acute, ISO-8859-1 yields two characters A-tilde and copyright sign. Middle: the malformed bytes C3 28 are rejected by a strict reader with MalformedInputException but become a replacement character in lenient decoding. Right: an ownership diagram where the caller opens, passes and closes a reader and the reading method never closes it, with a close counter showing 0 inside and 1 after the try block. Bottom: a bounded reader with a maximum of lines and characters per line." /></a>
  <figcaption>Figure 1. Charset, ownership and bounds: three explicit choices around every read.</figcaption>
</figure>

## Bytes and characters

A file contains **bytes**. Text needs **characters**. A **charset** is the mapping between them; **UTF-8** is the common one and encodes each character as one to four bytes. The test shows this directly: `"é".getBytes(StandardCharsets.UTF_8)` has length 2, not 1. If you decode those two bytes with a different charset such as ISO-8859-1, which maps each byte to one character, you get two characters, `"Ã©"`. The test `decodingWithTheWrongCharsetProducesDifferentText` asserts exactly that. No exception, no warning: the text is just wrong. This is the classic garbled-accent bug.

The fix is to name the charset every time you cross the boundary, using the constants in `StandardCharsets`.[^std-charsets] Several convenience methods in the standard library use "the default charset" when you do not pass one, and the `String` documentation says so for its constructors that omit it.[^string-api] A program whose behaviour depends on an environment setting is one you cannot reproduce in a test, so the example code passes `StandardCharsets.UTF_8` everywhere. (I read that the default is "the default charset" without verifying on this machine what it resolves to, so I make no claim about it.)

## Strict versus lenient decoding

What should happen when bytes are not valid in the charset? In UTF-8, a byte `0xC3` must be followed by a byte in the range `0x80` to `0xBF`; the test feeds `0xC3` followed by `(` (`0x28`), which is invalid. Two behaviours exist:

- **Strict:** `Files.newBufferedReader(path, charset)` is documented so that "the Reader methods that read from the file throw IOException if a malformed or unmappable byte sequence is read".[^files-api] The test asserts a `MalformedInputException` (a subclass of `IOException`) from `readLinesStrict`.
- **Lenient:** `new String(bytes, UTF_8)` does not report; the `String` documentation says malformed sequences are replaced "with this charset's default replacement string", and that you should use `CharsetDecoder` for more control.[^string-api] The test asserts the result is `"ok\uFFFD(\n"`, where `\uFFFD` is the replacement character, a black-diamond question mark in many fonts. The damage is hidden inside the data.

Underneath, `CharsetDecoder` has three actions for bad input, `REPORT`, `REPLACE` and `IGNORE`, and the documentation states "the default action for malformed-input and unmappable-character errors is to report them".[^decoder-api][^action-api] So strict is what you get from the decoder when you do nothing special, and lenient is what the `String` constructor chooses for you.

When should you pick each? Choose strict when the data is supposed to be valid and silently altered text would corrupt something downstream: identifiers, configuration, financial files. Choose lenient only when approximate display text is acceptable, such as showing a user-supplied filename in a log. Make that choice visible in a method name, as the example does with `decodeLenient`.

## Who closes the reader

Files and network connections hold operating-system resources. A resource you open and never close leaks, and the program eventually runs out of handles. Closing is covered by [exceptions and try-with-resources](/java-lld/exceptions-and-try-with-resources/); here the question is *whose job it is*. The rule is: **the code that opens a resource owns it and closes it; code that is handed a resource borrows it and does not close it.**

```java
public static List<String> readLinesStrict(Path file, int maxLines, int maxLineChars) throws IOException {
    try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
        return readBounded(reader, maxLines, maxLineChars);
    }
}
```

`readLinesStrict` opens the reader, so it owns it and `try` closes it even if reading throws. It delegates to `readBounded(Reader reader, ...)`, which takes a reader from its caller and must leave it open. The test makes the ownership visible with `CloseCountingReader`, a small `FilterReader` that counts calls to `close()`:

```java
CloseCountingReader owned = new CloseCountingReader(reader("x\ny"));
try (owned) {
    TextIo.readBounded(new BufferedReader(owned), 10, 10);
    assertEquals(0, owned.closeCalls());   // the reading method did not close it
}
assertEquals(1, owned.closeCalls());       // the owner did, exactly once
```

(`try (owned)` is allowed because `owned` is an effectively final variable, a term explained in [lambdas, functional interfaces and streams](/java-lld/lambdas-functional-interfaces-and-streams/). The block closes it at the end.) Zero closes inside, one after. If `readBounded` closed its argument, a caller that wanted to keep reading, or to close it in its own `finally`, would be surprised; and if neither side closed it, it would leak. The `Closeable` documentation adds that if the stream is already closed, invoking `close` has no effect, so a second close is harmless, but ownership still has to be unambiguous so that *someone* closes it exactly once.[^closeable-api] Document ownership in the Javadoc of any method that accepts a stream or reader.

## Bounding the input

A method that reads "a line" with no limit can be made to allocate arbitrary memory: a peer sends gigabytes without a newline. The fix is to choose limits up front and reject input that breaks them. `readBounded(reader, maxLines, maxLineChars)` does this:

```java
if (current.length() == maxLineChars) {
    throw new TextLimitException("line longer than " + maxLineChars + " characters");
}
current.append((char) c);
```

The check happens *before* appending, so the buffer never exceeds the limit. Likewise `addLine` refuses to add past `maxLines`. The tests assert `readBounded(reader("a\nb\nc"), 2, 10)` and `readBounded(reader("abcdef"), 10, 5)` both throw `TextLimitException`, and that non-positive limits throw `IllegalArgumentException`. `TextLimitException` extends `IOException`, a checked exception, so a caller cannot forget to decide what an oversized input means: reject the request, truncate, or alert.

The reader loop also recognises all three line terminators. The test `readsLinesWithAnyLineSeparatorAndDropsNoFinalEmptyLine` reads `"a\nb\r\nc\rd"` and gets `[a, b, c, d]`; `"a\n\n"` gives `[a, ""]` (the blank line is kept), and empty input gives no lines. The method needs `mark()` and `reset()` to peek past a `\r` for a following `\n`, and refuses readers that do not support it, so it asks for a `BufferedReader`. The `BufferedReader` documentation also advises wrapping one around any reader whose `read()` is costly, because unbuffered reads go to the underlying source each time.[^buffered-api]

## Writing

`writeLines` uses a try-with-resources `BufferedWriter` with UTF-8. Closing a writer flushes it, so the file is complete after the block; forgetting to close or flush a buffered writer can leave the tail of the data unwritten. The round-trip test writes `café`, `naïve` and `日本` and reads them back equal, which is only true because both sides name UTF-8.

## Failure traces

1. **Garbled accents:** reader and writer use different charsets, or one uses the platform default. Output differs between machines.
2. **Silent corruption:** lenient decoding of data that should be valid. Names or IDs contain U+FFFD and later comparisons fail mysteriously.
3. **Leaked handle:** a method opens a reader, throws before `close()`, and nobody else knows it exists. Fix with try-with-resources.
4. **Double ownership:** a callee closes a borrowed reader and the caller then reads from it and fails.
5. **Unbounded read:** an endpoint reads a whole line or file into memory with no limit.

## Edge cases

- **A final line without a terminator** is still a line, as `"a\nb\r\nc\rd"` shows for `d`.
- **Characters outside the basic range** occupy two Java `char` values, so a `maxLineChars` limit counts `char` units, not visible characters ([primitives, strings, boxing and overflow](/java-lld/primitives-strings-boxing-and-overflow/)). For memory protection that is the right unit.
- **Byte limits versus character limits.** If you are protecting a byte budget, bound the bytes read from the stream instead; the example bounds characters.
- **Deserialization.** Do not read objects from untrusted byte streams with Java object serialization; the course uses text and explicit parsing, and the supporting code uses none.
- **Temporary files in tests.** The tests use a JUnit `@TempDir` so no files persist.

## Trade-offs

| Choice | Gain | Cost | Use when |
| --- | --- | --- | --- |
| Explicit UTF-8 | Reproducible across machines | One more argument | Always, at a boundary |
| Platform default charset | Shorter call | Environment-dependent behaviour | Almost never in server code |
| Strict decoding | Bad data is detected early | Must handle `IOException` | Identifiers, configuration, money |
| Lenient decoding | Never throws | Hides damage | Display text only |
| Method owns the resource | Closed in one place | Cannot reuse the stream afterwards | Convenience wrappers around a path |
| Caller owns the resource | Composable, reusable stream | Caller must close | Parsers that take a `Reader` |
| Bounded read | Predictable memory | Must choose limits and handle rejection | Any input you do not control |

## Exercise: a bounded key-value reader

Write `Map<String,String> readSettings(Reader reader, int maxLines, int maxLineChars)` that accepts lines of the form `key=value`, ignores blank lines and lines starting with `#`, rejects a line without `=` or with an empty key, and rejects duplicate keys. Reuse `TextIo.readBounded`. Provide a path-based overload that opens the file itself.

Acceptance criteria: tests for a valid file, a comment and a blank line, a missing `=`, an empty key, a duplicate key, an oversized line, and a file containing malformed UTF-8; a close-count test proving the `Reader` overload never closes its argument and the path overload leaves no open handle on failure; and a sentence stating which exception types you chose for malformed content versus oversized input, and why.

<details class="knowledge-check">
<summary>Check your answers</summary>

Parse with `line.indexOf('=')`, trimming key and value; split on the first `=` only so values may contain `=`. Return an unmodifiable copy (for example via `Map.copyOf`, which also rejects `null`). For duplicates, check `map.containsKey` before `put` and throw; `put` alone would overwrite silently.

Reasonable exception choices: oversized input raises `TextLimitException` (an input-resource problem, reused from `readBounded`); malformed content raises `IllegalArgumentException` or a small checked `SettingsFormatException` carrying the line number, because the file is readable but wrong. Either is defensible if documented; mixing them without a reason is the mistake.

The path overload should be `try (BufferedReader r = Files.newBufferedReader(path, UTF_8)) { return readSettings(r, ...); }`. The strict UTF-8 reader throws `MalformedInputException`, which you can test by writing bytes `0xC3 0x28` as in the lesson. For the close-count test, wrap a `StringReader` in `CloseCountingReader` and assert 0 after the call; the path version needs no count because try-with-resources closes it.

Common mistakes: closing the borrowed reader inside the parser, using `Files.readAllLines` with no bound, and relying on the default charset.

</details>

**Takeaway:** Name the charset, choose strict or lenient on purpose, let the code that opens a resource close it, and set limits on lines and line length before reading untrusted input.

Evidence: [TextIo.java](/examples/java-lld/src/main/java/lld/m02/textiocharsetsandresourceownership/TextIo.java), [CloseCountingReader.java](/examples/java-lld/src/main/java/lld/m02/textiocharsetsandresourceownership/CloseCountingReader.java), [TextLimitException.java](/examples/java-lld/src/main/java/lld/m02/textiocharsetsandresourceownership/TextLimitException.java), [the test](/examples/java-lld/src/test/java/lld/m02/textiocharsetsandresourceownership/TextIoCharsetsAndResourceOwnershipTest.java). Run `mvn -Dtest='lld.m02.textiocharsetsandresourceownership.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 6 tests, 0 failures. The exercise, the platform default charset and the effect of an unflushed writer were not run. Related: [exceptions and try-with-resources](/java-lld/exceptions-and-try-with-resources/), next [collection contracts and unmodifiable views](/java-lld/collection-contracts-and-unmodifiable-views/).

## References

[^std-charsets]: Oracle, [Java SE 21 API, `java.nio.charset.StandardCharsets`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/charset/StandardCharsets.html), as retrieved: constant `Charset` objects including UTF-8 and ISO-8859-1.
[^string-api]: Oracle, [Java SE 21 API, `java.lang.String`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/String.html), as retrieved: constructors that take a `Charset`, replacement of malformed sequences with the charset's default replacement string, use of `CharsetDecoder` for more control, and constructors that use the default charset.
[^files-api]: Oracle, [Java SE 21 API, `java.nio.file.Files.newBufferedReader(Path, Charset)`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/file/Files.html), as retrieved: reads throw `IOException` if a malformed or unmappable byte sequence is read.
[^decoder-api]: Oracle, [Java SE 21 API, `java.nio.charset.CharsetDecoder`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/charset/CharsetDecoder.html), as retrieved: default replacement `"\uFFFD"`; the default action for malformed-input and unmappable-character errors is to report them.
[^action-api]: Oracle, [Java SE 21 API, `java.nio.charset.CodingErrorAction`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/charset/CodingErrorAction.html), as retrieved: `IGNORE`, `REPLACE` and `REPORT`.
[^closeable-api]: Oracle, [Java SE 21 API, `java.io.Closeable`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/io/Closeable.html), as retrieved: closing an already closed stream has no effect; implementations should release resources before throwing.
[^buffered-api]: Oracle, [Java SE 21 API, `java.io.BufferedReader`](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/io/BufferedReader.html), as retrieved: buffers characters, and it is advisable to wrap it around any reader whose `read()` is costly.
