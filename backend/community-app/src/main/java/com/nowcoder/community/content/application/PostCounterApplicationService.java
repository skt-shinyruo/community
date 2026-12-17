package com.nowcoder.community.content.application;

import com.nowcoder.community.common.constants.EntityTypes;
import com.nowcoder.community.content.domain.model.DiscussPost;
import com.nowcoder.community.social.api.query.SocialLikeQueryApi;
import com.nowcoder.community.content.domain.model.PostCounterSnapshot;
import com.nowcoder.community.content.domain.repository.BookmarkRepository;
import com.nowcoder.community.content.domain.repository.PostContentRepository;
import com.nowcoder.community.content.domain.repository.PostCounterSnapshotRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
public class PostCounterApplicationService {

    private static final Logger log = LoggerFactory.getLogger(PostCounterApplicationService.class);
    private static final int FLUSH_FACT_BATCH_SIZE = 200;

    private final PostCounterCache postCounterCache;
    private final PostCounterSnapshotRepository postCounterSnapshotRepository;
    private final PostContentRepository postContentRepository;
    private final SocialLikeQueryApi likeQueryApi;
    private final BookmarkRepository bookmarkRepository;
    private final BookmarkCounterReconciliationPort bookmarkCounterReconciliationPort;

    public PostCounterApplicationService(
            PostCounterCache postCounterCache,
            PostCounterSnapshotRepository postCounterSnapshotRepository,
            PostContentRepository postContentRepository,
            SocialLikeQueryApi likeQueryApi,
            BookmarkRepository bookmarkRepository,
            BookmarkCounterReconciliationPort bookmarkCounterReconciliationPort
    ) {
        this.postCounterCache = Objects.requireNonNull(postCounterCache, "postCounterCache must not be null");
        this.postCounterSnapshotRepository = Objects.requireNonNull(
                postCounterSnapshotRepository, "postCounterSnapshotRepository must not be null");
        this.postContentRepository = Objects.requireNonNull(
                postContentRepository, "postContentRepository must not be null");
        this.likeQueryApi = Objects.requireNonNull(likeQueryApi, "likeQueryApi must not be null");
        this.bookmarkRepository = Objects.requireNonNull(bookmarkRepository, "bookmarkRepository must not be null");
        this.bookmarkCounterReconciliationPort = Objects.requireNonNull(
                bookmarkCounterReconciliationPort, "bookmarkCounterReconciliationPort must not be null");
    }

    public void recordView(RecordPostViewCommand command) {
        recordView(command, null);
    }

    public void recordView(RecordPostViewCommand command, PostCounterSnapshot baselineHint) {
        Objects.requireNonNull(command, "command must not be null");
        if (command.postId() == null || command.viewerKey() == null || command.viewerKey().isBlank()) {
            return;
        }
        try {
            UUID postId = command.postId();
            PostCounterSnapshot baseline = baselineHint != null
                    ? baselineHint
                    : loadViewBaseline(postId);
            postCounterCache.recordView(postId, command.viewerKey(), command.viewedAt(), baseline);
        } catch (RuntimeException exception) {
            log.warn("[post-counter] view recording degraded postId={}", command.postId());
        }
    }

    private PostCounterSnapshot loadViewBaseline(UUID postId) {
        if (!postCounterCache.isInitialized(postId)) {
            PostCounterSnapshot cached = defaultIfNull(postCounterCache.get(postId), postId);
            return rebuildBaseline(postId, cached, true);
        }
        return defaultIfNull(postCounterCache.get(postId), postId);
    }

    public record RecordPostViewCommand(UUID postId, String viewerKey, java.time.Instant viewedAt) {
    }

    private PostCounterSnapshot initializeAndGet(UUID postId) {
        PostCounterCache.CachedCounter state = postCounterCache.readState(postId);
        PostCounterSnapshot cached = defaultIfNull(state == null ? null : state.snapshot(), postId);
        if (state != null && state.initialized()) {
            return cached;
        }
        try {
            postCounterCache.initializeIfAbsent(rebuildBaseline(postId, cached, true));
        } catch (PersistentBaselineUnavailableException exception) {
            throw new CounterInitializationDeferredException(cached, exception);
        }
        PostCounterCache.CachedCounter refreshed = postCounterCache.readState(postId);
        return defaultIfNull(refreshed == null ? null : refreshed.snapshot(), postId);
    }

    public PostCounterSnapshot read(UUID postId) {
        return readInternal(postId, true);
    }

