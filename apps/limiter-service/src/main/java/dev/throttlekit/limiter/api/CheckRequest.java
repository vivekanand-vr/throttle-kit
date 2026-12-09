package dev.throttlekit.limiter.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/** POST /v1/check body (docs/PRODUCT.md §11.1). */
public record CheckRequest(
        @NotNull @Pattern(regexp = "[a-z0-9][a-z0-9-]{0,119}", message = "must be a rule name (lowercase slug)")
        String ruleId,
        @NotNull @Pattern(regexp = "[A-Za-z0-9._:@/-]{1,128}",
                message = "must be 1-128 characters from A-Z a-z 0-9 . _ : @ / -")
        String identity,
        @Min(1) @Max(1000) Integer cost,
        @Valid Attributes attributes) {

    public record Attributes(
            @Pattern(regexp = "[a-z0-9][a-z0-9_-]{0,63}", message = "must be a lowercase tier name") String tier) {}

    int costOrDefault() {
        return cost == null ? 1 : cost;
    }

    String tierOrNull() {
        return attributes == null ? null : attributes.tier();
    }
}
