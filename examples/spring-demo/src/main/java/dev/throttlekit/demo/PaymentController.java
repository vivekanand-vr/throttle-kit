package dev.throttlekit.demo;

import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import dev.throttlekit.spring.RateLimit;

@RestController
public class PaymentController {

    @RateLimit(rule = "payments-strict", key = "#request.getHeader('X-Api-Key')")
    @PostMapping("/payments")
    public ResponseEntity<Map<String, Object>> pay(HttpServletRequest request, @RequestBody Map<String, Object> body) {
        return ResponseEntity.ok(Map.of("ok", true, "received", body));
    }
}
