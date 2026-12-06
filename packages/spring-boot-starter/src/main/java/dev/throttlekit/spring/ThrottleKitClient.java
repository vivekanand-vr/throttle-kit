package dev.throttlekit.spring;

import java.util.Map;

/** Calls POST /v1/check on the limiter service. */
public interface ThrottleKitClient {

    CheckResult check(String ruleId, String identity, int cost, Map<String, String> attributes);
}
