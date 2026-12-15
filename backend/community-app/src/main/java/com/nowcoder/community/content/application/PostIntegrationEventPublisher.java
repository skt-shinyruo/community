package com.nowcoder.community.content.application;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Component
public class PostIntegrationEventPublisher {

    private final ContentPostPayloadAssembler postPayloadAssembler;
    private final ContentEventPublisher eventPublisher;
    private final ContentReadModelsAfterCommit readModelsAfterCommit;

    public PostIntegrationEventPublisher(
            ContentPostPayloadAssembler postPayloadAssembler,
            ContentEventPublisher eventPublisher,
            ContentReadModelsAfterCommit readModelsAfterCommit
    ) {
        this.postPayloadAssembler = postPayloadAssembler;
        this.eventPublisher = eventPublisher;
        this.readModelsAfterCommit = readModelsAfterCommit;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void postPublished(UUID postId) {
        eventPublisher.publishPostPublished(postPayloadAssembler.assemble(postId));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void postUpdated(UUID postId) {
        postUpdated(postId, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void postUpdated(UUID postId, UUID previousCategoryId) {
        var payload = previousCategoryId == null
                ? postPayloadAssembler.assemble(postId)
                : postPayloadAssembler.assemble(postId, previousCategoryId);
        eventPublisher.publishPostUpdated(payload);
        readModelsAfterCommit.postUpdated(
                postId,
                payload.previousCategoryId(),
                payload.categoryId(),
                payload.aggregateVersion()
        );
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void postDeleted(UUID postId) {
        var payload = postPayloadAssembler.assemble(postId);
        eventPublisher.publishPostDeleted(payload);
        readModelsAfterCommit.postDeleted(postId, payload.categoryId(), payload.aggregateVersion());
    }
}