    public PostCounterSnapshot readForDetail(UUID postId) {
        return readInternal(postId, false);
    }

    private PostCounterSnapshot readInternal(UUID postId, boolean includeBookmarkCount) {
        if (postId == null) {
            return PostCounterSnapshot.empty();
        }
        PostCounterSnapshot cached;
        try {
            cached = initializeAndGet(postId);
        } catch (CounterInitializationDeferredException exception) {
            log.warn("[post-counter] initialization deferred postId={}", postId);
            cached = exception.cachedSnapshot();
        } catch (RuntimeException exception) {
            log.warn("[post-counter] cache read degraded postId={}", postId);
            cached = rebuildBaseline(postId, PostCounterSnapshot.empty());
        }
        return overlayAuthoritativeFacts(postId, cached, includeBookmarkCount);
    }

    private PostCounterSnapshot rebuildBaseline(UUID postId, PostCounterSnapshot cached) {
        return rebuildBaseline(postId, cached, false);
    }

    private PostCounterSnapshot rebuildBaseline(
            UUID postId,
            PostCounterSnapshot cached,
            boolean requirePersistentBaseline
    ) {
        PostCounterSnapshot persisted = null;
        if (postCounterSnapshotRepository != null) {
            try {
                persisted = postCounterSnapshotRepository.findByPostId(postId);
            } catch (RuntimeException exception) {
                if (requirePersistentBaseline) {
                    throw new PersistentBaselineUnavailableException(exception);
                }
                log.warn("[post-counter] persisted baseline read degraded postId={}", postId);
            }
        }
        PostCounterSnapshot snapshot = defaultIfNull(persisted, postId);
        long viewCount = Math.max(cached.viewCount(), snapshot.viewCount());
        long likeCount = Math.max(cached.likeCount(), snapshot.likeCount());
        long commentCount = Math.max(cached.commentCount(), snapshot.commentCount());
        long bookmarkCount = Math.max(cached.bookmarkCount(), snapshot.bookmarkCount());
        double score = Math.max(cached.score(), snapshot.score());

        if (postContentRepository != null) {
            try {
                DiscussPost post = postContentRepository.getByIdAllowDeleted(postId);
                if (post != null) {
                    commentCount = Math.max(0L, post.getCommentCount());
                    score = Math.max(0.0, post.getScore());
                }
            } catch (RuntimeException ignored) {
                // A deleted/missing post can still have a persisted counter snapshot to flush.
            }
        }
        if (likeQueryApi != null) {
            try {
                likeCount = Math.max(0L, postId == null ? 0L : likeQueryApi.count(EntityTypes.POST, postId));
            } catch (RuntimeException exception) {
                log.warn("[post-counter] like baseline read degraded postId={}", postId);
            }
        }
        if (bookmarkRepository != null) {
            try {
                bookmarkCount = Math.max(0L, bookmarkRepository.countByPostId(postId));
            } catch (RuntimeException exception) {
                log.warn("[post-counter] bookmark baseline read degraded postId={}", postId);
            }
        }
        return new PostCounterSnapshot(
                postId,
                viewCount,
                likeCount,
                commentCount,
                bookmarkCount,
                score,
                snapshot.revision()
        );
    }

    private PostCounterSnapshot overlayAuthoritativeFacts(
            UUID postId,
            PostCounterSnapshot baseline,
            boolean includeBookmarkCount
    ) {
        long likeCount = baseline.likeCount();
        long commentCount = baseline.commentCount();
        long bookmarkCount = baseline.bookmarkCount();
        double score = baseline.score();

        if (postContentRepository != null) {
            try {
                DiscussPost post = postContentRepository.getByIdAllowDeleted(postId);
                if (post != null) {
                    commentCount = Math.max(0L, post.getCommentCount());
                    score = Math.max(0.0, post.getScore());
                }
            } catch (RuntimeException exception) {
                log.warn("[post-counter] post fact read degraded postId={}", postId);
            }
        }
        if (likeQueryApi != null) {
            try {
                likeCount = Math.max(0L, postId == null ? 0L : likeQueryApi.count(EntityTypes.POST, postId));
            } catch (RuntimeException exception) {
                log.warn("[post-counter] like fact read degraded postId={}", postId);
            }
        }
        if (includeBookmarkCount && bookmarkRepository != null) {
            try {
                bookmarkCount = Math.max(0L, bookmarkRepository.countByPostId(postId));
            } catch (RuntimeException exception) {
                log.warn("[post-counter] bookmark fact read degraded postId={}", postId);
            }
        }
        return new PostCounterSnapshot(
                postId,
                baseline.viewCount(),
                likeCount,
                commentCount,
                bookmarkCount,
                score,
                baseline.revision()
        );
    }

