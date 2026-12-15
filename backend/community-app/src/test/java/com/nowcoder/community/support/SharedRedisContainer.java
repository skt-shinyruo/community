package com.nowcoder.community.support;

import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.UUID;

/**
 * One shared Redis image for the community-app test JVM. Each template gets a
 * unique key prefix so tests can run against the same server without flushing.
 */
public final class SharedRedisContainer {

    private static final int REDIS_PORT = 6379;
    private static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(REDIS_PORT)
            .withReuse(true);

    static {
        REDIS.start();
    }

    private SharedRedisContainer() {
    }

    public static LettuceConnectionFactory connectionFactory() {
        LettuceConnectionFactory factory = new LettuceConnectionFactory(
                REDIS.getHost(),
                REDIS.getMappedPort(REDIS_PORT)
        );
        factory.afterPropertiesSet();
        return factory;
    }

    public static StringRedisTemplate template(LettuceConnectionFactory connectionFactory, Class<?> owner) {
        String prefix = "test:" + owner.getSimpleName() + ":"
                + UUID.randomUUID().toString().replace("-", "") + ":";
        StringRedisTemplate template = new StringRedisTemplate(connectionFactory);
        template.setKeySerializer(new PrefixedStringRedisSerializer(prefix));
        template.afterPropertiesSet();
        return template;
    }
}
