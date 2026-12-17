package com.nowcoder.community.user.infrastructure.event;

import com.nowcoder.community.common.outbox.OutboxEvent;
import com.nowcoder.community.common.outbox.OutboxHandler;
import com.nowcoder.community.user.application.UserEventDispatchApplicationService;
import com.nowcoder.community.user.application.UserEventDispatchApplicationService.DispatchUserEventCommand;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;

@Component
public class UserEventKafkaOutboxHandler implements OutboxHandler {

    private final UserEventDispatchApplicationService applicationService;
    private final String outboxTopic;

    public UserEventKafkaOutboxHandler(
            UserEventDispatchApplicationService applicationService,
            @Value("${user.events.outbox-topic:eventbus.user}") String outboxTopic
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
        applicationService.dispatch(new DispatchUserEventCommand(
                event.eventKey(),
                event.payload()
        ));
    }

    @Override
    public CompletableFuture<Void> handleAsync(OutboxEvent event) {
        if (event == null) {
            return CompletableFuture.completedFuture(null);
        }
        return applicationService.dispatchAsync(new DispatchUserEventCommand(
                event.eventKey(),
                event.payload()
        ));
    }
}
