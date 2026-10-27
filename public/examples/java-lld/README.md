# Java & Low-Level Design examples

Original learning examples for [engg-md](https://engg-md.vercel.app/java-lld/).
Use them alongside the lessons, not as production-ready financial, scheduling,
hardware-control, or provider integrations.

## Run

Install a JDK 21 distribution and Maven 3.9 or newer. Set `JAVA_HOME` to JDK 21,
then run these commands from this directory:

```sh
java -version
mvn --version
mvn test
```

The project deliberately requires a **real Java 21 runtime**, not only compilation
with `--release 21` on a newer runtime. This keeps memory-model and virtual-thread
examples aligned with the course baseline. No preview features are enabled.
JUnit Jupiter 6.1.3 and build-plugin versions are pinned in `pom.xml`.
Maven downloads these dependencies on the first run; the examples do not call
external services.

The standard directory layout is:

```text
src/main/java/lld/mNN/       chapter examples
src/test/java/lld/mNN/       chapter tests and drills
src/main/java/lld/cases/     independent case studio implementations
src/test/java/lld/cases/     case studio tests
```

The lesson source links identify the relevant files. Each studio has a bounded
scope, explicit non-goals, and production-boundary discussion. Deterministic
interleavings expose specific races; a passing stress test does not prove a
concurrent algorithm correct. Hypothetical SQL, crash-recovery protocols, and
jcstress/JMH outcome discussions are not claims that those external systems
or tools were executed by this Maven project.

## Practice

Read the requirements and invariants first. Predict the failing input or
interleaving before opening the implementation. Run the relevant tests, make one
documented extension, and rerun from a blank file after a week. Do not memorize
class names or apply every pattern to every problem.

Optional courses and references, including Helsinki's legacy Java MOOC and
selected Baeldung guides, are linked at
[Java learning resources](https://engg-md.vercel.app/resources/#java).
They are supplementary; no paid subscription or legacy IDE is required.

## Repository development

When running these examples inside the website repository, use
`bun run test:java-lld` from the repository root. That keeps generated classes and
reports outside Astro's public assets. After editing sources, refresh the source
download with `bun run package:java-lld`. CI checks that it matches the sources.
