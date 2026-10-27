---
title: "The Java 21 baseline and project layout"
subtitle: "Pin the language level, the runtime and the test library, put files where Maven looks, and record which runtime produced every result you claim."
description: "Compile with --release 21, enforce a Java 21 runtime, understand the src/main/java and src/test/java layout, and run a single test class with a Surefire selector so a claim of 'it passes' can be reproduced."
readingTime: "11 min"
---

If a lesson says "this prints 9" and your machine prints something else, one of three things changed: the code, the language level, or the runtime. This lesson makes the second and third explicit and checkable so that, from here on, a difference is a finding rather than a mystery. It also covers the two directories Maven reads, the one command shape used for every example in this course, and the evidence line you will write under every result.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/java-21-baseline-and-project-layout.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/java-21-baseline-and-project-layout.svg" width="960" height="540" loading="lazy" alt="A file tree of the example project with src/main/java and src/test/java mirroring the package lld.m01, feeding three gates in sequence: the enforcer checks the runtime is in [21,22), the compiler uses release 21 to reject newer language features and APIs, and Surefire runs the selected tests; below, a table contrasts what compile level and runtime each pin down." /></a>
  <figcaption>Figure 1. Three separate pins, each checked at a different moment: runtime range before compilation, language and API level during compilation, selected tests during the run.</figcaption>
</figure>

## Language level, API level and runtime are three facts

A Java program is fixed by more than its source text.

- The **language level** says which syntax the compiler accepts. A `switch` that matches on a type is not valid at level 17.
- The **API level** says which library classes and methods are visible. A method added in Java 22 should not compile if you claim Java 21.
- The **runtime** is the JVM that executes the compiled class files. Running on a newer JVM is possible, but then the observed behaviour is that JVM's behaviour.

The `--release N` option of `javac` fixes the first two at once: it compiles against the API of release N as well as the language rules, which the older `-source`/`-target` pair did not do for the library: JEP 247 says that by default `javac` compiles against the most recent platform APIs, so a program could accidentally use APIs that older platforms lack whatever `-source` and `-target` said.[^jep247] Maven's getting-started guide tells you to set `maven.compiler.release` and points to JEP 247 for the option.[^mvn] The runtime is a separate setting, and the course pom adds a check that the JVM running Maven is at least 21 and below 22. In pom terms that is the version range `[21,22)`, which Maven's enforcer plugin evaluates before compilation starts. A wrong JVM fails the build with a message instead of producing results nobody can compare.

Here is the probe class that makes the language level observable. It is deliberately tiny:

```java
public final class LanguageLevelProbe {
    public sealed interface Shape permits Square, Rectangle {}
    public record Square(int side) implements Shape {}
    public record Rectangle(int width, int height) implements Shape {}

    public static int area(Shape shape) {
        return switch (shape) {
            case Square square -> square.side() * square.side();
            case Rectangle rectangle -> rectangle.width() * rectangle.height();
        };
    }

    public static String describe(Shape shape) {
        return switch (shape) {
            case Square(int side) -> "square " + side;
            case Rectangle(int width, int height) -> "rectangle " + width + "x" + height;
        };
    }
}
```

You do not need to understand sealed types yet; [records, enums and sealed types](/java-lld/records-enums-and-sealed-types/) covers them. What matters here is what the file needs from the compiler. Record patterns in `switch` are the feature of JEP 440, final in Java 21, and a switch over a type with patterns is JEP 441, also final in 21.[^jdk21] I compiled this file with the JDK 21 compiler using `--release 17` and got two errors, "patterns in switch statements are not supported in -source 17" and "deconstruction patterns are not supported in -source 17", each with a hint to use `-source 21` or higher. With `--release 21` it compiles. The pin is therefore not cosmetic: lower the level and the build tells you.

## The runtime is recorded, not assumed

`RuntimeReport` turns the runtime into a value you can print under a result:

