package com.nowcoder.community.content.application;

import com.nowcoder.community.content.application.result.PostSummaryResult;
import com.nowcoder.community.content.domain.model.Category;
import com.nowcoder.community.content.domain.model.DiscussPost;
import com.nowcoder.community.content.domain.repository.CategoryContentRepository;
import com.nowcoder.community.content.domain.repository.PostContentRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class HotPathPrewarmApplicationService {

    private final PostContentRepository postRepository;
    private final CategoryContentRepository categoryRepository;
    private final PostFeedCache feedCache;
    private final PostFeedSummaryLoader summaryLoader;
    private final PostReadApplicationService postReadApplicationService;
    private final ContentFeedPolicyProperties feedProperties;
    private final ContentHotPathProperties hotPathProperties;
    private final HotPathSingleFlight singleFlight;

    public HotPathPrewarmApplicationService(
            PostContentRepository postRepository,
            CategoryContentRepository categoryRepository,
            PostFeedCache feedCache,
            PostFeedSummaryLoader summaryLoader,
            PostReadApplicationService postReadApplicationService,
            ContentFeedPolicyProperties feedProperties,
            ContentHotPathProperties hotPathProperties,
            HotPathSingleFlight singleFlight
    ) {
        this.postRepository = postRepository;
        this.categoryRepository = categoryRepository;
        this.feedCache = feedCache;
        this.summaryLoader = summaryLoader;
        this.postReadApplicationService = postReadApplicationService;
        this.feedProperties = feedProperties == null ? new ContentFeedPolicyProperties() : feedProperties;
        this.hotPathProperties = hotPathProperties == null ? new ContentHotPathProperties() : hotPathProperties;
        this.singleFlight = singleFlight;
    }

    public HotPathPrewarmResult prewarm() {
        return singleFlight.execute(
                "prewarm",
                "content-hot-path",
                hotPathProperties.getPrewarm().lockTtl(),
                this::prewarmUnlocked,
                () -> new HotPathPrewarmResult(0, 0, 0)
        );
    }

    private HotPathPrewarmResult prewarmUnlocked() {
        int pages = Math.max(1, hotPathProperties.getPrewarm().getPages());
        int pageSize = Math.max(1, Math.min(50, hotPathProperties.getPrewarm().getPageSize()));
        int boardLimit = Math.max(0, hotPathProperties.getPrewarm().getBoardLimit());
        String rankVersion = feedProperties.getHotRankVersion();
        Set<UUID> detailIds = new LinkedHashSet<>();
        int feedPages = 0;
        int summaries = 0;

        feedCache.writeRankVersion(rankVersion);
        for (int page = 0; page < pages; page++) {
            List<DiscussPost> posts = safePosts(postRepository.listPosts(page, pageSize, PostContentRepository.ORDER_HOT));
            summaries += warmPosts(posts, null, rankVersion, detailIds);
            feedPages += posts.isEmpty() ? 0 : 1;
        }

        int boards = 0;
        for (Category category : safeCategories(categoryRepository.listCategories())) {
            if (category == null || category.getId() == null) {
                continue;
            }
            if (boards++ >= boardLimit) {
                break;
            }
            UUID boardId = category.getId();
            for (int page = 0; page < pages; page++) {
                List<DiscussPost> posts = safePosts(postRepository.listPosts(page, pageSize, PostContentRepository.ORDER_HOT, boardId, null));
                summaries += warmPosts(posts, boardId, rankVersion, detailIds);
                feedPages += posts.isEmpty() ? 0 : 1;
            }
        }
        int details = detailIds.isEmpty()
                ? 0
                : postReadApplicationService.prewarmDetails(List.copyOf(detailIds));
        return new HotPathPrewarmResult(feedPages, summaries, details);
    }

    private int warmPosts(
            List<DiscussPost> posts,
            UUID boardId,
            String rankVersion,
            Set<UUID> detailIds
    ) {
        List<DiscussPost> validPosts = safePosts(posts).stream()
                .filter(post -> post != null && post.getId() != null)
                .toList();
        if (validPosts.isEmpty()) {
            return 0;
        }
        List<PostFeedCache.HotProjectionUpdate> updates = validPosts.stream()
                .map(post -> new PostFeedCache.HotProjectionUpdate(
                        projectionEntry(post),
                        post.getAggregateVersion(),
                        post.getScoreVersion()
                ))
                .toList();
        if (boardId == null) {
            feedCache.upsertGlobalHotBatch(updates, rankVersion);
        } else {
            feedCache.upsertBoardHotBatch(boardId, updates, rankVersion);
        }
        for (DiscussPost post : validPosts) {
            detailIds.add(post.getId());
        }

        List<PostSummaryResult> summaryResults = safeSummaries(summaryLoader.prewarmCurrentPosts(validPosts));
        return summaryResults.size();
    }

    private static PostFeedCache.HotProjectionEntry projectionEntry(DiscussPost post) {
        return new PostFeedCache.HotProjectionEntry(
                post.getId(), post.getType(), post.getScore(), post.getCreateTime());
    }

    private static List<DiscussPost> safePosts(List<DiscussPost> posts) {
        return posts == null ? List.of() : posts;
    }

    private static List<PostSummaryResult> safeSummaries(List<PostSummaryResult> summaries) {
        return summaries == null ? List.of() : summaries;
    }

    private static List<Category> safeCategories(List<Category> categories) {
        return categories == null ? List.of() : new ArrayList<>(categories);
    }

    public record HotPathPrewarmResult(
            int feedPages,
            int summaries,
            int details
    ) {
    }
}
