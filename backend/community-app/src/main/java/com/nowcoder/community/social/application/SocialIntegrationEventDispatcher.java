package com.nowcoder.community.social.application;

import com.nowcoder.community.social.contracts.event.SocialContractEvent;

import java.util.concurrent.CompletableFuture;

public interface SocialIntegrationEventDispatcher {

    void dispatch(String eventKey, SocialContractEvent event);

    default CompletableFuture<Void> dispatchAsync(String eventKey, SocialContractEvent event) {
        dispatch(eventKey, event);
        return CompletableFuture.completedFuture(null);
    }
}
