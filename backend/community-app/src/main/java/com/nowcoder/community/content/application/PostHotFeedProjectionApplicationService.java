package com.nowcoder.community.content.application;

import com.nowcoder.community.common.constants.EntityTypes;
import com.nowcoder.community.common.tx.TransactionCompletion;
import com.nowcoder.community.social.api.query.SocialLikeQueryApi;
import com.nowcoder.community.content.domain.model.DiscussPost;
import com.nowcoder.community.content.domain.repository.PostContentRepository;
import com.nowcoder.community.content.domain.service.PostHotnessDomainService;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
public class PostHotFeedProjectionApplicationService {

    private final PostContentRepository postContentRepository;
    private final SocialLikeQueryApi likeQueryApi;
    private final PostFeedCache postFeedCache;
    private final PostSummaryCache postSummaryCache;
    private final PostDetailCache postDetailCache;
    private final PostCounterCache postCounterCache;
    private final PostHotnessDomainService postHotnessDomainService;
    private final ContentFeedPolicyProperties policyProperties;
    private final HotFeedProjectionGuard projectionGuard;
    private final TransactionCompletion projectionCompletion;
    private final PostHotFeedProjectionTransactionOperations transactionOperations;

    public PostHotFeedProjectionApplicationService(
            PostContentRepository postContentRepository,
            SocialLikeQueryApi likeQueryApi,
            PostFeedCache postFeedCache,
            PostSummaryCache postSummaryCache,
            PostDetailCache postDetailCache,
            PostCounterCache postCounterCache,
            PostHotnessDomainService postHotnessDomainService,
            ContentFeedPolicyProperties policyProperties,
            HotFeedProjectionGuard projectionGuard,
            PostHotFeedProjectionTransactionOperations transactionOperations,
            TransactionCompletion projectionCompletion
    ) {
        this.postContentRepository = Objects.requireNonNull(
                postContentRepository, "postContentRepository must not be null");
        this.likeQueryApi = Objects.requireNonNull(likeQueryApi, "likeQueryApi must not be null");
        this.postFeedCache = Objects.requireNonNull(postFeedCache, "postFeedCache must not be null");
        this.postSummaryCache = Objects.requireNonNull(postSummaryCache, "postSummaryCache must not be null");
        this.postDetailCache = Objects.requireNonNull(postDetailCache, "postDetailCache must not be null");
        this.postCounterCache = Objects.requireNonNull(postCounterCache, "postCounterCache must not be null");
        this.postHotnessDomainService = Objects.requireNonNull(
                postHotnessDomainService, "postHotnessDomainService must not be null");
        this.policyProperties = Objects.requireNonNull(policyProperties, "policyProperties must not be null");
        this.projectionGuard = Objects.requireNonNull(projectionGuard, "projectionGuard must not be null");
        this.transactionOperations = Objects.requireNonNull(transactionOperations, "transactionOperations must not be null");
        this.projectionCompletion = Objects.requireNonNull(projectionCompletion, "projectionCompletion must not be null");
    }

