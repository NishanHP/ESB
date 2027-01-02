package com.swiftlogic.esb.Orchestrator;

import com.swiftlogic.esb.Exceptions.IntegrationException;
import com.swiftlogic.esb.Models.IntegrationMessage;
import com.swiftlogic.esb.Models.OrderReadyEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;

/**
 * Runs when a packed order can't be routed: puts it on hold and sends the message to the
 * dead-letter topic. Nothing is cancelled. Resending the message tries the route again.
 */
@RequiredArgsConstructor
@Slf4j
public class HeldOrderRecoverer implements ConsumerRecordRecoverer {

    private final SagaOrchestrator sagaOrchestrator;
    private final ConsumerRecordRecoverer deadLetterPublisher;

    @Override
    public void accept(ConsumerRecord<?, ?> record, Exception exception) {
        log.error("Giving up on message {}-{}@{}", record.topic(), record.partition(), record.offset(), exception);

        if (record.value() instanceof IntegrationMessage<?> message
                && message.getPayload() instanceof OrderReadyEvent event && event.getOrderId() != null) {
            Throwable cause = IntegrationException.unwrap(exception);
            String failedStep = cause instanceof IntegrationException e ? e.getFailedStep() : "ESB";
            sagaOrchestrator.holdRouting(event.getOrderId(), failedStep, cause.getMessage());
        }
        deadLetterPublisher.accept(record, exception);
    }
}
