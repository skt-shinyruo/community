package com.nowcoder.community.support;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;

/**
 * One shared Elasticsearch image for the community-app test JVM, pinned to the
 * Java client version resolved by Maven.
 */
public final class SharedElasticsearchContainer {

    private static final String CLIENT_VERSION = Objects.requireNonNull(
            System.getProperty("elasticsearch.client.version"),
            "Maven Surefire must provide elasticsearch.client.version"
    );

    private static final int ELASTICSEARCH_PORT = 9200;
    private static final GenericContainer<?> ELASTICSEARCH = new GenericContainer<>(
            DockerImageName.parse("docker.elastic.co/elasticsearch/elasticsearch:" + CLIENT_VERSION)
    )
            .withEnv("discovery.type", "single-node")
            .withEnv("xpack.security.enabled", "false")
            .withEnv("ES_JAVA_OPTS", "-Xms256m -Xmx256m")
            .withExposedPorts(ELASTICSEARCH_PORT)
            .waitingFor(Wait.forHttp("/_cluster/health").forStatusCode(200))
            .withStartupTimeout(Duration.ofMinutes(2))
            .withReuse(true);

    static {
        ELASTICSEARCH.start();
    }

    private SharedElasticsearchContainer() {
    }

    public static URI endpoint() {
        return URI.create("http://" + ELASTICSEARCH.getHost() + ":" + ELASTICSEARCH.getMappedPort(ELASTICSEARCH_PORT));
    }
}
