package com.nowcoder.community.search.infrastructure.persistence;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.HealthStatus;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import co.elastic.clients.transport.rest5_client.Rest5ClientTransport;
import co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import com.nowcoder.community.support.SharedElasticsearchContainer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;

class ElasticsearchStackCompatibilityTest {

    @Test
    void resolvedJavaClientShouldCallTheMatchingElasticsearchServer() throws IOException {
        URI endpoint = SharedElasticsearchContainer.endpoint();
        try (Rest5Client restClient = Rest5Client.builder(endpoint).build();
             Rest5ClientTransport transport = new Rest5ClientTransport(restClient, new JacksonJsonpMapper())) {
            ElasticsearchClient client = new ElasticsearchClient(transport);

            HealthStatus status = client.cluster().health().status();

            assertThat(status).isIn(HealthStatus.Green, HealthStatus.Yellow);
        }
    }
}
