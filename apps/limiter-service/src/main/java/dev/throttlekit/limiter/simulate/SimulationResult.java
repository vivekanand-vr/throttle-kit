package dev.throttlekit.limiter.simulate;

import java.util.List;

/** {@code firstBlockAt} is 1-based (request #21), or null if nothing was blocked. */
public record SimulationResult(int allowed, int blocked, Integer firstBlockAt, List<Point> timeline) {

    /** One simulated request: when it happened (ms from the start), and what was decided. */
    public record Point(long tMs, boolean allowed, long remaining) {}
}
