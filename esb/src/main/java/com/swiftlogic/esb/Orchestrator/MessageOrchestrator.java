package com.swiftlogic.esb.Orchestrator;

import com.swiftlogic.esb.Flows.IntegrationFlowServices;
import com.swiftlogic.esb.Models.CancelOrderRequest;
import com.swiftlogic.esb.Models.IntegrationMessage;
import com.swiftlogic.esb.Models.Order;
import com.swiftlogic.esb.Models.OrderReadyEvent;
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

    /** Listens for orders that customers want to cancel. */
    @KafkaListener(topics = "${esb.kafka.topics.order-cancellations}", groupId = "order-cancellations-group",
            containerFactory = "cancellationListenerContainerFactory")
    public void processCancellation(IntegrationMessage<CancelOrderRequest> message) {
        log.info("Received cancellation from Kafka: {}", message.getCorrelationId());
        integrationFlowServices.processCancellation(message);
    }

    /** Listens for orders the warehouse has packed. */
    @KafkaListener(topics = "${esb.kafka.topics.order-ready}", groupId = "order-ready-group",
            containerFactory = "orderReadyListenerContainerFactory")
    public void processOrderReady(IntegrationMessage<OrderReadyEvent> message) {
        log.info("Received order-ready message from Kafka: {}", message.getCorrelationId());
        integrationFlowServices.processOrderReady(message);
    }
}
