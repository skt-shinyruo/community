package com.nowcoder.community.im.realtime.fanout;

import com.nowcoder.community.common.kafka.trace.TraceKafkaHeaders;
import com.nowcoder.community.im.common.command.RoomFanoutCommand;
import com.nowcoder.community.im.realtime.session.ImSessionProperties;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

@Component
public class KafkaRoomFanoutDispatcher implements RoomFanoutDispatcher {

    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final RealtimeWorkerDirectory workerDirectory;
    private final RoomFanoutProperties properties;
    private final String localWorkerId;

    public KafkaRoomFanoutDispatcher(
            KafkaTemplate<String, Object> kafkaTemplate,
            RealtimeWorkerDirectory workerDirectory,
            RoomFanoutProperties properties,
            ImSessionProperties sessionProperties
    ) {
        this.kafkaTemplate = kafkaTemplate;
        this.workerDirectory = workerDirectory;
        this.properties = properties;
        this.localWorkerId = normalize(sessionProperties == null ? null : sessionProperties.getWorkerId());
    }

    @Override
    public CompletableFuture<Void> dispatch(RoomFanoutCommand command) {
        if (command == null || !StringUtils.hasText(command.targetWorkerId())) {
            return CompletableFuture.completedFuture(null);
        }
        int partition = targetPartition(command.targetWorkerId());
        ProducerRecord<String, Object> record = new ProducerRecord<>(
                properties.normalizedRoutedCommandTopic(),
                partition,
                command.targetWorkerId().trim(),
                command
        );
        TraceKafkaHeaders.inject(record.headers());
        return kafkaTemplate.send(record)
                .thenApply(ignored -> (Void) null)
                .orTimeout(properties.normalizedPublishTimeout().toMillis(), TimeUnit.MILLISECONDS)
                .<Void>handle((ignored, failure) -> {
                    if (failure == null) {
                        return null;
                    }
                    Throwable cause = unwrap(failure);
                    if (cause instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    throw new IllegalStateException("Failed to publish room fanout command", cause);
                });
    }

    private static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private int targetPartition(String targetWorkerId) {
        String normalizedTarget = normalize(targetWorkerId);
        if (normalizedTarget.equals(localWorkerId)) {
            return properties.normalizedWorkerInboxSlot();
        }
        RealtimeWorkerEndpoint endpoint = workerDirectory.find(normalizedTarget)
                .orElseThrow(() -> new IllegalStateException("Realtime worker not found: " + normalizedTarget));
        return endpoint.roomFanoutInboxSlot();
    }

    private static String normalize(String value) {
        return StringUtils.hasText(value) ? value.trim() : "";
    }
}
