package dev.spotlock.booking.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.scheduling.annotation.Scheduled;

import dev.spotlock.booking.adapter.out.messaging.OutboxPublisher;
import dev.spotlock.events.HoldCreated;
import dev.spotlock.events.OrderConfirmed;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "spotlock.outbox.enabled", matchIfMissing = true)
class OutboxConfiguration {
    private final OutboxPublisher publisher;

    OutboxConfiguration(OutboxPublisher publisher) {
        this.publisher = publisher;
    }

    @Bean
    NewTopic bookingHoldsTopic() {
        return TopicBuilder.name(HoldCreated.TOPIC).partitions(1).replicas(1).build();
    }

    @Bean
    NewTopic waitlistTopic() {
        return TopicBuilder.name("booking.waitlist").partitions(1).replicas(1).build();
    }

    @Bean
    NewTopic slotsTopic() {
        return TopicBuilder.name("booking.slots").partitions(1).replicas(1).build();
    }

    @Bean
    NewTopic ordersTopic() {
        return TopicBuilder.name(OrderConfirmed.TOPIC).partitions(1).replicas(1).build();
    }

    @Scheduled(fixedDelayString = "${spotlock.outbox.poll-delay:PT0.2S}",
               initialDelayString = "${spotlock.outbox.initial-delay:PT0.2S}")
    void publish() {
        publisher.publishPending();
    }
}
