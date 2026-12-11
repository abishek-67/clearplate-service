package com.clearplate.clearance.outbox;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;

@Component
public class NotificationEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(NotificationEventConsumer.class);

    public record DeliveredNotification(String topic, String key, String payload) {
    }

    private final List<DeliveredNotification> deliveredNotifications = new CopyOnWriteArrayList<>();

    @RetryableTopic(
            attempts = "3",
            backoff = @Backoff(delay = 300, multiplier = 2.0),
            dltTopicSuffix = ".dlt"
    )
    @KafkaListener(
            topics = {KafkaTopicsConfig.TOPIC_DROPS_CREATED, KafkaTopicsConfig.TOPIC_ORDERS_CONFIRMED},
            groupId = "${spring.kafka.consumer.group-id:clearplate-notification-group}"
    )
    public void onNotificationEvent(
            String payload,
            @Header(KafkaHeaders.RECEIVED_TOPIC) String topic,
            @Header(name = KafkaHeaders.RECEIVED_KEY, required = false) String key
    ) {
        log.info("Notification delivered: topic={}, aggregateKey={}, payload={}", topic, key, payload);
        deliveredNotifications.add(new DeliveredNotification(topic, key, payload));
    }

    public List<DeliveredNotification> getDeliveredNotifications() {
        return List.copyOf(deliveredNotifications);
    }

    public void clearDeliveredNotifications() {
        deliveredNotifications.clear();
    }

    @DltHandler
    public void onDeadLetter(
            String payload,
            @Header(KafkaHeaders.RECEIVED_TOPIC) String topic,
            @Header(name = KafkaHeaders.RECEIVED_KEY, required = false) String key
    ) {
        log.error("Notification event moved to DLT: topic={}, aggregateKey={}, payload={}", topic, key, payload);
    }
}
