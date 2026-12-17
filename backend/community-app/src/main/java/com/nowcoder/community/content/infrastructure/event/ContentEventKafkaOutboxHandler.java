package com.nowcoder.community.content.infrastructure.event;

import com.nowcoder.community.common.outbox.OutboxEvent;
import com.nowcoder.community.common.outbox.OutboxHandler;
import com.nowcoder.community.content.application.ContentEventDispatchApplicationService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;

@Component
public class ContentEventKafkaOutboxHandler implements OutboxHandler {

    private final ContentEventDispatchApplicationService applicationService;
    private final String outboxTopic;

    public ContentEventKafkaOutboxHandler(
            ContentEventDispatchApplicationService applicationService,
            @Value("${content.events.outbox-topic:eventbus.content}") String outboxTopic
    ) {
        this.applicationService = applicationService;
        this.outboxTopic = outboxTopic;
    }

    @Override
    public String topic() {
        return outboxTopic;
    }

    @Override
    public void handle(OutboxEvent event) {
        if (event == null) {
            return;
        }
        applicationService.dispatch(new ContentEventDispatchApplicationService.DispatchContentEventCommand(
                event.eventKey(),
                event.payload()
        ));
    }

    @Override
    public CompletableFuture<Void> handleAsync(OutboxEvent event) {
        if (event == null) {
            return CompletableFuture.completedFuture(null);
        }
        return applicationService.dispatchAsync(new ContentEventDispatchApplicationService.DispatchContentEventCommand(
                event.eventKey(),
                event.payload()
        ));
    }
}
