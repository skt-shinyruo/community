package com.nowcoder.community.content.infrastructure.persistence;

import com.nowcoder.community.common.json.JacksonJsonCodec;
import com.nowcoder.community.common.json.JsonCodecException;
import com.nowcoder.community.content.application.CacheTtlPolicy;
import com.nowcoder.community.content.application.ContentHotPathProperties;
import com.nowcoder.community.content.application.result.PostSummaryResult;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.nowcoder.community.support.TestUuids.uuid;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RedisPostSummaryCacheTest {

    @Test
    void putAllShouldUseJitteredTtlPerSummaryKey() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        JacksonJsonCodec jsonCodec = mock(JacksonJsonCodec.class);
        CacheTtlPolicy ttlPolicy = mock(CacheTtlPolicy.class);
        ContentHotPathProperties properties = new ContentHotPathProperties();
        UUID postId = uuid(1);
        PostSummaryResult summary = summary(postId);
        String key = "post:summary:" + postId;

        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(jsonCodec.toJson(summary)).thenReturn("{\"id\":\"" + postId + "\"}");
        when(ttlPolicy.jitteredTtl(key, properties.getCache().summaryTtl())).thenReturn(Duration.ofSeconds(321));

        RedisOperations<String, String> operations = mockPipelinedOperations(redisTemplate);
        RedisPostSummaryCache cache = new RedisPostSummaryCache(redisTemplate, jsonCodec, ttlPolicy, properties);

        cache.putAll(List.of(summary));

        verify(operations).execute(
                any(RedisScript.class),
                eq(List.of(
                        key,
                        "post:summary:terminal:{" + key + "}",
                        "post:summary:version:{" + key + "}",
                        "post:summary:score-version:{" + key + "}"
                )),
                eq("{\"id\":\"" + postId + "\"}"),
                eq("321000"),
                eq("0"),
                eq("0"),
                eq("604800")
        );
    }

    @Test
    void versionedEvictShouldAdvanceAggregateAndScoreVersionTogether() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        JacksonJsonCodec jsonCodec = mock(JacksonJsonCodec.class);
        UUID postId = uuid(10);
        String key = "post:summary:" + postId;
        RedisOperations<String, String> operations = mockPipelinedOperations(redisTemplate);
        RedisPostSummaryCache cache = new RedisPostSummaryCache(redisTemplate, jsonCodec);

        cache.evictAll(List.of(postId), 7L, 3L);

        verify(operations).execute(
                any(RedisScript.class),
                eq(List.of(
                        key,
                        "post:summary:version:{" + key + "}",
                        "post:summary:score-version:{" + key + "}"
                )),
                eq("7"),
                eq("3"),
                eq("604800")
        );
    }

    @Test
    void terminalEvictShouldWriteBoundedFenceAndDeleteOnePostAtomically() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        JacksonJsonCodec jsonCodec = mock(JacksonJsonCodec.class);
        UUID postId = uuid(11);
        String key = "post:summary:" + postId;
        when(redisTemplate.execute(any(RedisScript.class), any(List.class), any(Object[].class))).thenReturn(1L);
        RedisPostSummaryCache cache = new RedisPostSummaryCache(redisTemplate, jsonCodec);

        cache.terminalEvict(postId);

        verify(redisTemplate).execute(
                any(RedisScript.class),
                eq(List.of(
                        key,
                        "post:summary:terminal:{" + key + "}",
                        "post:summary:version:{" + key + "}",
                        "post:summary:score-version:{" + key + "}"
                )),
                eq("604800"),
                eq("0"),
                eq("0")
        );
    }

    @Test
    void terminalEvictShouldFailWhenLuaDoesNotConfirmFencePersistence() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        JacksonJsonCodec jsonCodec = mock(JacksonJsonCodec.class);
        UUID postId = uuid(13);
        when(redisTemplate.execute(any(RedisScript.class), any(List.class), any(Object[].class))).thenReturn(0L);
        RedisPostSummaryCache cache = new RedisPostSummaryCache(redisTemplate, jsonCodec);

        assertThatThrownBy(() -> cache.terminalEvict(postId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("post summary terminal fence was not persisted")
                .hasMessageContaining(postId.toString());
    }

    @Test
    void ordinaryEvictShouldNotWriteTerminalFence() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        JacksonJsonCodec jsonCodec = mock(JacksonJsonCodec.class);
        UUID postId = uuid(12);
        RedisPostSummaryCache cache = new RedisPostSummaryCache(redisTemplate, jsonCodec);

        cache.evictAll(List.of(postId));

        verify(redisTemplate).delete(eq(java.util.Set.of("post:summary:" + postId)));
        verify(redisTemplate, never()).execute(any(RedisScript.class), any(List.class), any(Object[].class));
    }

    @Test
    void getAllShouldDropMalformedJsonAndDeletePoisonKeys() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        JacksonJsonCodec jsonCodec = mock(JacksonJsonCodec.class);
        UUID postId = uuid(1);
        PostSummaryResult summary = summary(postId);

        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.multiGet(List.of("post:summary:" + postId))).thenReturn(List.of("{bad"));
        when(jsonCodec.fromJson("{bad", PostSummaryResult.class))
                .thenThrow(new JsonCodecException("boom", new RuntimeException("boom")));

        RedisPostSummaryCache cache = new RedisPostSummaryCache(redisTemplate, jsonCodec);

        Map<UUID, PostSummaryResult> result = cache.getAll(List.of(postId));

        assertThat(result).isEmpty();
        verify(redisTemplate).delete(eq(java.util.Set.of("post:summary:" + postId)));
    }

    @Test
    void getAllShouldReturnEmptyWhenMalformedJsonCleanupFails() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        JacksonJsonCodec jsonCodec = mock(JacksonJsonCodec.class);
        UUID postId = uuid(1);

        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.multiGet(List.of("post:summary:" + postId))).thenReturn(List.of("{bad"));
        when(jsonCodec.fromJson("{bad", PostSummaryResult.class))
                .thenThrow(new JsonCodecException("boom", new RuntimeException("boom")));
        doThrow(new RuntimeException("redis unavailable")).when(redisTemplate).delete(any(java.util.Collection.class));

        RedisPostSummaryCache cache = new RedisPostSummaryCache(redisTemplate, jsonCodec);

        assertThat(cache.getAll(List.of(postId))).isEmpty();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static RedisOperations<String, String> mockPipelinedOperations(StringRedisTemplate redisTemplate) {
        RedisOperations<String, String> operations = mock(RedisOperations.class);
        when(redisTemplate.executePipelined(any(SessionCallback.class))).thenAnswer(invocation -> {
            SessionCallback callback = invocation.getArgument(0);
            callback.execute(operations);
            return List.of();
        });
        return operations;
    }

    private static PostSummaryResult summary(UUID postId) {
        return new PostSummaryResult(
                postId,
                uuid(2),
                "<title>",
                "<preview>",
                0,
                0,
                new Date(1_000),
                0,
                0.0,
                uuid(3),
                List.of(),
                null,
                null,
                null,
                ""
        );
    }
}
