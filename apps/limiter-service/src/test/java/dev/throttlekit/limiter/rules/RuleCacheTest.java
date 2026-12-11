package dev.throttlekit.limiter.rules;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import dev.throttlekit.limiter.algorithm.Algorithm;
import dev.throttlekit.limiter.config.ThrottleKitProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@DisplayName("Rule cache")
class RuleCacheTest {

    private final RuleRepository repository = mock(RuleRepository.class);

    private RuleCache cache(Duration ttl) {
        when(repository.findAllNames()).thenReturn(List.of("api"));
        return cacheWithoutStubbingNames(ttl);
    }

    private RuleCache cacheWithoutStubbingNames(Duration ttl) {
        ThrottleKitProperties properties = new ThrottleKitProperties(
                new ThrottleKitProperties.Redis(Duration.ofMillis(50)),
                new ThrottleKitProperties.Rules(ttl, Duration.ofHours(1)),
                new ThrottleKitProperties.Auth(Duration.ofSeconds(60)),
                new ThrottleKitProperties.Fallback(1),
                new ThrottleKitProperties.Events(10, 10, "decisions", 10, "test-node"),
                null);
        return new RuleCache(repository, properties, new SimpleMeterRegistry());
    }

    private static Rule rule(long version, int limit) {
        return new Rule(UUID.randomUUID(), "api", null, Algorithm.FIXED_WINDOW, limit, 60, null,
                FailureMode.FAIL_OPEN, true, version, Instant.now(), Instant.now(), Map.of());
    }

    @Test
    @DisplayName("loads once, then serves from memory")
    void cachesReads() {
        when(repository.findByName("api")).thenReturn(Optional.of(rule(1, 10)));
        RuleCache cache = cache(Duration.ofMinutes(1));

        cache.get("api");
        cache.get("api");

        verify(repository, times(1)).findByName("api");
    }

    @Test
    @DisplayName("a newer version triggers a refresh; same or older versions are ignored")
    void refreshesOnlyForNewerVersions() {
        when(repository.findByName("api")).thenReturn(Optional.of(rule(2, 10))).thenReturn(Optional.of(rule(3, 99)));
        RuleCache cache = cache(Duration.ofMinutes(1));
        cache.get("api");

        cache.onRuleChanged("api", 2, false); // duplicate or late message
        cache.onRuleChanged("api", 1, false);
        verify(repository, times(1)).findByName("api");

        cache.onRuleChanged("api", 3, false);
        await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> assertThat(cache.get("api").orElseThrow().limitCount()).isEqualTo(99));
    }

    @Test
    @DisplayName("issue 004: 10,000 distinct unknown names cost no Postgres query per name")
    void unknownNamesAreAnsweredFromTheNameSet() {
        RuleCache cache = cache(Duration.ofMinutes(1));

        for (int i = 0; i < 10_000; i++) {
            assertThat(cache.get("made-up-" + i)).isEmpty();
        }

        verify(repository, never()).findByName(anyString());
        verify(repository, times(1)).findAllNames();
    }

    @Test
    @DisplayName("a rule created later is found as soon as its change message has been handled")
    void createdRuleBecomesVisible() {
        when(repository.findAllNames()).thenReturn(List.of()).thenReturn(List.of("new"));
        when(repository.findByName("new")).thenReturn(Optional.of(rule(1, 5)));
        RuleCache cache = cacheWithoutStubbingNames(Duration.ofMinutes(1));

        assertThat(cache.get("new")).isEmpty();
        cache.onRuleChanged("new", 1, false);

        assertThat(cache.get("new")).isPresent(); // no waiting: the name set is reloaded synchronously
    }

    @Test
    @DisplayName("a deleted rule is no longer found as soon as its change message has been handled")
    void deletedRuleDisappears() {
        when(repository.findAllNames()).thenReturn(List.of("api")).thenReturn(List.of());
        when(repository.findByName("api")).thenReturn(Optional.of(rule(1, 10)));
        RuleCache cache = cacheWithoutStubbingNames(Duration.ofMinutes(1));
        assertThat(cache.get("api")).isPresent();

        cache.onRuleChanged("api", 2, true);

        assertThat(cache.get("api")).isEmpty();
    }

    @Test
    @DisplayName("a rule deleted and created again (same name, same version number) is never served from the old copy")
    void recreatedRuleReplacesTheDeletedOne() {
        when(repository.findAllNames()).thenReturn(List.of("api"));
        when(repository.findByName("api")).thenReturn(Optional.of(rule(1, 10))).thenReturn(Optional.of(rule(1, 99)));
        RuleCache cache = cacheWithoutStubbingNames(Duration.ofMinutes(1));
        assertThat(cache.get("api").orElseThrow().limitCount()).isEqualTo(10);

        cache.onRuleChanged("api", 2, true);   // deleted
        cache.onRuleChanged("api", 1, false);  // created again: version 1 once more

        assertThat(cache.get("api").orElseThrow().limitCount()).as("no waiting for a background refresh").isEqualTo(99);
    }

    @Test
    @DisplayName("if the name set can't be loaded (Postgres down at startup), it falls back to one lookup per name")
    void fallsBackWhenNamesCannotBeLoaded() {
        when(repository.findAllNames()).thenThrow(new DataAccessResourceFailureException("postgres down"));
        when(repository.findByName("api")).thenReturn(Optional.of(rule(1, 10)));
        when(repository.findByName("nope")).thenReturn(Optional.empty());
        RuleCache cache = cacheWithoutStubbingNames(Duration.ofMinutes(1));

        assertThat(cache.get("api")).isPresent();
        assertThat(cache.get("nope")).isEmpty();
    }

    @Test
    @DisplayName("a missed message is healed by the periodic refresh")
    void periodicRefreshHealsMissedMessages() {
        when(repository.findByName("api")).thenReturn(Optional.of(rule(1, 10))).thenReturn(Optional.of(rule(2, 20)));
        RuleCache cache = cache(Duration.ofMillis(200));
        cache.get("api");

        await().atMost(Duration.ofSeconds(3)).pollInterval(Duration.ofMillis(50))
                .untilAsserted(() -> assertThat(cache.get("api").orElseThrow().version()).isEqualTo(2));
    }

    @Test
    @DisplayName("if Postgres is down during a refresh, the last known rule keeps being served")
    void keepsServingWhenPostgresIsDown() throws Exception {
        when(repository.findByName("api"))
                .thenReturn(Optional.of(rule(1, 10)))
                .thenThrow(new DataAccessResourceFailureException("postgres down"));
        RuleCache cache = cache(Duration.ofMillis(100));
        cache.get("api");

        Thread.sleep(300);
        for (int i = 0; i < 5; i++) {
            assertThat(cache.get("api")).get().extracting(Rule::limitCount).isEqualTo(10);
            Thread.sleep(50);
        }
    }
}
