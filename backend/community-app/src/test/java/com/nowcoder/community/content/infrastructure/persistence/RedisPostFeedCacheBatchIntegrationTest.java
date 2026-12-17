package com.nowcoder.community.content.infrastructure.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nowcoder.community.common.json.JacksonJsonCodec;
import com.nowcoder.community.content.application.FeedCursorCodec;
import com.nowcoder.community.content.application.PostFeedCache;
import com.nowcoder.community.content.domain.repository.CategoryContentRepository;
import com.nowcoder.community.support.SharedRedisContainer;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Clock;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class RedisPostFeedCacheBatchIntegrationTest {

    @Test
    void batchUpsertShouldWriteGlobalAndBoardProjectionsThroughPipeline() {
        LettuceConnectionFactory connectionFactory = SharedRedisContainer.connectionFactory();
        StringRedisTemplate redisTemplate = SharedRedisContainer.template(
                connectionFactory,
                RedisPostFeedCacheBatchIntegrationTest.class
        );
        try {
            RedisPostFeedCache cache = new RedisPostFeedCache(
                    redisTemplate,
                    new FeedCursorCodec(new JacksonJsonCodec(new ObjectMapper())),
                    mock(CategoryContentRepository.class),
                    Clock.systemUTC()
            );
            UUID firstPostId = UUID.randomUUID();
            UUID secondPostId = UUID.randomUUID();
            UUID boardId = UUID.randomUUID();
            PostFeedCache.HotProjectionEntry first = entry(firstPostId, 90.0);
            PostFeedCache.HotProjectionEntry second = entry(secondPostId, 80.0);
            List<PostFeedCache.HotProjectionUpdate> updates = List.of(
                    new PostFeedCache.HotProjectionUpdate(first, 7L, 3L),
                    new PostFeedCache.HotProjectionUpdate(second, 7L, 3L)
            );

            cache.upsertGlobalHotBatch(updates, "hot-v2");
            cache.upsertBoardHotBatch(boardId, updates, "hot-v2");

            assertThat(cache.readGlobalHotProjection("", 10).entries())
                    .containsExactlyInAnyOrder(first, second);
            assertThat(cache.readBoardHotProjection(boardId, "", 10).entries())
                    .containsExactlyInAnyOrder(first, second);
        } finally {
            connectionFactory.destroy();
        }
    }

    private static PostFeedCache.HotProjectionEntry entry(UUID postId, double score) {
        return new PostFeedCache.HotProjectionEntry(postId, 0, score, new Date(1_000L));
    }
}
