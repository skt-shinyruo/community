package com.nowcoder.community.content.application;

import com.nowcoder.community.content.contracts.event.CommentPayload;
import com.nowcoder.community.content.contracts.event.ModerationPayload;
import com.nowcoder.community.content.contracts.event.PostPayload;
import com.nowcoder.community.content.contracts.event.PostScorePayload;

import java.util.List;

public interface ContentEventPublisher {

    void publishPostPublished(PostPayload payload);

    void publishPostUpdated(PostPayload payload);

    void publishPostScoreUpdated(PostScorePayload payload);

    void publishPostDeleted(PostPayload payload);

    void publishCommentCreated(CommentPayload payload);

    void publishCommentDeleted(CommentPayload payload);

    default void publishCommentsDeleted(List<CommentPayload> payloads) {
        if (payloads == null || payloads.isEmpty()) {
            return;
        }
        for (CommentPayload payload : payloads) {
            publishCommentDeleted(payload);
        }
    }

    void publishModerationActionApplied(ModerationPayload payload);
}
