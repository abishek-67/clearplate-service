package com.clearplate.clearance.outbox;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class OutboxPoller {

    private final OutboxPublisher outboxPublisher;

    public OutboxPoller(OutboxPublisher outboxPublisher) {
        this.outboxPublisher = outboxPublisher;
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-ms:1000}")
    public void poll() {
        outboxPublisher.publishPendingEvents();
    }
}
