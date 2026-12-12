package dev.throttlekit.spring;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** A small app using the starter the way real apps would. */
@SpringBootConfiguration
@EnableAutoConfiguration
@Import({TestApp.Orders.class, TestApp.Reports.class, TestApp.CatchAll.class})
class TestApp {

    /** Records what the starter reports, instead of logging it. */
    static final List<ThrottleKitException> ERRORS = new CopyOnWriteArrayList<>();

    @Bean
    ThrottleKitErrorListener recordingListener() {
        return (error, rule) -> ERRORS.add(error);
    }

    @RestController
    static class Orders {

        @RateLimit(rule = "orders", key = "#request.getHeader('X-Api-Key')", tier = "#request.getHeader('X-Tier')")
        @GetMapping("/orders")
        Map<String, Object> orders(HttpServletRequest request) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("ok", true);
            Decision d = (Decision) request.getAttribute(RateLimitAspect.DECISION_ATTRIBUTE);
            body.put("remaining", d == null ? null : d.remaining());
            return body;
        }

        /** Key from a path variable, no HttpServletRequest parameter needed. */
        @RateLimit(rule = "by-customer", key = "#customerId", cost = 3)
        @GetMapping("/customers/{customerId}")
        Map<String, Object> customer(@PathVariable String customerId) {
            return Map.of("customer", customerId);
        }

        /** No key: the client's IP address. */
        @RateLimit(rule = "by-ip")
        @GetMapping("/ip")
        Map<String, Object> ip() {
            return Map.of("ok", true);
        }

        @RateLimit(rule = "broken", key = "#doesNotExist.length()")
        @GetMapping("/broken")
        Map<String, Object> broken() {
            return Map.of("ok", true);
        }

        @GetMapping("/unlimited")
        Map<String, Object> unlimited() {
            return Map.of("ok", true);
        }
    }

    @RestController
    @RateLimit(rule = "reports", key = "'everyone'")
    static class Reports {

        @GetMapping("/reports")
        Map<String, Object> reports() {
            return Map.of("ok", true);
        }

        @RateLimit(rule = "special-report", key = "'everyone'")
        @GetMapping("/reports/special")
        Map<String, Object> special() {
            return Map.of("ok", true);
        }
    }

    /** Many apps have one of these; the starter's 429/503 must still win. */
    @RestControllerAdvice
    static class CatchAll {

        @ExceptionHandler(Exception.class)
        ResponseEntity<Map<String, Object>> any(Exception e) {
            return ResponseEntity.status(500).body(Map.of("appError", e.getMessage()));
        }
    }
}
