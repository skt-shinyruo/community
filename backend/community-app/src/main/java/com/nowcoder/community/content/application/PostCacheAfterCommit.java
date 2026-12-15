package com.nowcoder.community.content.application;

import com.nowcoder.community.common.tx.TransactionCompletion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Component
class PostCacheAfterCommit {

    private static final Logger log = LoggerFactory.getLogger(PostCacheAfterCommit.class);

    private final PostFeedCache postFeedCache;
    private final PostSummaryCache postSummaryCache;
    private final PostDetailCache postDetailCache;
    private final TransactionCompletion transactionCompletion;

    PostCacheAfterCommit(
            PostFeedCache postFeedCache,
            PostSummaryCache postSummaryCache,
            PostDetailCache postDetailCache,
            TransactionCompletion transactionCompletion
    ) {
        this.postFeedCache = postFeedCache;
        this.postSummaryCache = postSummaryCache;
        this.postDetailCache = postDetailCache;
        this.transactionCompletion = transactionCompletion;
    }

    void evict(UUID postId, long aggregateVersion) {
        evict(postId, null, null, aggregateVersion);
    }

    void evict(UUID postId, UUID previousBoardId, UUID boardId, long aggregateVersion) {
        evictFeed(postId, previousBoardId, boardId, aggregateVersion);
        evictSummaryAndDetail(postId, aggregateVersion);
    }

    void evictSummaryAndDetail(UUID postId, long aggregateVersion) {
        evictSummary(postId, aggregateVersion);
        runAfterCommit("detail-evict", postId, () -> postDetailCache.evict(postId, aggregateVersion));
    }

    void evictSummaryAndFeed(UUID postId, UUID boardId, long aggregateVersion) {
        evictFeed(postId, null, boardId, aggregateVersion);
        evictSummary(postId, aggregateVersion);
    }

    void evictSummary(UUID postId, long aggregateVersion) {
        runAfterCommit("summary-evict", postId, () -> postSummaryCache.evictAll(List.of(postId), aggregateVersion));
    }

    void terminalEvict(UUID postId, UUID boardId, long aggregateVersion) {
        terminalEvict(postId, null, boardId, aggregateVersion);
    }

    void terminalEvict(UUID postId, UUID previousBoardId, UUID boardId, long aggregateVersion) {
        Set<UUID> boardIds = affectedBoardIds(previousBoardId, boardId);
        if (boardIds.isEmpty()) {
            runAfterCommit(
                    "feed-terminal-remove",
                    postId,
                    () -> postFeedCache.terminalRemove(postId, null, aggregateVersion)
            );
        } else {
            for (UUID affectedBoardId : boardIds) {
                runAfterCommit(
                        "feed-terminal-remove",
                        postId,
                        () -> postFeedCache.terminalRemove(postId, affectedBoardId, aggregateVersion)
                );
            }
        }
        runAfterCommit(
                "summary-terminal-evict",
                postId,
                () -> postSummaryCache.terminalEvict(postId, aggregateVersion)
        );
        runAfterCommit(
                "detail-terminal-evict",
                postId,
                () -> postDetailCache.terminalEvict(postId, aggregateVersion)
        );
    }

    private void evictFeed(UUID postId, UUID previousBoardId, UUID boardId, long aggregateVersion) {
        Set<UUID> boardIds = affectedBoardIds(previousBoardId, boardId);
        if (boardIds.isEmpty()) {
            runAfterCommit("feed-remove", postId, () -> postFeedCache.remove(postId, null, aggregateVersion));
            return;
        }
        for (UUID affectedBoardId : boardIds) {
            runAfterCommit(
                    "feed-remove",
                    postId,
                    () -> postFeedCache.remove(postId, affectedBoardId, aggregateVersion)
            );
        }
    }

    private static Set<UUID> affectedBoardIds(UUID previousBoardId, UUID boardId) {
        Set<UUID> boardIds = new LinkedHashSet<>();
        if (previousBoardId != null) {
            boardIds.add(previousBoardId);
        }
        if (boardId != null) {
            boardIds.add(boardId);
        }
        return boardIds;
    }

    private void runAfterCommit(String operation, UUID postId, Runnable action) {
        transactionCompletion.afterCommit(() -> {
            try {
                action.run();
            } catch (RuntimeException exception) {
                log.warn("[post-cache] operation={} postId={} failed", operation, postId, exception);
            }
        });
    }
}
