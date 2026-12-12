package dev.throttlekit.limiter.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import dev.throttlekit.limiter.algorithm.Algorithm;
import dev.throttlekit.limiter.rules.FailureMode;
import dev.throttlekit.limiter.rules.Rule;
import dev.throttlekit.limiter.rules.RuleDefinition;
import dev.throttlekit.limiter.rules.RuleOverride;
import dev.throttlekit.limiter.rules.RuleValidator;
import dev.throttlekit.limiter.simulate.SimulationResult;
import dev.throttlekit.limiter.simulate.Simulator;
import dev.throttlekit.limiter.simulate.TrafficShape;

/** Request and response bodies for /v1/rules (openapi.yaml: RuleInput, Rule, RuleOverride). */
final class RuleDtos {

    private RuleDtos() {}

    record OverrideDto(
            @NotNull @Size(max = 200) String match,
            @NotNull @Min(1) Integer limitCount,
            @NotNull @Min(1) @Max(RuleValidator.MAX_WINDOW_SECONDS) Integer windowSeconds,
            @Min(1) Integer burst) {

        RuleOverride toDomain() {
            return new RuleOverride(match, limitCount, windowSeconds, burst);
        }

        static OverrideDto from(RuleOverride o) {
            return new OverrideDto(o.match(), o.limitCount(), o.windowSeconds(), o.burst());
        }
    }

    record RuleInput(
            @NotNull @Size(max = 120) String name,
            @Size(max = 2000) String description,
            @NotNull Algorithm algorithm,
            @NotNull @Min(1) Integer limitCount,
            @NotNull @Min(1) @Max(RuleValidator.MAX_WINDOW_SECONDS) Integer windowSeconds,
            @Min(1) Integer burst,
            @NotNull FailureMode failureMode,
            Boolean enabled,
            @Size(max = 10_000) List<@Valid OverrideDto> overrides) {

        RuleDefinition toDomain() {
            return new RuleDefinition(name, description, algorithm, limitCount, windowSeconds, burst, failureMode,
                    enabled == null || enabled,
                    overrides == null ? List.of() : overrides.stream().map(OverrideDto::toDomain).toList());
        }
    }

    record RuleView(
            UUID id, String name, String description, Algorithm algorithm, int limitCount, int windowSeconds,
            Integer burst, FailureMode failureMode, boolean enabled, List<OverrideDto> overrides, long version,
            Instant createdAt, Instant updatedAt) {

        static RuleView from(Rule r) {
            return new RuleView(r.id(), r.name(), r.description(), r.algorithm(), r.limitCount(), r.windowSeconds(),
                    r.burst(), r.failureMode(), r.enabled(),
                    r.overrides().values().stream().map(OverrideDto::from).toList(),
                    r.version(), r.createdAt(), r.updatedAt());
        }
    }

    record EnabledInput(@NotNull Boolean enabled) {}

    /** Optional changes to try without saving; anything left out comes from the saved rule. */
    record SimulationDraft(
            Algorithm algorithm,
            @Min(1) Integer limitCount,
            @Min(1) @Max(RuleValidator.MAX_WINDOW_SECONDS) Integer windowSeconds,
            @Min(1) Integer burst) {}

    record SimulationPattern(
            @NotNull @Min(1) @Max(Simulator.MAX_REQUESTS) Integer requests,
            @NotNull @jakarta.validation.constraints.Positive Double overSeconds,
            TrafficShape shape) {}

    record SimulateInput(@Valid SimulationDraft draft, @NotNull @Valid SimulationPattern pattern) {}

    record SimulateView(int allowed, int blocked, Integer firstBlockAt, List<SimulationResult.Point> timeline) {

        static SimulateView from(SimulationResult r) {
            return new SimulateView(r.allowed(), r.blocked(), r.firstBlockAt(), r.timeline());
        }
    }
}
