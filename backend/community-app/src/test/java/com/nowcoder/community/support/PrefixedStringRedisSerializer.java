package com.nowcoder.community.support;

import org.springframework.data.redis.serializer.RedisSerializer;

import java.nio.charset.StandardCharsets;

final class PrefixedStringRedisSerializer implements RedisSerializer<String> {

    private final String prefix;

    PrefixedStringRedisSerializer(String prefix) {
        this.prefix = prefix;
    }

    @Override
    public byte[] serialize(String value) {
        if (value == null) {
            return null;
        }
        return (prefix + value).getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public String deserialize(byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        String value = new String(bytes, StandardCharsets.UTF_8);
        return value.startsWith(prefix) ? value.substring(prefix.length()) : value;
    }
}