    public void project(ProjectPostHotFeedCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        UUID postId = command.postId();
        if (postId == null) {
            return;
        }
        if (!StringUtils.hasText(command.sourceEventId())
                || command.sourceVersion() <= 0L
                || command.sourceVersionLane() == null) {
            return;
        }
        HotFeedProjectionGuard.ProjectionAttempt attempt = projectionGuard.tryBegin(
                postId,
                command.sourceEventId().trim(),
                command.sourceVersion(),
                command.sourceVersionLane(),
                command.terminalDeletion()
        );
        if (!attempt.accepted()) {
            return;
        }

        boolean committed = false;
        try {
            String rankVersion = policyProperties.getHotRankVersion();
            if (command.terminalDeletion()) {
                if (!projectionGuard.isCurrent(attempt)) {
                    return;
                }
                postFeedCache.writeRankVersion(rankVersion);
                long aggregateVersion = command.sourceVersionLane() == PostProjectionVersionLane.POST
                        ? command.sourceVersion()
                        : 0L;
                terminallyEvictReadModels(
                        postId,
                        affectedBoardIds(command, null),
                        aggregateVersion
                );
                commitAfterTransaction(attempt);
                committed = true;
                return;
            }

            DiscussPost post = postContentRepository.getByIdAllowDeleted(postId);
            if (!projectionGuard.isCurrent(attempt)) {
                return;
            }
            if (post == null) {
                postFeedCache.writeRankVersion(rankVersion);
                long aggregateVersion = command.sourceVersionLane() == PostProjectionVersionLane.POST
                        ? command.sourceVersion()
                        : 0L;
                terminallyEvictReadModels(
                        postId,
                        affectedBoardIds(command, null),
                        aggregateVersion
                );
                commitAfterTransaction(attempt);
                committed = true;
                return;
            }
            if (post.isDeleted()) {
                postFeedCache.writeRankVersion(rankVersion);
                terminallyEvictReadModels(
                        postId,
                        affectedBoardIds(command, post.getCategoryId()),
                        post.getAggregateVersion()
                );
                commitAfterTransaction(attempt);
                committed = true;
                return;
            }

            UUID boardId = post.getCategoryId();
            long aggregateVersion = post.getAggregateVersion();
            long likeCount = likeQueryApi.count(EntityTypes.POST, postId);
            double score = postHotnessDomainService.recomputeScore(post, likeCount);
            if (!projectionGuard.isCurrent(attempt)) {
                return;
            }
            long scoreVersion = transactionOperations.updateScore(postId, score, aggregateVersion);
            if (!projectionGuard.isCurrent(attempt)) {
                return;
            }
            postCounterCache.markDirty(postId);
            postFeedCache.writeRankVersion(rankVersion);
            removeFeedMembership(postId, affectedBoardIds(command, boardId), aggregateVersion);
            PostFeedCache.HotProjectionEntry projectionEntry = new PostFeedCache.HotProjectionEntry(
                    postId, post.getType(), score, post.getCreateTime());
            postFeedCache.upsertGlobalHot(projectionEntry, rankVersion, aggregateVersion, scoreVersion);
            if (boardId != null) {
                postFeedCache.upsertBoardHot(
                        boardId, projectionEntry, rankVersion, aggregateVersion, scoreVersion);
            }
            postSummaryCache.evictAll(List.of(postId), aggregateVersion, scoreVersion);
            if (command.detailInvalidation()) {
                postDetailCache.evict(postId, aggregateVersion);
            }
            commitAfterTransaction(attempt);
            committed = true;
        } finally {
            if (!committed) {
                projectionGuard.abort(attempt);
            }
        }
    }

    private void removeFeedMembership(UUID postId, Set<UUID> boardIds, long aggregateVersion) {
        if (boardIds.isEmpty()) {
            postFeedCache.remove(postId, null, aggregateVersion);
            return;
        }
        for (UUID boardId : boardIds) {
            postFeedCache.remove(postId, boardId, aggregateVersion);
        }
    }

    private void terminallyEvictReadModels(UUID postId, Set<UUID> boardIds, long aggregateVersion) {
        if (boardIds.isEmpty()) {
            postFeedCache.terminalRemove(postId, null, aggregateVersion);
        } else {
            for (UUID boardId : boardIds) {
                postFeedCache.terminalRemove(postId, boardId, aggregateVersion);
            }
        }
        postSummaryCache.terminalEvict(postId, aggregateVersion);
        postDetailCache.terminalEvict(postId, aggregateVersion);
    }

    private static Set<UUID> affectedBoardIds(ProjectPostHotFeedCommand command, UUID persistedBoardId) {
        Set<UUID> boardIds = new LinkedHashSet<>();
        if (persistedBoardId != null) {
            boardIds.add(persistedBoardId);
        }
        if (command.boardId() != null) {
            boardIds.add(command.boardId());
        }
        if (command.previousBoardId() != null) {
            boardIds.add(command.previousBoardId());
        }
        return boardIds;
    }

    private void commitAfterTransaction(HotFeedProjectionGuard.ProjectionAttempt attempt) {
        projectionCompletion.afterCommit(() -> projectionGuard.commit(attempt));
        projectionCompletion.afterRollback(() -> projectionGuard.abort(attempt));
    }

    public record ProjectPostHotFeedCommand(
            UUID postId,
            UUID boardId,
            UUID previousBoardId,
            String sourceEventId,
            long sourceVersion,
            PostProjectionVersionLane sourceVersionLane,
            boolean terminalDeletion,
            boolean detailInvalidation
    ) {

        public ProjectPostHotFeedCommand(
                UUID postId,
                UUID boardId,
                String sourceEventId,
                long sourceVersion,
                PostProjectionVersionLane sourceVersionLane,
                boolean terminalDeletion
        ) {
            this(
                    postId,
                    boardId,
                    null,
                    sourceEventId,
                    sourceVersion,
                    sourceVersionLane,
                    terminalDeletion,
                    legacyDetailInvalidation(boardId, sourceVersionLane, terminalDeletion)
            );
        }

        private static boolean legacyDetailInvalidation(
                UUID boardId,
                PostProjectionVersionLane sourceVersionLane,
                boolean terminalDeletion
        ) {
            if (terminalDeletion || sourceVersionLane == null) {
                return false;
            }
            if (sourceVersionLane == PostProjectionVersionLane.SOCIAL
                    || sourceVersionLane == PostProjectionVersionLane.COMMENT) {
                return false;
            }
            return boardId != null;
        }
    }
}
