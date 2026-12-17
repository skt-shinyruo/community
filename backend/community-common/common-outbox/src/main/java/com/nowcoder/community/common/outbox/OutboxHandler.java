package com.nowcoder.community.common.outbox;

import java.util.concurrent.CompletableFuture;

/**
 * Handles outbox events for a single {@code topic}.
 *
 * <p>Handlers should be idempotent (at-least-once delivery).</p>
 */
public interface OutboxHandler {

    String topic();

    void handle(OutboxEvent event);

    /**
     * Dispatches an event without necessarily waiting for broker acknowledgement.
     *
     * <p>The default implementation preserves synchronous handler semantics.</p>
     */
    default CompletableFuture<Void> handleAsync(OutboxEvent event) {
        try {
            handle(event);
            return CompletableFuture.completedFuture(null);
        } catch (RuntimeException error) {
            return CompletableFuture.failedFuture(error);
        }
    }
}
