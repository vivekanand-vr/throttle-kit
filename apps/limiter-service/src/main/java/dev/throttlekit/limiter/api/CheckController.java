package dev.throttlekit.limiter.api;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import dev.throttlekit.limiter.decision.DecisionService;

/**
 * The decision API. Always 200 when a decision was made, allowed or not. The SDK turns
 * {@code allowed: false} into a 429; a non-200 here means ThrottleKit itself had a problem.
 */
@RestController
public class CheckController {

    private final DecisionService decisions;

    public CheckController(DecisionService decisions) {
        this.decisions = decisions;
    }

    @PostMapping("/v1/check")
    public CheckResponse check(@Valid @RequestBody CheckRequest request) {
        return CheckResponse.from(decisions.decide(
                request.ruleId(), request.identity(), request.costOrDefault(), request.tierOrNull()));
    }
}
