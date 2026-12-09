/**
 * Phase 1: a deliberately broken check-then-act limiter, kept as the baseline that justifies the
 * atomic Lua algorithms. Never wired into the application. See {@code NaiveLimiterRaceTest}.
 */
package dev.throttlekit.limiter.naive;
