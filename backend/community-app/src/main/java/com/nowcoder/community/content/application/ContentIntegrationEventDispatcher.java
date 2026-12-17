package com.nowcoder.community.content.application;

import com.nowcoder.community.content.contracts.event.ContentContractEvent;

import java.util.concurrent.CompletableFuture;

public interface ContentIntegrationEventDispatcher {

    void dispatch(String eventKey, ContentContractEvent event);

    default CompletableFuture<Void> dispatchAsync(String eventKey, ContentContractEvent event) {
        dispatch(eventKey, event);
        return CompletableFuture.completedFuture(null);
    }
}
