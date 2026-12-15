package com.nowcoder.community.content.application;

import com.nowcoder.community.common.tx.TransactionCompletion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class ContentReadModelsAfterCommit {

    private static final Logger log = LoggerFactory.getLogger(ContentReadModelsAfterCommit.class);

    private final PostCounterCache postCounterCache;
    private final CommentPageCache commentPageCache;
    private final PostCacheAfterCommit postCacheAfterCommit;
    private final TransactionCompletion transactionCompletion;

    public ContentReadModelsAfterCommit(
            PostCounterCache postCounterCache,
            CommentPageCache commentPageCache,
            PostCacheAfterCommit postCacheAfterCommit,
            TransactionCompletion transactionCompletion
    ) {
        this.postCounterCache = postCounterCache;
        this.commentPageCache = commentPageCache;
        this.postCacheAfterCommit = postCacheAfterCommit;
        this.transactionCompletion = transactionCompletion;
    }

    public void commentCreated(UUID postId, long aggregateVersion) {
        commentCreated(postId, null, aggregateVersion);
    }

    public void commentCreated(UUID postId, UUID boardId, long aggregateVersion) {
        markCommentCountDirty(postId);
        evictCommentPages(postId);
        postCacheAfterCommit.evictSummaryAndFeed(postId, boardId, aggregateVersion);
    }

    public void commentEdited(UUID postId, long aggregateVersion) {
        commentEdited(postId, null, aggregateVersion);
    }

    public void commentEdited(UUID postId, UUID boardId, long aggregateVersion) {
        evictCommentPages(postId);
        postCacheAfterCommit.evictSummary(postId, aggregateVersion);
    }

    public void commentDeleted(UUID postId, long aggregateVersion) {
        commentDeleted(postId, null, aggregateVersion);
    }

    public void commentDeleted(UUID postId, UUID boardId, long aggregateVersion) {
        markCommentCountDirty(postId);
        evictCommentPages(postId);
        postCacheAfterCommit.evictSummaryAndFeed(postId, boardId, aggregateVersion);
    }

    public void postUpdated(UUID postId, long aggregateVersion) {
        postUpdated(postId, null, null, aggregateVersion);
    }

    public void postUpdated(UUID postId, UUID previousBoardId, UUID boardId, long aggregateVersion) {
        postCacheAfterCommit.evict(postId, previousBoardId, boardId, aggregateVersion);
    }

    public void postDeleted(UUID postId, UUID boardId, long aggregateVersion) {
        postCacheAfterCommit.terminalEvict(postId, boardId, aggregateVersion);
    }

    public void postDeleted(UUID postId, UUID previousBoardId, UUID boardId, long aggregateVersion) {
        postCacheAfterCommit.terminalEvict(postId, previousBoardId, boardId, aggregateVersion);
    }

    private void markCommentCountDirty(UUID postId) {
        runBestEffortAfterCommit("comment-count-dirty", postId, () -> postCounterCache.markDirty(postId));
    }

    private void evictCommentPages(UUID postId) {
        runBestEffortAfterCommit("comment-pages-evict", postId, () -> commentPageCache.evictPost(postId));
    }

    private void runBestEffortAfterCommit(String operation, UUID postId, Runnable action) {
        transactionCompletion.afterCommit(() -> {
            try {
                action.run();
            } catch (RuntimeException ignored) {
                log.warn("[content-read-models] operation={} postId={} failed", operation, postId);
            }
        });
    }
}
