package com.nowcoder.community.content.infrastructure.persistence;

import com.nowcoder.community.support.SharedRedisContainer;
import com.nowcoder.community.content.domain.model.PostCounterSnapshot;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RedisPostCounterCacheIntegrationTest {

    @Test
    void corruptViewBaselineShouldPreservePendingDeltaAcrossReinitialization() {
        LettuceConnectionFactory connectionFactory = connectionFactory();
        StringRedisTemplate redis = redisTemplate(connectionFactory);
        RedisPostCounterCache cache = newCache(redis, 86_400L);
        UUID postId = UUID.randomUUID();
        String key = counterKey(postId);
        try {
            redis.opsForHash().putAll(key, Map.of(
                    "initialized", "1",
                    "baseViewCount", "corrupt",
                    "baseLikeCount", "2",
                    "baseCommentCount", "3",
                    "baseBookmarkCount", "4",
                    "baseScore", "8.5",
                    "baseRevision", "12",
                    "deltaViewCount", "5"
            ));

            assertThat(cache.get(postId).viewCount()).isZero();
            assertThat(cache.isInitialized(postId)).isFalse();
            assertThat(redis.opsForHash().get(key, "recoveryViewDelta")).isEqualTo("5");

            PostCounterSnapshot recoveredBaseline = new PostCounterSnapshot(
                    postId,
                    100L,
                    2L,
                    3L,
                    4L,
                    8.5,
                    12L
            );
            cache.initializeIfAbsent(recoveredBaseline);

            assertThat(cache.get(postId).viewCount()).isEqualTo(105L);
            assertThat(cache.recordView(postId, "viewer:new", Instant.EPOCH, recoveredBaseline)).isTrue();
            assertThat(cache.get(postId).viewCount()).isEqualTo(106L);
            assertThat(redis.opsForHash().hasKey(key, "recoveryViewDelta")).isFalse();
        } finally {
            connectionFactory.destroy();
        }
    }

    @Test
    void corruptInitializationMarkerShouldPreserveBaseAndPendingDelta() {
        LettuceConnectionFactory connectionFactory = connectionFactory();
        StringRedisTemplate redis = redisTemplate(connectionFactory);
        RedisPostCounterCache cache = newCache(redis, 86_400L);
        UUID postId = UUID.randomUUID();
        String key = counterKey(postId);
        try {
            redis.opsForHash().putAll(key, Map.of(
                    "initialized", "corrupt",
                    "baseViewCount", "10",
                    "baseLikeCount", "2",
                    "baseCommentCount", "3",
                    "baseBookmarkCount", "4",
                    "baseScore", "8.5",
                    "baseRevision", "12",
                    "deltaViewCount", "3"
            ));

            assertThat(cache.get(postId).viewCount()).isEqualTo(10L);
            assertThat(cache.isInitialized(postId)).isFalse();

            cache.initializeIfAbsent(new PostCounterSnapshot(postId, 10L, 2L, 3L, 4L, 8.5, 12L));

            assertThat(cache.isInitialized(postId)).isTrue();
            assertThat(cache.get(postId).viewCount()).isEqualTo(13L);
            assertThat(redis.opsForHash().hasKey(key, "recoveryViewDelta")).isFalse();
        } finally {
            connectionFactory.destroy();
        }
    }

    private static LettuceConnectionFactory connectionFactory() {
        return SharedRedisContainer.connectionFactory();
    }

    private static StringRedisTemplate redisTemplate(LettuceConnectionFactory connectionFactory) {
        return SharedRedisContainer.template(connectionFactory, RedisPostCounterCacheIntegrationTest.class);
    }

    private static RedisPostCounterCache newCache(
            StringRedisTemplate redisTemplate,
            long viewerWindowSeconds
    ) {
        return new RedisPostCounterCache(
                redisTemplate,
                viewerWindowSeconds,
                java.time.Clock.systemUTC()
        );
    }

    private static String counterKey(UUID postId) {
        int shard = Math.floorMod(postId.hashCode(), 32);
        String value = Integer.toHexString(shard);
        String tag = "{post-counter-" + (value.length() == 1 ? "0" + value : value) + "}";
        return "post:counter:v2:" + tag + ":" + postId;
    }
}
