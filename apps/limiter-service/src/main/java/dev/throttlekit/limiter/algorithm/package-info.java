/**
 * Rate limiting algorithms (Phase 2, docs/PRODUCT.md §9).
 *
 * <ul>
 *   <li>{@link dev.throttlekit.limiter.algorithm.RateLimitAlgorithm}: the strategy interface.</li>
 *   <li>{@link dev.throttlekit.limiter.algorithm.LuaRateLimitAlgorithm}: shared plumbing, plus one
 *       subclass per algorithm.</li>
 *   <li>{@link dev.throttlekit.limiter.algorithm.lua.LuaScriptExecutor}: {@code EVALSHA} with a
 *       {@code NOSCRIPT} reload.</li>
 *   <li>{@link dev.throttlekit.limiter.algorithm.RateLimitAlgorithms}: lookup by type, plus script preload.</li>
 * </ul>
 */
package dev.throttlekit.limiter.algorithm;
