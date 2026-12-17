package com.nowcoder.community.im.application;

import com.nowcoder.community.im.common.event.UserBlockRelationChanged;
import com.nowcoder.community.im.common.event.UserMessagingPolicyChanged;

import java.util.concurrent.CompletableFuture;

public interface ImPolicyIntegrationEventDispatcher {

    void dispatchUserMessagingPolicyChanged(String eventKey, UserMessagingPolicyChanged event);

    void dispatchUserBlockRelationChanged(String eventKey, UserBlockRelationChanged event);

    default CompletableFuture<Void> dispatchUserMessagingPolicyChangedAsync(
            String eventKey,
            UserMessagingPolicyChanged event
    ) {
        dispatchUserMessagingPolicyChanged(eventKey, event);
        return CompletableFuture.completedFuture(null);
    }

    default CompletableFuture<Void> dispatchUserBlockRelationChangedAsync(
            String eventKey,
            UserBlockRelationChanged event
    ) {
        dispatchUserBlockRelationChanged(eventKey, event);
        return CompletableFuture.completedFuture(null);
    }
}
