package com.nowcoder.community.social.infrastructure.event;

import com.nowcoder.community.common.outbox.OutboxEvent;
import com.nowcoder.community.common.outbox.OutboxHandler;
import com.nowcoder.community.social.application.SocialEventDispatchApplicationService;
import com.nowcoder.community.social.application.SocialEventDispatchApplicationService.DispatchSocialEventCommand;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;

@Component
public class SocialEventKafkaOutboxHandler implements OutboxHandler {

    private final SocialEventDispatchApplicationService applicationService;
    private final String outboxTopic;

    public SocialEventKafkaOutboxHandler(
            SocialEventDispatchApplicationService applicationService,
            @Value("${social.events.outbox-topic:eventbus.social}") String outboxTopic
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
        applicationService.dispatch(new DispatchSocialEventCommand(
                event.eventKey(),
                event.payload()
        ));
    }

    @Override
    public CompletableFuture<Void> handleAsync(OutboxEvent event) {
        if (event == null) {
            return CompletableFuture.completedFuture(null);
        }
        return applicationService.dispatchAsync(new DispatchSocialEventCommand(
                event.eventKey(),
                event.payload()
        ));
    }
}
