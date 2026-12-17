package com.nowcoder.community.user.application;

import com.nowcoder.community.user.contracts.event.UserContractEvent;

import java.util.concurrent.CompletableFuture;

public interface UserIntegrationEventDispatcher {

    void dispatch(String eventKey, UserContractEvent event);

    default CompletableFuture<Void> dispatchAsync(String eventKey, UserContractEvent event) {
        dispatch(eventKey, event);
        return CompletableFuture.completedFuture(null);
    }
}
