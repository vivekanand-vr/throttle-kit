package dev.throttlekit.limiter.api;

import java.net.URI;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import dev.throttlekit.limiter.api.RuleDtos.EnabledInput;
import dev.throttlekit.limiter.api.RuleDtos.RuleInput;
import dev.throttlekit.limiter.api.RuleDtos.RuleView;
import dev.throttlekit.limiter.auth.ServiceKey;
import dev.throttlekit.limiter.auth.ServiceKeyAuthFilter;
import dev.throttlekit.limiter.error.ApiException;
import dev.throttlekit.limiter.rules.AuditEntry;
import dev.throttlekit.limiter.rules.Rule;
import dev.throttlekit.limiter.rules.RuleService;

/**
 * Rule management (docs/PRODUCT.md §11.2). Responses carry {@code ETag: "<version>"}; send it back as
 * {@code If-Match} on PUT to get a 412 instead of silently overwriting someone else's change.
 */
@RestController
@RequestMapping("/v1")
public class RuleController {

    private final RuleService rules;

    public RuleController(RuleService rules) {
        this.rules = rules;
    }

    @GetMapping("/rules")
    public List<RuleView> list() {
        return rules.list().stream().map(RuleView::from).toList();
    }

    @GetMapping("/rules/{name}")
    public ResponseEntity<RuleView> get(@PathVariable String name) {
        return withEtag(ResponseEntity.ok(), rules.get(name));
    }

    @PostMapping("/rules")
    public ResponseEntity<RuleView> create(@Valid @RequestBody RuleInput input,
                                           @RequestAttribute(ServiceKeyAuthFilter.CALLER) ServiceKey caller) {
        Rule created = rules.create(input.toDomain(), caller.name());
        return withEtag(ResponseEntity.created(URI.create("/v1/rules/" + created.name())), created);
    }

    @PutMapping("/rules/{name}")
    public ResponseEntity<RuleView> update(@PathVariable String name, @Valid @RequestBody RuleInput input,
                                           @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                           @RequestAttribute(ServiceKeyAuthFilter.CALLER) ServiceKey caller) {
        return withEtag(ResponseEntity.ok(), rules.update(name, input.toDomain(), parseVersion(ifMatch), caller.name()));
    }

    @PatchMapping("/rules/{name}/enabled")
    public ResponseEntity<RuleView> setEnabled(@PathVariable String name, @Valid @RequestBody EnabledInput input,
                                               @RequestAttribute(ServiceKeyAuthFilter.CALLER) ServiceKey caller) {
        return withEtag(ResponseEntity.ok(), rules.setEnabled(name, input.enabled(), caller.name()));
    }

    @DeleteMapping("/rules/{name}")
    public ResponseEntity<Void> delete(@PathVariable String name,
                                       @RequestAttribute(ServiceKeyAuthFilter.CALLER) ServiceKey caller) {
        rules.delete(name, caller.name());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/audit")
    public List<AuditEntry> audit(@RequestParam(required = false) String ruleId,
                                  @RequestParam(defaultValue = "50") @Min(1) @Max(500) int limit) {
        return rules.auditLog(ruleId, limit);
    }

    private static ResponseEntity<RuleView> withEtag(ResponseEntity.BodyBuilder builder, Rule rule) {
        return builder.eTag("\"" + rule.version() + "\"").body(RuleView.from(rule));
    }

    /** Accepts {@code "7"}, {@code 7} or {@code W/"7"}. */
    static Long parseVersion(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            return null;
        }
        String value = ifMatch.trim();
        if (value.startsWith("W/")) {
            value = value.substring(2);
        }
        value = value.replace("\"", "");
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw ApiException.badRequest("If-Match must be a rule version, e.g. \"7\"");
        }
    }
}
