package com.swiftlogic.esb.Orchestrator;

import com.swiftlogic.esb.Exceptions.IntegrationException;
import com.swiftlogic.esb.Models.IntegrationMessage;
import com.swiftlogic.esb.Models.Order;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;

/**
 * Runs when a new order is given up on: marks the saga as failed, undoes its steps, then sends the
 * message to the dead-letter topic. If any part throws, Kafka redelivers the message, so it is never lost.
 */
@RequiredArgsConstructor
@Slf4j
public class FailedOrderRecoverer implements ConsumerRecordRecoverer {

    private final SagaOrchestrator sagaOrchestrator;
    private final SagaCompensator sagaCompensator;
    private final ConsumerRecordRecoverer deadLetterPublisher;

    @Override
    public void accept(ConsumerRecord<?, ?> record, Exception exception) {
        Throwable cause = IntegrationException.unwrap(exception);
        String failedStep = cause instanceof IntegrationException e ? e.getFailedStep() : "ESB";
        log.error("Giving up on message {}-{}@{}, failed at {}",
                record.topic(), record.partition(), record.offset(), failedStep, exception);

        String orderId = orderIdOf(record.value());
        if (orderId != null && sagaOrchestrator.failSaga(orderId, failedStep, cause.getMessage())) {
            sagaCompensator.compensate(orderId);
        }
        deadLetterPublisher.accept(record, exception);
    }

    // The value is null when the message couldn't be read as JSON
    private static String orderIdOf(Object value) {
        if (value instanceof IntegrationMessage<?> message && message.getPayload() instanceof Order order) {
            return order.getOrderId() == null || order.getOrderId().isBlank() ? null : order.getOrderId();
        }
        return null;
    }
}
