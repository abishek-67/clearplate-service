package com.clearplate.clearance.outbox;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class KafkaTopicsConfig {

    public static final String TOPIC_DROPS_CREATED = "clearplate.drops.created";
    public static final String TOPIC_ORDERS_CONFIRMED = "clearplate.orders.confirmed";

    @Bean
    public NewTopic dropsCreatedTopic() {
        return TopicBuilder.name(TOPIC_DROPS_CREATED).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic ordersConfirmedTopic() {
        return TopicBuilder.name(TOPIC_ORDERS_CONFIRMED).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic dropsCreatedDltTopic() {
        return TopicBuilder.name(TOPIC_DROPS_CREATED + ".dlt").partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic ordersConfirmedDltTopic() {
        return TopicBuilder.name(TOPIC_ORDERS_CONFIRMED + ".dlt").partitions(3).replicas(1).build();
    }
}
