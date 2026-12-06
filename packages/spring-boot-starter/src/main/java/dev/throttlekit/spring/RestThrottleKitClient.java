package dev.throttlekit.spring;

import java.util.Map;

import org.springframework.web.client.RestClient;

/** {@link ThrottleKitClient} backed by Spring's {@link RestClient}. */
public class RestThrottleKitClient implements ThrottleKitClient {

    private final RestClient restClient;

    public RestThrottleKitClient(RestClient restClient) {
        this.restClient = restClient;
    }

    @Override
    public CheckResult check(String ruleId, String identity, int cost, Map<String, String> attributes) {
        // TODO(Phase 6): POST /v1/check with the JSON body from docs/PRODUCT.md §11.1.
        throw new UnsupportedOperationException("ThrottleKitClient.check is implemented in Phase 6");
    }

    RestClient restClient() {
        return restClient;
    }
}
