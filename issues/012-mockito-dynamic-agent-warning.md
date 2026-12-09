# Mockito "dynamic agent loading" warning in test output

**Type:** Chore · **Severity:** Low · **Area:** `apps/limiter-service/pom.xml` (surefire)
**Labels:** `chore`, `testing`

## What's wrong

Test runs print:

```
Mockito is currently self-attaching to enable the inline-mock-maker. This will no longer work in future releases of the JDK.
WARNING: A Java agent has been loaded dynamically ...
```

Future JDKs will block dynamic agent loading by default, and Mockito-based tests will then fail.

## Suggested fix

Load Mockito as a `-javaagent` in surefire's `argLine`, as Mockito's docs describe: use
`maven-dependency-plugin:properties` to get the jar path, then
`<argLine>@{argLine} -javaagent:${org.mockito:mockito-core:jar}</argLine>`.

## Done when

- `./mvnw verify` prints no dynamic-agent warning.
