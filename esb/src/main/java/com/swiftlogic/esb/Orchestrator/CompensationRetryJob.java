package com.swiftlogic.esb.Orchestrator;

import com.swiftlogic.esb.Interface.SagaStateRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/** Finishes rollbacks that failed earlier, such as when a system was down. */
@Component
@RequiredArgsConstructor
@Slf4j
public class CompensationRetryJob {

    private static final int BATCH_SIZE = 50;

    private final SagaStateRepository sagaStateRepository;
    private final SagaCompensator sagaCompensator;

    @Scheduled(initialDelayString = "${esb.compensation.retry-interval}",
            fixedDelayString = "${esb.compensation.retry-interval}")
    public void retryFailedCompensations() {
        for (String orderId : sagaStateRepository.findOrderIdsDueForCompensation(
                LocalDateTime.now(), PageRequest.of(0, BATCH_SIZE))) {
            try {
                log.info("Retrying rollback of order {}", orderId);
                sagaCompensator.compensate(orderId);
            } catch (RuntimeException e) {
                // One bad order must not stop the rest
                log.error("Rollback retry failed for order {}", orderId, e);
            }
        }
    }
}
