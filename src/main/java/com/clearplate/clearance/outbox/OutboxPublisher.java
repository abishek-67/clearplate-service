package com.clearplate.clearance.outbox;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private static final Map<String, String> EVENT_TO_TOPIC = Map.of(
            OutboxService.EVENT_DROP_CREATED, KafkaTopicsConfig.TOPIC_DROPS_CREATED,
            OutboxService.EVENT_ORDER_CONFIRMED, KafkaTopicsConfig.TOPIC_ORDERS_CONFIRMED
    );

    private final OutboxEventRepository outboxEventRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final int batchSize;

    public OutboxPublisher(
            OutboxEventRepository outboxEventRepository,
            KafkaTemplate<String, String> kafkaTemplate,
            @Value("${app.outbox.batch-size:50}") int batchSize
    ) {
        this.outboxEventRepository = outboxEventRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.batchSize = Math.max(1, batchSize);
    }

    @Transactional
    public int publishPendingEvents() {
        List<OutboxEvent> pending = outboxEventRepository.findPendingForUpdate(batchSize);
        if (pending.isEmpty()) {
            return 0;
        }

        int published = 0;
        for (OutboxEvent event : pending) {
            String topic = EVENT_TO_TOPIC.get(event.getEventType());
            if (topic == null) {
                log.warn("No Kafka topic mapped for outbox eventType={}, skipping id={}",
                        event.getEventType(), event.getId());
                continue;
            }
            try {
                kafkaTemplate.send(topic, event.getAggregateId().toString(), event.getPayload())
                        .get(5, TimeUnit.SECONDS);
                event.markProcessed(Instant.now());
                outboxEventRepository.save(event);
                published++;
            } catch (Exception ex) {
                log.error("Failed publishing outbox event id={} type={} to topic={}",
                        event.getId(), event.getEventType(), topic, ex);
            }
        }
        return published;
    }
}
