package dev.throttlekit.demo;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import dev.throttlekit.spring.RateLimit;

@RestController
public class PaymentController {

    /** Limited per API key. {@code #request} is always the current HttpServletRequest. */
    @RateLimit(rule = "payments-strict", key = "#request.getHeader('X-Api-Key')")
    @PostMapping("/payments")
    public ResponseEntity<Map<String, Object>> pay(@RequestBody Map<String, Object> body) {
        return ResponseEntity.ok(Map.of("ok", true, "received", body));
    }

    /** Limited per customer, using a path variable; an export costs 5 units. */
    @RateLimit(rule = "payments-strict", key = "#customerId", cost = 5)
    @GetMapping("/customers/{customerId}/export")
    public Map<String, Object> export(@PathVariable String customerId) {
        return Map.of("customer", customerId, "export", "queued");
    }
}