    public int flushSnapshots(int batchSize) {
        if (postCounterSnapshotRepository == null) {
            return 0;
        }
        int safeBatchSize = Math.max(1, Math.min(batchSize, 500));
        List<PostCounterCache.DirtyPost> requested = postCounterCache.dirtyPosts(safeBatchSize);
        if (requested == null || requested.isEmpty()) {
            return 0;
        }
        List<FlushCandidate> candidates = new ArrayList<>(requested.size());
        RuntimeException firstFailure = null;
        for (PostCounterCache.DirtyPost dirtyPost : requested) {
            if (dirtyPost == null || dirtyPost.postId() == null) {
                continue;
            }
            UUID postId = dirtyPost.postId();
            try {
                candidates.add(new FlushCandidate(dirtyPost, readFlushBaseline(postId)));
            } catch (RuntimeException exception) {
                if (firstFailure == null) {
                    firstFailure = exception;
                }
                log.warn("[post-counter] snapshot flush retained postId={}: {}", postId, exception.toString());
            }
        }

        List<PostCounterCache.DirtyPost> flushed = new ArrayList<>();
        for (int start = 0; start < candidates.size(); start += FLUSH_FACT_BATCH_SIZE) {
            List<FlushCandidate> chunk = candidates.subList(
                    start,
                    Math.min(candidates.size(), start + FLUSH_FACT_BATCH_SIZE)
            );
            try {
                flushChunk(chunk, flushed);
            } catch (RuntimeException exception) {
                if (firstFailure == null) {
                    firstFailure = exception;
                }
                log.warn(
                        "[post-counter] snapshot flush retained batchSize={} firstPostId={}: {}",
                        chunk.size(),
                        chunk.get(0).dirtyPost().postId(),
                        exception.toString()
                );
            }
        }
        if (!flushed.isEmpty()) {
            postCounterCache.clearDirtyPosts(flushed);
        }
        if (firstFailure != null) {
            throw firstFailure;
        }
        return flushed.size();
    }

    private void flushChunk(List<FlushCandidate> chunk, List<PostCounterCache.DirtyPost> flushed) {
        List<UUID> postIds = chunk.stream()
                .map(candidate -> candidate.dirtyPost().postId())
                .distinct()
                .toList();
        Map<UUID, DiscussPost> postsById = new HashMap<>();
        List<DiscussPost> posts = postContentRepository.listPostsByIdsAllowDeleted(postIds);
        if (posts != null) {
            for (DiscussPost post : posts) {
                if (post != null && post.getId() != null) {
                    postsById.putIfAbsent(post.getId(), post);
                }
            }
        }
        Map<UUID, Long> likesById = safeCountMap(likeQueryApi.counts(EntityTypes.POST, postIds));
        Map<UUID, Long> bookmarksById = safeCountMap(bookmarkRepository.countByPostIds(postIds));

        List<PostCounterSnapshot> snapshots = new ArrayList<>(chunk.size());
        for (FlushCandidate candidate : chunk) {
            UUID postId = candidate.dirtyPost().postId();
            PostCounterSnapshot baseline = candidate.baseline();
            DiscussPost post = postsById.get(postId);
            long commentCount = post == null
                    ? Math.max(0L, baseline.commentCount())
                    : Math.max(0L, post.getCommentCount());
            double score = post == null
                    ? Math.max(0.0, baseline.score())
                    : Math.max(0.0, post.getScore());
            snapshots.add(new PostCounterSnapshot(
                    postId,
                    baseline.viewCount(),
                    Math.max(0L, likesById.getOrDefault(postId, 0L)),
                    commentCount,
                    Math.max(0L, bookmarksById.getOrDefault(postId, 0L)),
                    score,
                    candidate.dirtyPost().revision()
            ));
        }
        postCounterSnapshotRepository.upsertBatch(snapshots);
        for (FlushCandidate candidate : chunk) {
            flushed.add(candidate.dirtyPost());
        }
    }

    private static Map<UUID, Long> safeCountMap(Map<UUID, Long> counts) {
        return counts == null ? Map.of() : counts;
    }

