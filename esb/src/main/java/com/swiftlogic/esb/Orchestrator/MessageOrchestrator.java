package com.swiftlogic.esb.Orchestrator;

import com.swiftlogic.esb.Flows.IntegrationFlowServices;
import com.swiftlogic.esb.Models.IntegrationMessage;
import com.swiftlogic.esb.Models.Order;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class MessageOrchestrator {

    private final IntegrationFlowServices integrationFlowServices;

    /**
     * Listens for new orders. Returning normally acknowledges the message.
     * Don't catch exceptions here: KafkaConfig's error handler needs them for retries and dead-lettering.
     */
    @KafkaListener(topics = "${esb.kafka.topics.new-order}", groupId = "order-group",
            containerFactory = "kafkaListenerContainerFactory")
    public void processNewOrder(IntegrationMessage<Order> message) {
        log.info("Received new order message from Kafka: {}", message.getCorrelationId());
        integrationFlowServices.processNewOrder(message);
    }
}
