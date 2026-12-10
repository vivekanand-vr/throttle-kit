# VS Code compiles with JDK 17 into Maven's `target/classes`

**Type:** Developer setup · **Severity:** High · **Area:** local environment, `.vscode/settings.json`
**Labels:** `chore`, `dx`

## What's wrong

The project needs JDK 21, but VS Code's Java extension runs the Eclipse compiler on the machine's JDK 17
and writes its output into the same `target/classes` folder Maven uses. Where code uses Java 21 APIs
(e.g. `Thread.ofVirtual()`), the IDE writes a class that throws "Unresolved compilation problem" when loaded.
Because that file is **newer than the source**, Maven's incremental build skips recompiling it.

In Phase 4 this hid a real compile error (`RedisMessageListenerContainer.setAutoStartup` doesn't exist):
Maven reported a clean compile, and tests failed with a confusing context-startup error instead.

**It happened again in Phase 6:** a full `mvn verify` spent **32 minutes** in one test class
(`FailClosedIntegrationTest`, normally 6–9 s). Straight after, that module's test classes failed with
`NoClassDefFoundError: MockThrottleKit` (no package name: not javac output), meaning VS Code had rewritten
`target/test-classes`. From freshly compiled classes the module took 31 s, four runs in a row. The test HTTP
client now has a 10 s timeout, so a hang like this fails fast instead of stalling the build, but the cause
remains until VS Code stops writing into Maven's output.

## Suggested fix

1. Install JDK 21 (e.g. Temurin) and point both Maven and VS Code at it:
   - `JAVA_HOME` → JDK 21
   - `.vscode/settings.json`: `"java.jdt.ls.java.home"` and `"java.configuration.runtimes"` with JDK 21 as default
2. Optionally make the IDE build into its own folder so it can never overwrite Maven's output, or run
   `./mvnw clean verify` (not plain `verify`) in CI and before trusting a surprising result.

## Done when

- VS Code shows no Java errors for code using Java 21 APIs.
- `./mvnw verify` after editing in VS Code gives the same result as `./mvnw clean verify`.
