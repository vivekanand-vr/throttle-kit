# VS Code compiles with JDK 17 into Maven's `target/classes`

**Type:** Developer setup · **Severity:** Medium (was High) · **Area:** local environment, `.vscode/settings.json`
**Labels:** `chore`, `dx`

## Status: the Maven side is fixed (Phase 8); the IDE side is not

**Fixed:** `maven-clean-plugin` now deletes `target/classes` and `target/test-classes` at the `initialize` phase
(parent `pom.xml`), so a class file written by the IDE can never survive into a Maven build. Verified by planting a
corrupted `RedisKeys.class` (newer than its source): without the step, 15 tests failed with `ClassFormatError`;
with it, Maven rebuilt the class and they passed. `-Dmaven.clean.skip=true` skips it for a faster inner loop.

## What's still wrong

The project needs JDK 21, but VS Code's Java extension runs the Eclipse compiler on the machine's JDK 17. Where code
uses Java 21 APIs (e.g. `Thread.ofVirtual()`, `HttpStatus` constants that differ by Spring version), the IDE shows
errors that aren't real, and writes broken class files into `target/` (harmless to Maven now, but it can still break
a test run started from the IDE).

## Suggested fix

1. Install JDK 21 (e.g. Temurin) and point both Maven and VS Code at it:
   - `JAVA_HOME` → JDK 21
   - `.vscode/settings.json`: `"java.jdt.ls.java.home"` and `"java.configuration.runtimes"` with JDK 21 as default
2. Optionally make the IDE build into its own folder, or set `"java.autobuild.enabled": false` and build with Maven.

## Done when

- VS Code shows no Java errors for code using Java 21 APIs.
