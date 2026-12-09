package dev.throttlekit.limiter.api;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.annotation.JsonInclude;

import dev.throttlekit.limiter.auth.KeyScope;
import dev.throttlekit.limiter.auth.ServiceKey;
import dev.throttlekit.limiter.auth.ServiceKeyService;
import dev.throttlekit.limiter.auth.ServiceKeyService.CreatedKey;

/** Service keys (docs/PRODUCT.md §11.3). The full secret is returned once, at creation. */
@RestController
@RequestMapping("/v1/keys")
public class KeyController {

    private final ServiceKeyService keys;

    public KeyController(ServiceKeyService keys) {
        this.keys = keys;
    }

    record CreateKeyInput(@NotBlank @Size(max = 120) String name, @NotNull KeyScope scope) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record KeyView(UUID id, String name, String keyPrefix, KeyScope scope, Instant createdAt, Instant lastUsedAt,
                   Instant revokedAt, String key) {

        static KeyView from(ServiceKey k) {
            return new KeyView(k.id(), k.name(), k.keyPrefix(), k.scope(), k.createdAt(), k.lastUsedAt(),
                    k.revokedAt(), null);
        }

        static KeyView created(CreatedKey c) {
            ServiceKey k = c.key();
            return new KeyView(k.id(), k.name(), k.keyPrefix(), k.scope(), k.createdAt(), null, null, c.secret());
        }
    }

    @GetMapping
    public List<KeyView> list() {
        return keys.list().stream().map(KeyView::from).toList();
    }

    @PostMapping
    public ResponseEntity<KeyView> create(@Valid @RequestBody CreateKeyInput input) {
        CreatedKey created = keys.create(input.name(), input.scope());
        return ResponseEntity.created(URI.create("/v1/keys/" + created.key().id())).body(KeyView.created(created));
    }

    @PostMapping("/{id}/revoke")
    public ResponseEntity<Void> revoke(@PathVariable UUID id) {
        keys.revoke(id);
        return ResponseEntity.noContent().build();
    }
}
