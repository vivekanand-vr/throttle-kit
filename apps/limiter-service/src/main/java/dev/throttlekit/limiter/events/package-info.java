/**
 * Decision events for analytics (Phase 7): {@link dev.throttlekit.limiter.events.DecisionEventPublisher} sends
 * every decision to the {@code decisions} Redis Stream, best-effort, without ever blocking a decision.
 */
package dev.throttlekit.limiter.events;
