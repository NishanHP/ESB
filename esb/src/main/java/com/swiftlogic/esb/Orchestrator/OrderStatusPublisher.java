package com.swiftlogic.esb.Orchestrator;

import com.swiftlogic.esb.Interface.OutboxRepository;
import com.swiftlogic.esb.Models.CustomerOrderStatus;
import com.swiftlogic.esb.Models.IntegrationMessage;
import com.swiftlogic.esb.Models.OrderStatusEvent;
import com.swiftlogic.esb.Models.OutboxEntry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * Publishes saved status changes to Kafka, oldest first. An entry is deleted only once Kafka has it, so a crash
 * or a Kafka outage delays a change but never loses it. Receivers must accept the same event twice.
 */
@Component
@Slf4j
public class OrderStatusPublisher {

    private static final int TIMEOUT_SECONDS = 5;

    private final OutboxRepository outbox;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final String topic;

    public OrderStatusPublisher(OutboxRepository outbox, KafkaTemplate<String, Object> kafkaTemplate,
                                @Value("${esb.kafka.topics.order-status}") String topic) {
        this.outbox = outbox;
        this.kafkaTemplate = kafkaTemplate;
        this.topic = topic;
    }

    @Scheduled(fixedDelay = 1000)
    public void publishWaiting() {
        for (OutboxEntry entry : outbox.findTop100ByOrderById()) {
            try {
                kafkaTemplate.send(topic, entry.getOrderId(), toMessage(entry)).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                // Stop here, so a later change can't overtake this one
                log.warn("Could not publish the status of order {}, trying again soon", entry.getOrderId(), e);
                return;
            }
            outbox.delete(entry);
            log.info("Published order {} as {}", entry.getOrderId(), entry.getStatus());
        }
    }

    private static IntegrationMessage<OrderStatusEvent> toMessage(OutboxEntry entry) {
        return IntegrationMessage.<OrderStatusEvent>builder()
                .messageId(entry.getEventId())
                .correlationId(entry.getOrderId())
                .messageType("ORDER_STATUS")
                .source("ESB")
                .timestamp(entry.getOccurredAt())
                .payload(new OrderStatusEvent(entry.getEventId(), entry.getOrderId(),
                        CustomerOrderStatus.valueOf(entry.getStatus()), entry.getOccurredAt()))
                .build();
    }
}