    public int reconcileBookmarkCounters(int batchSize) {
        if (bookmarkCounterReconciliationPort == null
                || bookmarkRepository == null
                || postCounterSnapshotRepository == null) {
            return 0;
        }
        int safeBatchSize = Math.max(1, Math.min(batchSize, 500));
        List<BookmarkCounterReconciliationPort.PendingBookmarkCounter> pending;
        try {
            pending = bookmarkCounterReconciliationPort.listPending(safeBatchSize);
        } catch (RuntimeException exception) {
            log.warn("[post-counter] bookmark reconciliation scan degraded: {}", exception.toString());
            return 0;
        }
        if (pending == null || pending.isEmpty()) {
            return 0;
        }

        int cleared = 0;
        for (BookmarkCounterReconciliationPort.PendingBookmarkCounter token : pending) {
            if (token == null || token.postId() == null || token.revision() <= 0L) {
                continue;
            }
            UUID postId = token.postId();
            try {
                postCounterCache.markDirty(postId);
                long authoritativeCount = Math.max(0L, bookmarkRepository.countByPostId(postId));
                PostCounterSnapshot persisted = postCounterSnapshotRepository.findByPostId(postId);
                if (persisted != null
                        && persisted.bookmarkCount() == authoritativeCount
                        && bookmarkCounterReconciliationPort.clearIfRevision(postId, token.revision())) {
                    cleared++;
                } else {
                    deferBookmarkReconciliation(postId, token.revision());
                }
            } catch (RuntimeException exception) {
                deferBookmarkReconciliation(postId, token.revision());
                log.warn(
                        "[post-counter] bookmark reconciliation retained postId={} revision={}: {}",
                        postId,
                        token.revision(),
                        exception.toString()
                );
            }
        }
        return cleared;
    }

    private void deferBookmarkReconciliation(UUID postId, long revision) {
        try {
            bookmarkCounterReconciliationPort.deferIfRevision(postId, revision);
        } catch (RuntimeException exception) {
            log.warn(
                    "[post-counter] bookmark reconciliation retry rotation degraded postId={} revision={}: {}",
                    postId,
                    revision,
                    exception.toString()
            );
        }
    }

    private PostCounterSnapshot readFlushBaseline(UUID postId) {
        PostCounterSnapshot cached = defaultIfNull(postCounterCache.get(postId), postId);
        if (!postCounterCache.isInitialized(postId)) {
            PostCounterSnapshot persisted = postCounterSnapshotRepository.findByPostId(postId);
            PostCounterSnapshot baseline = mergeBaselines(postId, cached, persisted);
            postCounterCache.initializeIfAbsent(baseline);
            return defaultIfNull(postCounterCache.get(postId), postId);
        }
        return cached;
    }

    private static PostCounterSnapshot mergeBaselines(
            UUID postId,
            PostCounterSnapshot cached,
            PostCounterSnapshot persisted
    ) {
        PostCounterSnapshot persistentBaseline = defaultIfNull(persisted, postId);
        return new PostCounterSnapshot(
                postId,
                Math.max(cached.viewCount(), persistentBaseline.viewCount()),
                Math.max(cached.likeCount(), persistentBaseline.likeCount()),
                Math.max(cached.commentCount(), persistentBaseline.commentCount()),
                Math.max(cached.bookmarkCount(), persistentBaseline.bookmarkCount()),
                Math.max(cached.score(), persistentBaseline.score()),
                Math.max(cached.revision(), persistentBaseline.revision())
        );
    }

    private static PostCounterSnapshot defaultIfNull(PostCounterSnapshot snapshot, UUID postId) {
        return snapshot == null ? new PostCounterSnapshot(postId, 0L, 0L, 0L, 0L, 0.0, 0L) : snapshot;
    }

    private record FlushCandidate(
            PostCounterCache.DirtyPost dirtyPost,
            PostCounterSnapshot baseline
    ) {
    }

    private static final class PersistentBaselineUnavailableException extends RuntimeException {

        private PersistentBaselineUnavailableException(RuntimeException cause) {
            super(cause);
        }
    }

    private static final class CounterInitializationDeferredException extends RuntimeException {

        private final PostCounterSnapshot cachedSnapshot;

        private CounterInitializationDeferredException(
                PostCounterSnapshot cachedSnapshot,
                PersistentBaselineUnavailableException cause
        ) {
            super(cause);
            this.cachedSnapshot = cachedSnapshot;
        }

        private PostCounterSnapshot cachedSnapshot() {
            return cachedSnapshot;
        }
    }
}