```java
public record RuntimeReport(int feature, String versionString, String vmName) {
    public static final int BASELINE_FEATURE = 21;

    public static RuntimeReport of(Runtime.Version version, String vmName) {
        return new RuntimeReport(version.feature(), version.toString(), vmName);
    }

    public static RuntimeReport current() {
        return of(Runtime.version(), System.getProperty("java.vm.name", "unknown"));
    }

    public boolean isBaseline() { return feature == BASELINE_FEATURE; }
}
```

Two design points are worth noting. First, `isBaseline` is an exact comparison, `==`, not "at least". A newer runtime can run Java 21 bytecode, so a `>=` test would accept it, but the course rule is that evidence comes from the baseline release. The test `newerRuntimeIsNotTheBaselineEvenThoughItCanRunReleaseTwentyOneBytecode` pins that decision using an artificial version string, so it can run on any JVM. Second, the factory takes a `Runtime.Version` as a parameter instead of always reading the real one. That is a small instance of a pattern that returns in [the eight-stage walkthrough](/java-lld/the-design-walkthrough-protocol/): make the hard-to-control input an argument so a test can supply it. The real runtime is read in exactly one method, `current()`, and one test uses it.

## Where files go

Maven expects production code under `src/main/java` and test code under `src/test/java`.[^layout] Beneath each, directories mirror package names, so the class `lld.m01.counter.Counter` lives in `src/main/java/lld/m01/counter/Counter.java`, and its test `CounterTest` in the same package under `src/test/java`. Putting a test in the same package lets it see package-private members, which [packages, access, static and nested types](/java-lld/packages-access-static-and-nested-types/) explains. Compiled classes and reports go to a build directory, by default `target`, and never into the source tree or the site's public assets. The course pom accepts `-Djava-lld.build.directory=<absolute path>` to relocate them; the default plain `mvn test` is unchanged for someone who downloads the example project.

| What | Location in the example project | Notes |
| --- | --- | --- |
| Production code | `src/main/java/lld/m01/...` | One package per lesson topic |
| Tests | `src/test/java/lld/m01/...` | Same package as the code under test |
| Build output | `target/` or the path in `-Djava-lld.build.directory` | Generated; never edit |
| Build definition | `pom.xml` | Pins release 21, JUnit 6.1.3, the Java range |

## One command shape for the whole course

Every lesson that has code gives an exact selector. The example project is under `public/examples/java-lld`, and from that directory:

```bash
mvn -Dtest='lld.m01.baseline.*Test' test
```

Surefire documents `-Dtest` for running a single test class, a pattern or a method, such as `-Dtest=TestCircle#mytest`.[^surefire] Quoting the pattern stops your shell from expanding the asterisk. Because the selector names one package, a failure in an unrelated lesson cannot stop yours from running, which is why each lesson ships its own package. To see the Java runtime Maven picked, run `mvn -version` first and look at the "Java version" line.

## A failure trace: the green build that proves nothing

1. You install a newer JDK for another project and leave it first on your path.
2. You run the example's tests. Without a runtime check, they pass on, say, a 26 runtime.
3. A lesson says that some iteration order is a JDK 21 observation. On your JVM it differs, or a test that is timing-sensitive behaves differently.
4. You conclude the lesson is wrong. The real problem is that the evidence came from a different runtime than the lesson claims.

With the enforcer rule the build in step 2 fails before any test runs, naming the allowed range. With `RuntimeReport` you can paste the baseline status under any result you quote. Both exist so that a mismatch is caught at the point it happens and not three lessons later.

## JUnit's own requirement

JUnit's user guide says it requires Java 17 or higher at runtime, and that you can still test code compiled with earlier JDKs.[^junit] Java 21 satisfies that, so the course pins JUnit 6.1.3 at the artifact level and Java 21 at the language and runtime levels, and neither pin is derived from the other.

## Trade-offs when pinning

| Choice | Gain | Cost | Use when |
| --- | --- | --- | --- |
| `--release 21` plus runtime range `[21,22)` | Results reproducible by anyone | Cannot try newer features | Course examples and anything quoted as evidence |
| `--release 21`, any newer runtime | Works on a modern laptop | A behaviour observation may differ from the lesson | Day-to-day work where you only need correctness |
| No pin | Zero setup friction | Mysterious differences | Throwaway experiments only |
| Preview features enabled | Early access | Not final; text may not match your compiler | Never in this course |

