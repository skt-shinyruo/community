package com.nowcoder.community.content.application;

import com.nowcoder.community.common.exception.BusinessException;
import com.nowcoder.community.content.api.query.PostReadQueryApi.PostSummaryView;
import com.nowcoder.community.content.api.query.PostReadQueryApi.RecentUserCommentView;
import com.nowcoder.community.content.application.result.PostDetailResult;
import com.nowcoder.community.content.application.result.PostSummaryResult;
import com.nowcoder.community.content.domain.model.PostCounterSnapshot;
import com.nowcoder.community.content.domain.repository.BookmarkRepository;
import com.nowcoder.community.content.domain.repository.CommentContentRepository;
import com.nowcoder.community.content.domain.repository.PostContentBlockRepository;
import com.nowcoder.community.content.domain.repository.PostContentRepository;
import com.nowcoder.community.content.domain.repository.PostMediaAssetRepository;
import com.nowcoder.community.content.domain.repository.SubscriptionRepository;
import com.nowcoder.community.content.domain.repository.TagContentRepository;
import com.nowcoder.community.content.application.PostDetailAssembler;
import com.nowcoder.community.content.application.PostSummaryAssembler;
import com.nowcoder.community.content.application.RecentUserCommentAssembler;
import com.nowcoder.community.content.domain.model.Comment;
import com.nowcoder.community.content.domain.model.DiscussPost;
import com.nowcoder.community.content.domain.model.PostContentBlock;
import com.nowcoder.community.content.exception.ContentErrorCode;
import com.nowcoder.community.common.constants.EntityTypes;
import com.nowcoder.community.social.api.query.SocialLikeQueryApi;
import com.nowcoder.community.content.application.ContentTextCodec;
import com.nowcoder.community.content.infrastructure.text.SpringHtmlContentTextCodec;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.nowcoder.community.content.support.CommentTestBuilder.aComment;
import static com.nowcoder.community.support.TestUuids.uuid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PostReadApplicationServiceTest {

    @Test
    void listPostsShouldAssemblePostSummariesWithoutHttpDtoProjection() {
        PostContentRepository postService = mock(PostContentRepository.class);
        CommentContentRepository commentService = mock(CommentContentRepository.class);
        SocialLikeQueryApi likeQueryService = mock(SocialLikeQueryApi.class);
        TagContentRepository tagService = mock(TagContentRepository.class);
        BookmarkRepository bookmarkService = mock(BookmarkRepository.class);
        SubscriptionRepository subscriptionService = mock(SubscriptionRepository.class);
        PostContentBlockRepository blockRepository = mock(PostContentBlockRepository.class);
        PostMediaAssetRepository mediaAssetRepository = mock(PostMediaAssetRepository.class);
        PostDetailCache postDetailCache = mock(PostDetailCache.class);
        UUID postId = uuid(10);
        UUID authorUserId = uuid(2);
        UUID lastReplyUserId = uuid(3);

        DiscussPost post = new DiscussPost();
        post.setId(postId);
        post.setUserId(authorUserId);
        post.setTitle("&lt;title&gt;");
        post.setCommentCount(3);

        Comment lastActivity = aComment()
                .userId(lastReplyUserId)
                .createTime(new Date(2_000))
                .content("&lt;latest reply&gt;")
                .build();

        when(postService.listPosts(0, 10, PostContentRepository.ORDER_LATEST, null, null)).thenReturn(List.of(post));
        when(commentService.getLatestPostActivitiesByPostIds(List.of(postId))).thenReturn(Map.of(postId, lastActivity));
        when(tagService.getTagsByPostIds(List.of(postId))).thenReturn(Map.of(postId, List.of("java")));
        when(blockRepository.listByPostIds(List.of(postId))).thenReturn(Map.of(postId, List.of(paragraphBlock(postId, "&lt;content&gt;"))));

        PostReadApplicationService service = service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache
        );

        List<PostSummaryResult> views = service.listPosts(null, "latest", null, null, false, 0, 10);

        assertThat(views).hasSize(1);
        assertThat(views.get(0).id()).isEqualTo(postId);
        assertThat(views.get(0).title()).isEqualTo("<title>");
        assertThat(views.get(0).preview()).isEqualTo("<content>");
        assertThat(views.get(0).tags()).containsExactly("java");
        assertThat(views.get(0).lastActivityTime()).isEqualTo(lastActivity.getCreateTime());
        assertThat(views.get(0).lastReplyPreview()).isEqualTo("<latest reply>");
    }

    @Test
    void getPostDetailShouldAssembleTagsLikesAndBookmarkStateWithoutHttpDtoProjection() {
        PostContentRepository postService = mock(PostContentRepository.class);
        CommentContentRepository commentService = mock(CommentContentRepository.class);
        SocialLikeQueryApi likeQueryService = mock(SocialLikeQueryApi.class);
        TagContentRepository tagService = mock(TagContentRepository.class);
        BookmarkRepository bookmarkService = mock(BookmarkRepository.class);
        SubscriptionRepository subscriptionService = mock(SubscriptionRepository.class);
        PostContentBlockRepository blockRepository = mock(PostContentBlockRepository.class);
        PostMediaAssetRepository mediaAssetRepository = mock(PostMediaAssetRepository.class);
        PostDetailCache postDetailCache = mock(PostDetailCache.class);
        PostCounterApplicationService postCounterApplicationService = mock(PostCounterApplicationService.class);
        UUID currentUserId = uuid(7);
        UUID postId = uuid(10);
        UUID authorUserId = uuid(8);
        UUID categoryId = uuid(3);

        DiscussPost post = new DiscussPost();
        post.setId(postId);
        post.setUserId(authorUserId);
        post.setTitle("&lt;title&gt;");
        post.setType(1);
        post.setStatus(0);
        post.setCreateTime(new Date(1_000));
        post.setUpdateTime(new Date(2_000));
        post.setEditCount(2);
        post.setCommentCount(5);
        post.setScore(12.5);
        post.setCategoryId(categoryId);
        post.setAggregateVersion(7L);

        when(postService.getById(postId)).thenReturn(post);
        when(blockRepository.listByPostId(postId)).thenReturn(List.of(paragraphBlock(postId, "&lt;body&gt;")));
        when(tagService.getTagsByPostIds(List.of(postId))).thenReturn(Map.of(postId, List.of("java", "spring")));
        when(postCounterApplicationService.readForDetail(postId)).thenReturn(new PostCounterSnapshot(postId, 3L, 9L, 5L, 2L, 12.5));
        when(likeQueryService.isLiked(currentUserId, EntityTypes.POST, postId)).thenReturn(true);
        when(bookmarkService.hasBookmarked(currentUserId, postId)).thenReturn(true);

        PostReadApplicationService service = service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache,
                postCounterApplicationService
        );

        PostDetailResult detail = service.getPostDetail(currentUserId, postId);

        assertThat(detail.id()).isEqualTo(postId);
        assertThat(detail.title()).isEqualTo("<title>");
        assertThat(detail.blocks()).singleElement().satisfies(block -> {
            assertThat(block.type()).isEqualTo("paragraph");
            assertThat(block.text()).isEqualTo("<body>");
        });
        assertThat(detail.tags()).containsExactly("java", "spring");
        assertThat(detail.likeCount()).isEqualTo(9L);
        assertThat(detail.liked()).isTrue();
        assertThat(detail.bookmarked()).isTrue();
    }

    @Test
    void detailShouldReturnCachedShellBeforeFallingBackToRepositories() {
        PostContentRepository postService = mock(PostContentRepository.class);
        CommentContentRepository commentService = mock(CommentContentRepository.class);
        SocialLikeQueryApi likeQueryService = mock(SocialLikeQueryApi.class);
        TagContentRepository tagService = mock(TagContentRepository.class);
        BookmarkRepository bookmarkService = mock(BookmarkRepository.class);
        SubscriptionRepository subscriptionService = mock(SubscriptionRepository.class);
        PostContentBlockRepository blockRepository = mock(PostContentBlockRepository.class);
        PostMediaAssetRepository mediaAssetRepository = mock(PostMediaAssetRepository.class);
        PostDetailCache postDetailCache = mock(PostDetailCache.class);
        UUID postId = uuid(100);

        when(postDetailCache.get(postId)).thenReturn(detail(postId));

        PostReadApplicationService service = service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache
        );

        PostDetailResult result = service.getPostDetail(null, postId);

        assertThat(result.id()).isEqualTo(postId);
        verifyNoInteractions(postService, blockRepository, tagService, likeQueryService, bookmarkService);
    }

    @Test
    void detailShouldOverlayCounterSnapshotOnCacheHit() {
        PostContentRepository postService = mock(PostContentRepository.class);
        CommentContentRepository commentService = mock(CommentContentRepository.class);
        SocialLikeQueryApi likeQueryService = mock(SocialLikeQueryApi.class);
        TagContentRepository tagService = mock(TagContentRepository.class);
        BookmarkRepository bookmarkService = mock(BookmarkRepository.class);
        SubscriptionRepository subscriptionService = mock(SubscriptionRepository.class);
        PostContentBlockRepository blockRepository = mock(PostContentBlockRepository.class);
        PostMediaAssetRepository mediaAssetRepository = mock(PostMediaAssetRepository.class);
        PostDetailCache postDetailCache = mock(PostDetailCache.class);
        PostCounterApplicationService postCounterApplicationService = mock(PostCounterApplicationService.class);
        UUID postId = uuid(102);

        when(postDetailCache.get(postId)).thenReturn(detail(postId));
        when(postCounterApplicationService.readForDetail(postId)).thenReturn(new PostCounterSnapshot(postId, 15L, 9L, 7L, 0L, 33.5));

        PostReadApplicationService service = service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache,
                postCounterApplicationService
        );

        PostDetailResult result = service.getPostDetail(null, postId);

        assertThat(result.likeCount()).isEqualTo(9L);
        assertThat(result.commentCount()).isEqualTo(7);
        assertThat(result.score()).isEqualTo(33.5);
        verify(postCounterApplicationService).readForDetail(postId);
        verifyNoInteractions(postService, blockRepository, tagService, likeQueryService, bookmarkService);
    }

    @Test
    void detailShouldOverlayViewerSpecificStateOnAuthenticatedCacheHit() {
        PostContentRepository postService = mock(PostContentRepository.class);
        CommentContentRepository commentService = mock(CommentContentRepository.class);
        SocialLikeQueryApi likeQueryService = mock(SocialLikeQueryApi.class);
        TagContentRepository tagService = mock(TagContentRepository.class);
        BookmarkRepository bookmarkService = mock(BookmarkRepository.class);
        SubscriptionRepository subscriptionService = mock(SubscriptionRepository.class);
        PostContentBlockRepository blockRepository = mock(PostContentBlockRepository.class);
        PostMediaAssetRepository mediaAssetRepository = mock(PostMediaAssetRepository.class);
        PostDetailCache postDetailCache = mock(PostDetailCache.class);
        UUID currentUserId = uuid(700);
        UUID postId = uuid(101);

        when(postDetailCache.get(postId)).thenReturn(detail(postId));
        when(likeQueryService.isLiked(currentUserId, EntityTypes.POST, postId)).thenReturn(true);
        when(bookmarkService.hasBookmarked(currentUserId, postId)).thenReturn(true);

        PostReadApplicationService service = service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache
        );

        PostDetailResult result = service.getPostDetail(currentUserId, postId);

        assertThat(result.id()).isEqualTo(postId);
        assertThat(result.liked()).isTrue();
        assertThat(result.bookmarked()).isTrue();
        verify(postDetailCache).get(postId);
        verify(likeQueryService).isLiked(currentUserId, EntityTypes.POST, postId);
        verify(bookmarkService).hasBookmarked(currentUserId, postId);
        verifyNoInteractions(postService, blockRepository, tagService, mediaAssetRepository);
    }

    @Test
    void consecutiveDetailReadsShouldKeepHittingShellCacheWhileCountersAndViewerStateChange() {
        PostContentRepository postService = mock(PostContentRepository.class);
        CommentContentRepository commentService = mock(CommentContentRepository.class);
        SocialLikeQueryApi likeQueryService = mock(SocialLikeQueryApi.class);
        TagContentRepository tagService = mock(TagContentRepository.class);
        BookmarkRepository bookmarkService = mock(BookmarkRepository.class);
        SubscriptionRepository subscriptionService = mock(SubscriptionRepository.class);
        PostContentBlockRepository blockRepository = mock(PostContentBlockRepository.class);
        PostMediaAssetRepository mediaAssetRepository = mock(PostMediaAssetRepository.class);
        PostDetailCache postDetailCache = mock(PostDetailCache.class);
        PostCounterApplicationService postCounterApplicationService = mock(PostCounterApplicationService.class);
        UUID currentUserId = uuid(701);
        UUID postId = uuid(103);

        when(postDetailCache.get(postId)).thenReturn(detail(postId));
        when(postCounterApplicationService.readForDetail(postId))
                .thenReturn(new PostCounterSnapshot(postId, 0L, 1L, 1L, 0L, 10.0))
                .thenReturn(new PostCounterSnapshot(postId, 0L, 2L, 2L, 1L, 20.0));
        when(likeQueryService.isLiked(currentUserId, EntityTypes.POST, postId)).thenReturn(false, true);
        when(bookmarkService.hasBookmarked(currentUserId, postId)).thenReturn(false, true);

        PostReadApplicationService service = service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache,
                postCounterApplicationService
        );

        PostDetailResult before = service.getPostDetail(currentUserId, postId);
        PostDetailResult after = service.getPostDetail(currentUserId, postId);

        assertThat(before.commentCount()).isEqualTo(1);
        assertThat(before.likeCount()).isEqualTo(1L);
        assertThat(before.liked()).isFalse();
        assertThat(before.bookmarked()).isFalse();
        assertThat(after.commentCount()).isEqualTo(2);
        assertThat(after.likeCount()).isEqualTo(2L);
        assertThat(after.score()).isEqualTo(20.0);
        assertThat(after.liked()).isTrue();
        assertThat(after.bookmarked()).isTrue();
        verify(postDetailCache, org.mockito.Mockito.times(2)).get(postId);
        verify(postDetailCache, never()).put(any(), any(), anyLong());
        verifyNoInteractions(postService, blockRepository, tagService);
    }

    @Test
    void detailShouldWriteViewerNeutralShellIntoCacheOnMiss() {
        PostContentRepository postService = mock(PostContentRepository.class);
        CommentContentRepository commentService = mock(CommentContentRepository.class);
        SocialLikeQueryApi likeQueryService = mock(SocialLikeQueryApi.class);
        TagContentRepository tagService = mock(TagContentRepository.class);
        BookmarkRepository bookmarkService = mock(BookmarkRepository.class);
        SubscriptionRepository subscriptionService = mock(SubscriptionRepository.class);
        PostContentBlockRepository blockRepository = mock(PostContentBlockRepository.class);
        PostMediaAssetRepository mediaAssetRepository = mock(PostMediaAssetRepository.class);
        PostDetailCache postDetailCache = mock(PostDetailCache.class);
        UUID currentUserId = uuid(7);
        UUID postId = uuid(10);
        UUID authorUserId = uuid(8);
        UUID categoryId = uuid(3);

        DiscussPost post = new DiscussPost();
        post.setId(postId);
        post.setUserId(authorUserId);
        post.setTitle("&lt;title&gt;");
        post.setType(1);
        post.setStatus(0);
        post.setCreateTime(new Date(1_000));
        post.setUpdateTime(new Date(2_000));
        post.setEditCount(2);
        post.setCommentCount(5);
        post.setScore(12.5);
        post.setCategoryId(categoryId);
        post.setAggregateVersion(7L);

        when(postService.getById(postId)).thenReturn(post);
        when(blockRepository.listByPostId(postId)).thenReturn(List.of(paragraphBlock(postId, "&lt;body&gt;")));
        when(tagService.getTagsByPostIds(List.of(postId))).thenReturn(Map.of(postId, List.of("java", "spring")));
        when(likeQueryService.count(EntityTypes.POST, postId)).thenReturn(9L);
        when(likeQueryService.isLiked(currentUserId, EntityTypes.POST, postId)).thenReturn(true);
        when(bookmarkService.hasBookmarked(currentUserId, postId)).thenReturn(true);

        PostReadApplicationService service = service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache
        );

        PostDetailResult result = service.getPostDetail(currentUserId, postId);

        assertThat(result.liked()).isTrue();
        assertThat(result.bookmarked()).isTrue();
        verify(postDetailCache).put(eq(postId), argThat(detail ->
                detail != null
                        && detail.id().equals(postId)
                        && !detail.liked()
                        && !detail.bookmarked()), eq(7L));
    }

    @Test
    void viewPostDetailShouldReuseCounterSnapshotForViewRecording() {
        PostContentRepository postService = mock(PostContentRepository.class);
        CommentContentRepository commentService = mock(CommentContentRepository.class);
        SocialLikeQueryApi likeQueryService = mock(SocialLikeQueryApi.class);
        TagContentRepository tagService = mock(TagContentRepository.class);
        BookmarkRepository bookmarkService = mock(BookmarkRepository.class);
        SubscriptionRepository subscriptionService = mock(SubscriptionRepository.class);
        PostContentBlockRepository blockRepository = mock(PostContentBlockRepository.class);
        PostMediaAssetRepository mediaAssetRepository = mock(PostMediaAssetRepository.class);
        PostDetailCache postDetailCache = mock(PostDetailCache.class);
        PostCounterApplicationService postCounterApplicationService = mock(PostCounterApplicationService.class);
        UUID postId = uuid(101);
        Instant viewedAt = Instant.parse("2026-07-06T10:00:00Z");
        PostCounterSnapshot counters = new PostCounterSnapshot(postId, 12L, 3L, 4L, 5L, 6.0, 9L);

        when(postDetailCache.get(postId)).thenReturn(detail(postId));
        when(postCounterApplicationService.readForDetail(postId)).thenReturn(counters);
        PostReadApplicationService service = service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache,
                postCounterApplicationService
        );

        PostDetailResult result = service.viewPostDetail(null, postId, "anon:198.51.100.1|test-agent", viewedAt);

        assertThat(result.id()).isEqualTo(postId);
        verify(postCounterApplicationService).recordView(
                new PostCounterApplicationService.RecordPostViewCommand(
                        postId,
                        "anon:198.51.100.1|test-agent",
                        viewedAt
                ),
                counters
        );
    }

    @Test
    void getPostDetailShouldLoadShellThroughSingleFlightOnCacheMiss() {
        PostContentRepository postService = mock(PostContentRepository.class);
        CommentContentRepository commentService = mock(CommentContentRepository.class);
        SocialLikeQueryApi likeQueryService = mock(SocialLikeQueryApi.class);
        TagContentRepository tagService = mock(TagContentRepository.class);
        BookmarkRepository bookmarkService = mock(BookmarkRepository.class);
        SubscriptionRepository subscriptionService = mock(SubscriptionRepository.class);
        PostContentBlockRepository blockRepository = mock(PostContentBlockRepository.class);
        PostMediaAssetRepository mediaAssetRepository = mock(PostMediaAssetRepository.class);
        PostDetailCache postDetailCache = mock(PostDetailCache.class);
        PostCounterApplicationService postCounterApplicationService = mock(PostCounterApplicationService.class);
        HotPathSingleFlight singleFlight = mock(HotPathSingleFlight.class);
        UUID postId = uuid(10);
        UUID authorUserId = uuid(8);

        DiscussPost post = new DiscussPost();
        post.setId(postId);
        post.setUserId(authorUserId);
        post.setTitle("&lt;title&gt;");
        post.setCreateTime(new Date(1_000));

        when(postDetailCache.get(postId)).thenReturn(null);
        when(singleFlight.execute(eq("post_detail"), eq(postId.toString()), any(), any(), any()))
                .thenAnswer(invocation -> {
                    java.util.function.Supplier<PostDetailResult> loader = invocation.getArgument(3);
                    return loader.get();
                });
        when(postService.getById(postId)).thenReturn(post);
        when(blockRepository.listByPostId(postId)).thenReturn(List.of(paragraphBlock(postId, "&lt;body&gt;")));
        when(tagService.getTagsByPostIds(List.of(postId))).thenReturn(Map.of(postId, List.of("java")));
        when(postCounterApplicationService.readForDetail(postId)).thenReturn(PostCounterSnapshot.empty());

        PostReadApplicationService service = service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache,
                postCounterApplicationService,
                singleFlight
        );

        PostDetailResult result = service.getPostDetail(null, postId);

        assertThat(result.id()).isEqualTo(postId);
        verify(singleFlight).execute(eq("post_detail"), eq(postId.toString()), any(), any(), any());
    }

    @Test
    void concurrentDetailCacheMissesShouldCoalesceToOneDataSourceLoad() throws Exception {
        PostContentRepository postService = mock(PostContentRepository.class);
        CommentContentRepository commentService = mock(CommentContentRepository.class);
        SocialLikeQueryApi likeQueryService = mock(SocialLikeQueryApi.class);
        TagContentRepository tagService = mock(TagContentRepository.class);
        BookmarkRepository bookmarkService = mock(BookmarkRepository.class);
        SubscriptionRepository subscriptionService = mock(SubscriptionRepository.class);
        PostContentBlockRepository blockRepository = mock(PostContentBlockRepository.class);
        PostMediaAssetRepository mediaAssetRepository = mock(PostMediaAssetRepository.class);
        PostDetailCache postDetailCache = mock(PostDetailCache.class);
        PostCounterApplicationService postCounterApplicationService = mock(PostCounterApplicationService.class);
        UUID postId = uuid(11);
        DiscussPost post = new DiscussPost();
        post.setId(postId);
        post.setUserId(uuid(8));
        post.setTitle("&lt;title&gt;");
        post.setCreateTime(new Date(1_000));
        post.setAggregateVersion(7L);
        CountDownLatch loadStarted = new CountDownLatch(1);
        CountDownLatch allowLoad = new CountDownLatch(1);

        when(postDetailCache.get(postId)).thenReturn(null);
        when(postService.getById(postId)).thenAnswer(invocation -> {
            loadStarted.countDown();
            assertThat(allowLoad.await(5, TimeUnit.SECONDS)).isTrue();
            return post;
        });
        when(blockRepository.listByPostId(postId)).thenReturn(List.of());
        when(tagService.getTagsByPostIds(List.of(postId))).thenReturn(Map.of(postId, List.of()));
        when(postCounterApplicationService.readForDetail(postId)).thenReturn(PostCounterSnapshot.empty());
        PostReadApplicationService service = service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache,
                postCounterApplicationService
        );
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<PostDetailResult> first = executor.submit(() -> service.getPostDetail(null, postId));
            assertThat(loadStarted.await(5, TimeUnit.SECONDS)).isTrue();
            Future<PostDetailResult> second = executor.submit(() -> service.getPostDetail(null, postId));
            verify(postDetailCache, timeout(2_000).times(2)).get(postId);
            allowLoad.countDown();

            assertThat(first.get(5, TimeUnit.SECONDS).id()).isEqualTo(postId);
            assertThat(second.get(5, TimeUnit.SECONDS).id()).isEqualTo(postId);
            verify(postService, times(1)).getById(postId);
            verify(postDetailCache, times(1)).put(eq(postId), any(PostDetailResult.class), eq(7L));
        } finally {
            allowLoad.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void prewarmDetailsShouldBatchReadsAndWriteEachDetailCache() {
        PostContentRepository postService = mock(PostContentRepository.class);
        CommentContentRepository commentService = mock(CommentContentRepository.class);
        SocialLikeQueryApi likeQueryService = mock(SocialLikeQueryApi.class);
        TagContentRepository tagService = mock(TagContentRepository.class);
        BookmarkRepository bookmarkService = mock(BookmarkRepository.class);
        SubscriptionRepository subscriptionService = mock(SubscriptionRepository.class);
        PostContentBlockRepository blockRepository = mock(PostContentBlockRepository.class);
        PostMediaAssetRepository mediaAssetRepository = mock(PostMediaAssetRepository.class);
        PostDetailCache postDetailCache = mock(PostDetailCache.class);
        UUID firstPostId = uuid(12);
        UUID secondPostId = uuid(13);
        DiscussPost first = new DiscussPost();
        first.setId(firstPostId);
        first.setUserId(uuid(8));
        first.setTitle("&lt;first&gt;");
        first.setAggregateVersion(7L);
        DiscussPost second = new DiscussPost();
        second.setId(secondPostId);
        second.setUserId(uuid(8));
        second.setTitle("&lt;second&gt;");
        second.setAggregateVersion(8L);

        when(postService.listPostsByIds(List.of(firstPostId, secondPostId))).thenReturn(List.of(first, second));
        when(blockRepository.listByPostIds(List.of(firstPostId, secondPostId))).thenReturn(Map.of());
        when(tagService.getTagsByPostIds(List.of(firstPostId, secondPostId))).thenReturn(Map.of());
        PostReadApplicationService service = service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache
        );

        int warmed = service.prewarmDetails(List.of(firstPostId, secondPostId));

        assertThat(warmed).isEqualTo(2);
        verify(postService).listPostsByIds(List.of(firstPostId, secondPostId));
        verify(postService, never()).getById(any());
        verify(postDetailCache).put(eq(firstPostId), any(PostDetailResult.class), eq(7L));
        verify(postDetailCache).put(eq(secondPostId), any(PostDetailResult.class), eq(8L));
    }

    @Test
    void detailShouldFailOpenToSourceWhenCacheReadFails() {
        PostContentRepository postService = mock(PostContentRepository.class);
        CommentContentRepository commentService = mock(CommentContentRepository.class);
        SocialLikeQueryApi likeQueryService = mock(SocialLikeQueryApi.class);
        TagContentRepository tagService = mock(TagContentRepository.class);
        BookmarkRepository bookmarkService = mock(BookmarkRepository.class);
        SubscriptionRepository subscriptionService = mock(SubscriptionRepository.class);
        PostContentBlockRepository blockRepository = mock(PostContentBlockRepository.class);
        PostMediaAssetRepository mediaAssetRepository = mock(PostMediaAssetRepository.class);
        PostDetailCache postDetailCache = mock(PostDetailCache.class);
        PostCounterApplicationService postCounterApplicationService = mock(PostCounterApplicationService.class);
        UUID currentUserId = uuid(7);
        UUID postId = uuid(120);
        UUID authorUserId = uuid(8);
        UUID categoryId = uuid(3);
        DiscussPost post = post(postId, authorUserId, categoryId);

        when(postDetailCache.get(postId)).thenThrow(new RuntimeException("redis read failed"));
        when(postService.getById(postId)).thenReturn(post);
        when(blockRepository.listByPostId(postId)).thenReturn(List.of(paragraphBlock(postId, "&lt;body&gt;")));
        when(tagService.getTagsByPostIds(List.of(postId))).thenReturn(Map.of(postId, List.of("java", "spring")));
        when(postCounterApplicationService.readForDetail(postId)).thenReturn(new PostCounterSnapshot(postId, 3L, 9L, 7L, 0L, 33.5));
        when(likeQueryService.isLiked(currentUserId, EntityTypes.POST, postId)).thenReturn(true);
        when(bookmarkService.hasBookmarked(currentUserId, postId)).thenReturn(true);
        PostReadApplicationService service = service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache,
                postCounterApplicationService
        );

        PostDetailResult result = service.getPostDetail(currentUserId, postId);

        assertThat(result.id()).isEqualTo(postId);
        assertThat(result.title()).isEqualTo("<title>");
        assertThat(result.blocks()).singleElement().satisfies(block -> assertThat(block.text()).isEqualTo("<body>"));
        assertThat(result.tags()).containsExactly("java", "spring");
        assertThat(result.likeCount()).isEqualTo(9L);
        assertThat(result.commentCount()).isEqualTo(7);
        assertThat(result.score()).isEqualTo(33.5);
        assertThat(result.liked()).isTrue();
        assertThat(result.bookmarked()).isTrue();
    }

    @Test
    void detailShouldIgnoreCacheWriteFailureOnMiss() {
        PostContentRepository postService = mock(PostContentRepository.class);
        CommentContentRepository commentService = mock(CommentContentRepository.class);
        SocialLikeQueryApi likeQueryService = mock(SocialLikeQueryApi.class);
        TagContentRepository tagService = mock(TagContentRepository.class);
        BookmarkRepository bookmarkService = mock(BookmarkRepository.class);
        SubscriptionRepository subscriptionService = mock(SubscriptionRepository.class);
        PostContentBlockRepository blockRepository = mock(PostContentBlockRepository.class);
        PostMediaAssetRepository mediaAssetRepository = mock(PostMediaAssetRepository.class);
        PostDetailCache postDetailCache = mock(PostDetailCache.class);
        PostCounterApplicationService postCounterApplicationService = mock(PostCounterApplicationService.class);
        UUID currentUserId = uuid(7);
        UUID postId = uuid(121);
        UUID authorUserId = uuid(8);
        UUID categoryId = uuid(3);
        DiscussPost post = post(postId, authorUserId, categoryId);

        when(postDetailCache.get(postId)).thenReturn(null);
        org.mockito.Mockito.doThrow(new RuntimeException("redis write failed"))
                .when(postDetailCache).put(eq(postId), any(PostDetailResult.class));
        when(postService.getById(postId)).thenReturn(post);
        when(blockRepository.listByPostId(postId)).thenReturn(List.of(paragraphBlock(postId, "&lt;body&gt;")));
        when(tagService.getTagsByPostIds(List.of(postId))).thenReturn(Map.of(postId, List.of("java", "spring")));
        when(postCounterApplicationService.readForDetail(postId)).thenReturn(new PostCounterSnapshot(postId, 3L, 9L, 7L, 0L, 33.5));
        when(likeQueryService.isLiked(currentUserId, EntityTypes.POST, postId)).thenReturn(true);
        when(bookmarkService.hasBookmarked(currentUserId, postId)).thenReturn(true);
        PostReadApplicationService service = service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache,
                postCounterApplicationService
        );

        PostDetailResult result = service.getPostDetail(currentUserId, postId);

        assertThat(result.id()).isEqualTo(postId);
        assertThat(result.title()).isEqualTo("<title>");
        assertThat(result.blocks()).singleElement().satisfies(block -> assertThat(block.text()).isEqualTo("<body>"));
        assertThat(result.tags()).containsExactly("java", "spring");
        assertThat(result.likeCount()).isEqualTo(9L);
        assertThat(result.commentCount()).isEqualTo(7);
        assertThat(result.score()).isEqualTo(33.5);
        assertThat(result.liked()).isTrue();
        assertThat(result.bookmarked()).isTrue();
    }

    @Test
    void listPostsByUserShouldAssembleRecentSummaries() {
        PostContentRepository postService = mock(PostContentRepository.class);
        CommentContentRepository commentService = mock(CommentContentRepository.class);
        SocialLikeQueryApi likeQueryService = mock(SocialLikeQueryApi.class);
        TagContentRepository tagService = mock(TagContentRepository.class);
        BookmarkRepository bookmarkService = mock(BookmarkRepository.class);
        SubscriptionRepository subscriptionService = mock(SubscriptionRepository.class);
        PostContentBlockRepository blockRepository = mock(PostContentBlockRepository.class);
        PostMediaAssetRepository mediaAssetRepository = mock(PostMediaAssetRepository.class);
        PostDetailCache postDetailCache = mock(PostDetailCache.class);
        UUID userId = uuid(7);
        UUID firstPostId = uuid(21);
        UUID secondPostId = uuid(22);
        UUID lastReplyUserId = uuid(11);

        DiscussPost first = new DiscussPost();
        first.setId(firstPostId);
        first.setUserId(userId);
        first.setTitle("&lt;first&gt;");
        first.setCommentCount(5);

        DiscussPost second = new DiscussPost();
        second.setId(secondPostId);
        second.setUserId(userId);
        second.setTitle("&lt;second&gt;");
        second.setCommentCount(1);

        Comment lastActivity = aComment()
                .userId(lastReplyUserId)
                .createTime(new Date(3_000))
                .content("&lt;newest&gt;")
                .build();

        when(postService.listPostsByUser(userId, 0, 3)).thenReturn(List.of(first, second));
        when(commentService.getLatestPostActivitiesByPostIds(List.of(firstPostId, secondPostId))).thenReturn(Map.of(firstPostId, lastActivity));
        when(tagService.getTagsByPostIds(List.of(firstPostId, secondPostId))).thenReturn(Map.of(firstPostId, List.of("java"), secondPostId, List.of("spring")));

        PostReadApplicationService service = service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache
        );

        List<PostSummaryView> items = service.listPostsByUser(userId, 0, 3);

        assertThat(items).hasSize(2);
        assertThat(items.get(0).userId()).isEqualTo(userId);
        assertThat(items.get(0).title()).isEqualTo("<first>");
        assertThat(items.get(0).tags()).containsExactly("java");
        assertThat(items.get(0).lastReplyUserId()).isEqualTo(lastReplyUserId);
        assertThat(items.get(0).lastReplyPreview()).isEqualTo("<newest>");
        assertThat(items.get(1).tags()).containsExactly("spring");
    }

    @Test
    void listRecentCommentsByUserShouldResolveDirectCommentsAndReplies() {
        PostContentRepository postService = mock(PostContentRepository.class);
        CommentContentRepository commentService = mock(CommentContentRepository.class);
        SocialLikeQueryApi likeQueryService = mock(SocialLikeQueryApi.class);
        TagContentRepository tagService = mock(TagContentRepository.class);
        BookmarkRepository bookmarkService = mock(BookmarkRepository.class);
        SubscriptionRepository subscriptionService = mock(SubscriptionRepository.class);
        PostContentBlockRepository blockRepository = mock(PostContentBlockRepository.class);
        PostMediaAssetRepository mediaAssetRepository = mock(PostMediaAssetRepository.class);
        PostDetailCache postDetailCache = mock(PostDetailCache.class);
        UUID userId = uuid(7);
        UUID directCommentId = uuid(31);
        UUID replyCommentId = uuid(32);
        UUID parentCommentId = uuid(88);
        UUID firstPostId = uuid(201);
        UUID secondPostId = uuid(202);

        Comment direct = aComment()
                .id(directCommentId)
                .postId(firstPostId)
                .userId(userId)
                .content("&lt;direct&gt;")
                .createTime(new Date(2_000))
                .build();

        Comment reply = aComment()
                .id(replyCommentId)
                .postId(secondPostId)
                .rootCommentId(parentCommentId)
                .parentCommentId(parentCommentId)
                .userId(userId)
                .content("&lt;reply&gt;")
                .createTime(new Date(3_000))
                .build();

        DiscussPost firstPost = new DiscussPost();
        firstPost.setId(firstPostId);
        firstPost.setTitle("&lt;first&gt;");

        DiscussPost secondPost = new DiscussPost();
        secondPost.setId(secondPostId);
        secondPost.setTitle("&lt;second&gt;");

        when(commentService.listRecentCommentsByUser(userId, 0, 3)).thenReturn(List.of(reply, direct));
        when(postService.listPostsByIds(List.of(secondPostId, firstPostId)))
                .thenReturn(List.of(secondPost, firstPost));

        PostReadApplicationService service = service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache
        );

        List<RecentUserCommentView> items = service.listRecentCommentsByUser(userId, 0, 3);

        assertThat(items).hasSize(2);
        assertThat(items.get(0).postId()).isEqualTo(secondPostId);
        assertThat(items.get(0).postTitle()).isEqualTo("<second>");
        assertThat(items.get(0).content()).isEqualTo("<reply>");
        assertThat(items.get(1).postId()).isEqualTo(firstPostId);
        assertThat(items.get(1).postTitle()).isEqualTo("<first>");
        verify(postService).listPostsByIds(List.of(secondPostId, firstPostId));
        verify(postService, never()).getById(any());
    }

    @Test
    void listRecentCommentsByUserShouldSkipCommentsMissingPostReferenceInsteadOfFailingWholeFeed() {
        PostContentRepository postService = mock(PostContentRepository.class);
        CommentContentRepository commentService = mock(CommentContentRepository.class);
        SocialLikeQueryApi likeQueryService = mock(SocialLikeQueryApi.class);
        TagContentRepository tagService = mock(TagContentRepository.class);
        BookmarkRepository bookmarkService = mock(BookmarkRepository.class);
        SubscriptionRepository subscriptionService = mock(SubscriptionRepository.class);
        PostContentBlockRepository blockRepository = mock(PostContentBlockRepository.class);
        PostMediaAssetRepository mediaAssetRepository = mock(PostMediaAssetRepository.class);
        PostDetailCache postDetailCache = mock(PostDetailCache.class);
        UUID userId = uuid(7);
        UUID brokenReplyId = uuid(41);
        UUID directCommentId = uuid(42);
        UUID postId = uuid(201);

        Comment brokenReply = mock(Comment.class);
        when(brokenReply.getId()).thenReturn(brokenReplyId);
        when(brokenReply.getUserId()).thenReturn(userId);
        when(brokenReply.getContent()).thenReturn("&lt;reply&gt;");
        when(brokenReply.getCreateTime()).thenReturn(new Date(3_000));

        Comment direct = aComment()
                .id(directCommentId)
                .postId(postId)
                .userId(userId)
                .content("&lt;direct&gt;")
                .createTime(new Date(2_000))
                .build();

        DiscussPost firstPost = new DiscussPost();
        firstPost.setId(postId);
        firstPost.setTitle("&lt;first&gt;");

        when(commentService.listRecentCommentsByUser(userId, 0, 3)).thenReturn(List.of(brokenReply, direct));
        when(postService.listPostsByIds(List.of(postId))).thenReturn(List.of(firstPost));

        PostReadApplicationService service = service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache
        );

        List<RecentUserCommentView> items = service.listRecentCommentsByUser(userId, 0, 3);

        assertThat(items).hasSize(1);
        assertThat(items.get(0).id()).isEqualTo(directCommentId);
        assertThat(items.get(0).postId()).isEqualTo(postId);
        verify(postService).listPostsByIds(List.of(postId));
        verify(postService, never()).getById(any());
    }

    @Test
    void listPostsByIdsShouldPreserveRequestedOrderWithoutHttpDtoProjection() {
        PostContentRepository postService = mock(PostContentRepository.class);
        CommentContentRepository commentService = mock(CommentContentRepository.class);
        SocialLikeQueryApi likeQueryService = mock(SocialLikeQueryApi.class);
        TagContentRepository tagService = mock(TagContentRepository.class);
        BookmarkRepository bookmarkService = mock(BookmarkRepository.class);
        SubscriptionRepository subscriptionService = mock(SubscriptionRepository.class);
        PostContentBlockRepository blockRepository = mock(PostContentBlockRepository.class);
        PostMediaAssetRepository mediaAssetRepository = mock(PostMediaAssetRepository.class);
        PostDetailCache postDetailCache = mock(PostDetailCache.class);
        UUID firstPostId = uuid(12);
        UUID secondPostId = uuid(9);
        UUID firstAuthorId = uuid(2);
        UUID secondAuthorId = uuid(3);
        UUID lastReplyUserId = uuid(5);
        List<UUID> requestedPostIds = List.of(firstPostId, secondPostId);

        DiscussPost first = new DiscussPost();
        first.setId(firstPostId);
        first.setUserId(firstAuthorId);
        first.setTitle("&lt;first&gt;");
        first.setCommentCount(4);

        DiscussPost second = new DiscussPost();
        second.setId(secondPostId);
        second.setUserId(secondAuthorId);
        second.setTitle("&lt;second&gt;");
        second.setCommentCount(2);

        Comment lastActivity = aComment()
                .userId(lastReplyUserId)
                .createTime(new Date(3_000))
                .content("&lt;newest&gt;")
                .build();

        when(postService.listPostsByIds(requestedPostIds)).thenReturn(List.of(first, second));
        when(commentService.getLatestPostActivitiesByPostIds(requestedPostIds)).thenReturn(Map.of(firstPostId, lastActivity));
        when(tagService.getTagsByPostIds(requestedPostIds)).thenReturn(Map.of(firstPostId, List.of("java"), secondPostId, List.of("spring")));

        PostReadApplicationService service = service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache
        );

        List<PostSummaryResult> items = service.listPostsByIds(requestedPostIds);

        assertThat(items).hasSize(2);
        assertThat(items).extracting(PostSummaryResult::id).containsExactly(firstPostId, secondPostId);
        assertThat(items.get(0).userId()).isEqualTo(firstAuthorId);
        assertThat(items.get(0).lastReplyUserId()).isEqualTo(lastReplyUserId);
        assertThat(items.get(1).userId()).isEqualTo(secondAuthorId);
    }

    @Test
    void listPostsByIdsShouldRejectOversizedBatchAtApplicationBoundary() {
        PostContentRepository postService = mock(PostContentRepository.class);
        CommentContentRepository commentService = mock(CommentContentRepository.class);
        SocialLikeQueryApi likeQueryService = mock(SocialLikeQueryApi.class);
        TagContentRepository tagService = mock(TagContentRepository.class);
        BookmarkRepository bookmarkService = mock(BookmarkRepository.class);
        SubscriptionRepository subscriptionService = mock(SubscriptionRepository.class);
        PostContentBlockRepository blockRepository = mock(PostContentBlockRepository.class);
        PostMediaAssetRepository mediaAssetRepository = mock(PostMediaAssetRepository.class);
        PostDetailCache postDetailCache = mock(PostDetailCache.class);
        PostReadApplicationService service = service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache
        );
        List<UUID> oversized = java.util.stream.IntStream.rangeClosed(1, 201)
                .mapToObj(com.nowcoder.community.support.TestUuids::uuid)
                .toList();

        assertThatThrownBy(() -> service.listPostsByIds(oversized))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("postIds cannot exceed 200");
        verifyNoInteractions(postService);
    }

    private static ContentTextCodec textCodec() {
        return new SpringHtmlContentTextCodec();
    }

    private static PostReadApplicationService service(
            PostContentRepository postService,
            CommentContentRepository commentService,
            SocialLikeQueryApi likeQueryService,
            TagContentRepository tagService,
            BookmarkRepository bookmarkService,
            SubscriptionRepository subscriptionService,
            PostContentBlockRepository blockRepository,
            PostMediaAssetRepository mediaAssetRepository,
            PostDetailCache postDetailCache
    ) {
        PostCounterApplicationService postCounterApplicationService = mock(PostCounterApplicationService.class);
        when(postCounterApplicationService.readForDetail(any())).thenReturn(PostCounterSnapshot.empty());
        return service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache,
                postCounterApplicationService
        );
    }

    private static PostReadApplicationService service(
            PostContentRepository postService,
            CommentContentRepository commentService,
            SocialLikeQueryApi likeQueryService,
            TagContentRepository tagService,
            BookmarkRepository bookmarkService,
            SubscriptionRepository subscriptionService,
            PostContentBlockRepository blockRepository,
            PostMediaAssetRepository mediaAssetRepository,
            PostDetailCache postDetailCache,
            PostCounterApplicationService postCounterApplicationService
    ) {
        return service(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache,
                postCounterApplicationService,
                loaderSingleFlight()
        );
    }

    private static PostReadApplicationService service(
            PostContentRepository postService,
            CommentContentRepository commentService,
            SocialLikeQueryApi likeQueryService,
            TagContentRepository tagService,
            BookmarkRepository bookmarkService,
            SubscriptionRepository subscriptionService,
            PostContentBlockRepository blockRepository,
            PostMediaAssetRepository mediaAssetRepository,
            PostDetailCache postDetailCache,
            PostCounterApplicationService postCounterApplicationService,
            HotPathSingleFlight hotPathSingleFlight
    ) {
        return new PostReadApplicationService(
                postService,
                commentService,
                likeQueryService,
                tagService,
                bookmarkService,
                subscriptionService,
                postCounterApplicationService,
                blockRepository,
                mediaAssetRepository,
                postDetailCache,
                new PostContentBlockTextProjector(),
                textCodec(),
                new PostFeedSummaryLoader(
                        postService,
                        commentService,
                        tagService,
                        blockRepository,
                        mock(PostSummaryCache.class),
                        new PostContentBlockTextProjector(),
                        new PostSummaryAssembler(textCodec())
                ),
                new PostDetailAssembler(textCodec()),
                new RecentUserCommentAssembler(textCodec()),
                new PostReadTransactionOperations(
                        postService,
                        commentService,
                        tagService,
                        blockRepository,
                        mediaAssetRepository
                ),
                new ContentHotPathProperties(),
                hotPathSingleFlight
        );
    }

    private static PostContentBlock paragraphBlock(UUID postId, String text) {
        return new PostContentBlock(uuid(501), postId, 0, "paragraph", text, null, "", "", "", null);
    }

    private static DiscussPost post(UUID postId, UUID authorUserId, UUID categoryId) {
        DiscussPost post = new DiscussPost();
        post.setId(postId);
        post.setUserId(authorUserId);
        post.setTitle("&lt;title&gt;");
        post.setType(1);
        post.setStatus(0);
        post.setCreateTime(new Date(1_000));
        post.setUpdateTime(new Date(2_000));
        post.setEditCount(2);
        post.setCommentCount(5);
        post.setScore(12.5);
        post.setCategoryId(categoryId);
        return post;
    }

    private static HotPathSingleFlight loaderSingleFlight() {
        return new HotPathSingleFlight() {
            @Override
            public <T> T execute(String scope, String key, java.time.Duration ttl, java.util.function.Supplier<T> loader, java.util.function.Supplier<T> fallbackWhenBusy) {
                return loader.get();
            }
        };
    }

    private static PostDetailResult detail(UUID postId) {
        return new PostDetailResult(
                postId,
                uuid(2),
                "<title>",
                List.of(),
                0,
                0,
                new Date(1_000),
                new Date(2_000),
                0,
                0,
                0.0,
                uuid(3),
                List.of(),
                0L,
                false,
                false
        );
    }
}
