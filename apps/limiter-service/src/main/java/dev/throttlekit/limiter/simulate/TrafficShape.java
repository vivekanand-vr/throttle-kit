package dev.throttlekit.limiter.simulate;

/** How simulated requests are spread over time (docs/PRODUCT.md §11.5). */
public enum TrafficShape {
    /** Evenly spaced over the period. */
    UNIFORM,
    /** All at the very start. */
    BURST_START,
    /** Half just before a window boundary, half just after: the attack that breaks fixed windows (§9.3). */
    BOUNDARY_ATTACK,
    /** Uniformly random, reproducible (fixed seed). */
    RANDOM
}
