package dev.throttlekit.limiter.simulate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import dev.throttlekit.limiter.algorithm.Decision;
import dev.throttlekit.limiter.algorithm.EffectiveLimit;
import dev.throttlekit.limiter.algorithm.LuaRateLimitAlgorithm;
import dev.throttlekit.limiter.algorithm.RateLimitAlgorithms;
import dev.throttlekit.limiter.error.ApiException;

/**
 * Replays a synthetic traffic pattern against a rule (or a draft of it) using the <b>real Lua scripts</b>
 * with synthetic time (docs/PRODUCT.md §11.5), so the preview is exactly what production would do.
 * Each run uses its own throwaway {@code sim:} key, deleted afterwards, so real counters are never touched.
 */
@Service
public class Simulator {

    /** Keeps a single simulation to a few hundred milliseconds of Redis time. */
    public static final int MAX_REQUESTS = 10_000;
    /** Fixed start, so runs are reproducible; any instant works because time is synthetic. */
    private static final long EPOCH = 1_767_225_600_000L; // 2026-01-01T00:00:00Z

    private final RateLimitAlgorithms algorithms;
    private final StringRedisTemplate redis;

    public Simulator(RateLimitAlgorithms algorithms, StringRedisTemplate redis) {
        this.algorithms = algorithms;
        this.redis = redis;
    }

    public SimulationResult run(EffectiveLimit limit, int requests, double overSeconds, TrafficShape shape) {
        if (requests < 1 || requests > MAX_REQUESTS) {
            throw ApiException.badRequest("pattern.requests must be between 1 and " + MAX_REQUESTS);
        }
        if (!(overSeconds > 0) || overSeconds > 86_400) {
            throw ApiException.badRequest("pattern.overSeconds must be > 0 and at most 86400");
        }
        LuaRateLimitAlgorithm algorithm = (LuaRateLimitAlgorithm) algorithms.get(limit.algorithm());
        long periodMs = Math.max(1, Math.round(overSeconds * 1000));
        long[] offsets = offsets(requests, periodMs, shape, limit.windowMillis());
        // Start where a window begins, so BOUNDARY_ATTACK's boundary is a real window boundary.
        long windowMs = limit.windowMillis();
        long start = Math.floorDiv(EPOCH, windowMs) * windowMs + windowMs;
        if (shape == TrafficShape.BOUNDARY_ATTACK) {
            start -= periodMs / 2; // the boundary falls in the middle of the period
        }

        String key = "sim:{" + limit.ruleId() + ":" + UUID.randomUUID() + "}:" + limit.algorithm().keySuffix();
        List<SimulationResult.Point> timeline = new ArrayList<>(requests);
        int allowed = 0;
        Integer firstBlockAt = null;
        try {
            for (int i = 0; i < requests; i++) {
                Decision d = algorithm.checkAtKey(key, limit, 1, start + offsets[i]);
                timeline.add(new SimulationResult.Point(offsets[i], d.allowed(), d.remaining()));
                if (d.allowed()) {
                    allowed++;
                } else if (firstBlockAt == null) {
                    firstBlockAt = i + 1;
                }
            }
        } finally {
            redis.delete(key);
        }
        return new SimulationResult(allowed, requests - allowed, firstBlockAt, timeline);
    }

    /** Milliseconds from the start for each request, sorted. */
    static long[] offsets(int requests, long periodMs, TrafficShape shape, long windowMs) {
        long[] t = new long[requests];
        switch (shape) {
            case UNIFORM -> {
                for (int i = 0; i < requests; i++) {
                    t[i] = requests == 1 ? 0 : Math.round((double) i * periodMs / requests);
                }
            }
            case BURST_START -> Arrays.fill(t, 0);
            case BOUNDARY_ATTACK -> {
                // Half within the last 5% before the boundary, half within the first 5% after it.
                long mid = periodMs / 2;
                long spread = Math.max(1, Math.min(periodMs / 20, windowMs / 20));
                int before = requests / 2;
                for (int i = 0; i < requests; i++) {
                    if (i < before) {
                        t[i] = mid - spread + Math.round((double) i * spread / Math.max(1, before));
                    } else {
                        int j = i - before;
                        t[i] = mid + Math.round((double) j * spread / Math.max(1, requests - before));
                    }
                }
            }
            case RANDOM -> {
                Random random = new Random(42);
                for (int i = 0; i < requests; i++) {
                    t[i] = (long) (random.nextDouble() * periodMs);
                }
                Arrays.sort(t);
            }
        }
        return t;
    }
}
