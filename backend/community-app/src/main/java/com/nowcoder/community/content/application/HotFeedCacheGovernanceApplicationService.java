package com.nowcoder.community.content.application;

import com.nowcoder.community.common.exception.BusinessException;
import com.nowcoder.community.common.exception.CommonErrorCode;
import com.nowcoder.community.content.api.action.HotFeedCacheGovernanceActionApi;
import com.nowcoder.community.content.api.model.HotFeedCachePrewarmRequest;
import com.nowcoder.community.content.api.model.HotFeedCachePrewarmResultView;
import com.nowcoder.community.content.api.model.HotFeedCacheStatusView;
import com.nowcoder.community.content.api.model.HotFeedDegradationSignal;
import com.nowcoder.community.content.api.model.UpdateHotFeedDegradationSignalRequest;
import com.nowcoder.community.content.api.query.HotFeedCacheGovernanceQueryApi;
import com.nowcoder.community.content.domain.model.DiscussPost;
import com.nowcoder.community.content.domain.repository.PostContentRepository;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class HotFeedCacheGovernanceApplicationService
        implements HotFeedCacheGovernanceQueryApi, HotFeedCacheGovernanceActionApi {

    private static final String SCOPE_GLOBAL = "global";
    private static final String SCOPE_BOARD = "board";

    private final PostFeedCache postFeedCache;
    private final PostContentRepository postContentRepository;
    private final PostFeedSummaryLoader postFeedSummaryLoader;
    private final ContentFeedPolicyProperties policyProperties;
    private final Clock clock;

    public HotFeedCacheGovernanceApplicationService(
            PostFeedCache postFeedCache,
            PostContentRepository postContentRepository,
            PostFeedSummaryLoader postFeedSummaryLoader,
            ContentFeedPolicyProperties policyProperties,
            Clock clock
    ) {
        this.postFeedCache = Objects.requireNonNull(postFeedCache, "postFeedCache must not be null");
        this.postContentRepository = Objects.requireNonNull(postContentRepository, "postContentRepository must not be null");
        this.postFeedSummaryLoader = Objects.requireNonNull(postFeedSummaryLoader, "postFeedSummaryLoader must not be null");
        this.policyProperties = Objects.requireNonNull(policyProperties, "policyProperties must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public HotFeedCacheStatusView getStatus(String scope, UUID boardId) {
        String normalizedScope = validateScope(scope, boardId);
        HotFeedDegradationSignal signal = safeSignal();
        return new HotFeedCacheStatusView(
                normalizedScope,
                boardId,
                postFeedCache.readRankVersion(),
                SCOPE_BOARD.equals(normalizedScope) ? postFeedCache.countBoardHot(boardId) : postFeedCache.countGlobalHot(),
                true,
                signal.degraded(),
                signal.reason(),
                postFeedCache.readLastPrewarmAt(normalizedScope, boardId)
        );
    }

    @Override
    public HotFeedDegradationSignal getDegradationSignal() {
        return safeSignal();
    }

    @Override
    public HotFeedCachePrewarmResultView prewarm(HotFeedCachePrewarmRequest request) {
        HotFeedCachePrewarmRequest c = validatePrewarm(request);
        List<DiscussPost> posts = SCOPE_BOARD.equals(c.scope())
                ? postContentRepository.listPosts(0, c.limit(), PostContentRepository.ORDER_HOT, c.boardId(), null)
                : postContentRepository.listPosts(0, c.limit(), PostContentRepository.ORDER_HOT);
        List<DiscussPost> loadedPosts = posts == null ? List.of() : posts;
        String rankVersion = policyProperties.getHotRankVersion();
        postFeedCache.writeRankVersion(rankVersion);
        List<PostFeedCache.HotProjectionUpdate> updates = new ArrayList<>(loadedPosts.size());
        for (DiscussPost post : loadedPosts) {
            if (post == null || post.getId() == null) {
                continue;
            }
            updates.add(new PostFeedCache.HotProjectionUpdate(
                    projectionEntry(post, post.getScore()),
                    post.getAggregateVersion(),
                    post.getScoreVersion()
            ));
        }
        if (SCOPE_BOARD.equals(c.scope())) {
            postFeedCache.upsertBoardHotBatch(c.boardId(), updates, rankVersion);
        } else {
            postFeedCache.upsertGlobalHotBatch(updates, rankVersion);
        }
        int warmed = updates.size();
        postFeedSummaryLoader.prewarmCurrentPosts(loadedPosts);
        Instant prewarmAt = clock.instant();
        postFeedCache.writeLastPrewarmAt(c.scope(), c.boardId(), prewarmAt);
        HotFeedDegradationSignal signal = safeSignal();
        return new HotFeedCachePrewarmResultView(
                c.scope(),
                c.boardId(),
                c.limit(),
                loadedPosts.size(),
                warmed,
                rankVersion,
                signal.degraded(),
                signal.reason(),
                prewarmAt
        );
    }

    private static PostFeedCache.HotProjectionEntry projectionEntry(DiscussPost post, double score) {
        return new PostFeedCache.HotProjectionEntry(
                post.getId(), post.getType(), score, post.getCreateTime());
    }

    @Override
    public HotFeedDegradationSignal updateDegradationSignal(UpdateHotFeedDegradationSignalRequest request) {
        if (request == null) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT, "degradation command is required");
        }
        String reason = trim(request.reason());
        PostFeedCache.DegradationSignal signal = postFeedCache.writeDegradationSignal(
                request.degraded(), request.degraded() ? reason : "");
        return new HotFeedDegradationSignal(signal.degraded(), signal.reason(), signal.updatedAt());
    }

    private HotFeedCachePrewarmRequest validatePrewarm(HotFeedCachePrewarmRequest request) {
        if (request == null) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT, "prewarm command is required");
        }
        HotFeedCachePrewarmRequest c = new HotFeedCachePrewarmRequest(
                trim(request.scope()),
                request.boardId(),
                request.limit(),
                trim(request.reason())
        );
        validateScope(c.scope(), c.boardId());
        if (c.limit() < 1 || c.limit() > 500) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT, "limit must be between 1 and 500");
        }
        if (c.reason().isBlank()) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT, "prewarm reason is required");
        }
        return c;
    }

    private String validateScope(String scope, UUID boardId) {
        String normalized = scope == null ? "" : scope.trim();
        if (normalized.isBlank()) {
            normalized = SCOPE_GLOBAL;
        }
        if (!SCOPE_GLOBAL.equals(normalized) && !SCOPE_BOARD.equals(normalized)) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT, "scope must be global or board");
        }
        if (SCOPE_BOARD.equals(normalized) && boardId == null) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT, "boardId is required for board scope");
        }
        return normalized;
    }

    private HotFeedDegradationSignal safeSignal() {
        PostFeedCache.DegradationSignal signal = postFeedCache.readDegradationSignal();
        if (signal == null) {
            return new HotFeedDegradationSignal(false, "", null);
        }
        return new HotFeedDegradationSignal(signal.degraded(), signal.reason(), signal.updatedAt());
    }

    private String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