## Exercise: prove the pin works

1. From `public/examples/java-lld`, run `mvn -version` and write down the line showing the Java version.
2. Run `mvn -Dtest='lld.m01.baseline.*Test' test` and record the count of tests run.
3. In a scratch copy of `LanguageLevelProbe.java`, run `javac --release 17` on it and write down the first error message.
4. Write the evidence line you would put under this result.

Acceptance criteria: the evidence line contains the Java version string, the VM name, the selector you used and the numbers run, failed and skipped; you can state which of the three facts (language level, API level, runtime) each of the two commands in steps 2 and 3 fixes.

<details class="knowledge-check">
<summary>Check your evidence line</summary>

A good line looks like this, with your own values: `java 21.0.13+... (OpenJDK 64-Bit Server VM) - baseline; mvn -Dtest='lld.m01.baseline.*Test' test; tests 5, failures 0, errors 0, skipped 0`. The recorded Java version is the runtime fact. The `javac --release 17` command fixes the language level and the API level together, and it is the one that reports "patterns in switch statements are not supported in -source 17". The Maven test command exercises the runtime (checked by the enforcer range) and the library (JUnit 6.1.3).

If your step 3 error text differs, check which JDK is on your path: a compiler older than 21 may reject the file with a different message, which is the same lesson in another form.

</details>

**Takeaway:** Language level, API level and runtime are separate facts. Pin the first two with `--release 21`, check the third with a range, keep code and tests in the mirrored `src/main/java` and `src/test/java` trees, and write the evidence line under every result.

Evidence: [LanguageLevelProbe.java](/examples/java-lld/src/main/java/lld/m01/baseline/LanguageLevelProbe.java), [RuntimeReport.java](/examples/java-lld/src/main/java/lld/m01/baseline/RuntimeReport.java), [RuntimeReportTest.java](/examples/java-lld/src/test/java/lld/m01/baseline/RuntimeReportTest.java). Run `mvn -Dtest='lld.m01.baseline.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 5 tests, 0 failures. The `--release 17` compile errors quoted above come from a one-off `javac` run on the same file. Related: [the previous lesson](/java-lld/lld-scope-and-the-interview-loop/), [first tests with JUnit](/java-lld/first-tests-with-junit/), and for how test layers fit together, [testing boundaries and a practical test portfolio](/deployments/testing-boundaries-and-a-practical-test-portfolio/).

## References

[^mvn]: Apache Maven, [Maven in 5 Minutes](https://maven.apache.org/guides/getting-started/maven-in-five-minutes.html), as retrieved: sets `maven.compiler.release`, and says "To learn more about javac's --release option, see JEP 247."
[^layout]: Apache Maven, [Introduction to the Standard Directory Layout](https://maven.apache.org/guides/introduction/introduction-to-the-standard-directory-layout.html), as retrieved: `src/main/java` for application sources and `src/test/java` for test sources.
[^jep247]: OpenJDK, [JEP 247: Compile for Older Platform Versions](https://openjdk.org/jeps/247), "Motivation", as retrieved: "By default, however, javac compiles against the most-recent version of the platform APIs."
[^surefire]: Apache Maven Surefire Plugin, [Running a Single Test](https://maven.apache.org/surefire/maven-surefire-plugin/examples/single-test.html), as retrieved: `mvn -Dtest=TestCircle test`, patterns such as `TestCi*le`, and `-Dtest=TestCircle#mytest` for a method.
[^junit]: JUnit, [User Guide, "Supported Java Versions"](https://docs.junit.org/6.1.3/user-guide/), as retrieved: "JUnit requires Java 17 (or higher) at runtime. However, you can still test code that has been compiled with previous versions of the JDK."
[^jdk21]: OpenJDK, [JDK 21](https://openjdk.org/projects/jdk/21/), as retrieved: lists JEP 440 Record Patterns and JEP 441 Pattern Matching for switch as features of the release.
