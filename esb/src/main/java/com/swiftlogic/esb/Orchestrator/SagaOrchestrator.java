package com.swiftlogic.esb.Orchestrator;

import com.swiftlogic.esb.Interface.SagaStateRepository;
import com.swiftlogic.esb.Models.SagaState;
import com.swiftlogic.esb.Models.SagaStatus;
import com.swiftlogic.esb.Models.SagaStep;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Owns the saga state. Each method commits on its own, so progress survives a crash.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SagaOrchestrator {

    private static final int MAX_ERROR_LENGTH = 1000;

    private final SagaStateRepository sagaStateRepository;

    /** Returns the order's existing saga, or starts one. */
    @Transactional
    public SagaState getOrStartSaga(String orderId) {
        return sagaStateRepository.findByOrderId(orderId).orElseGet(() -> {
            SagaState saga = SagaState.builder()
                    .sagaId(UUID.randomUUID().toString())
                    .orderId(orderId)
                    .status(SagaStatus.STARTED)
                    .currentStep(SagaStep.STARTED)
                    .startedAt(LocalDateTime.now())
                    .build();
            log.info("[ SO ] Starting saga {} for order {}", saga.getSagaId(), orderId);
            return sagaStateRepository.save(saga);
        });
    }

    /** Reopens a rolled-back saga, so a replayed order runs again from the first step. */
    @Transactional
    public SagaState restartSaga(String orderId) {
        SagaState saga = getSagaByOrderId(orderId);
        if (!saga.isRolledBack()) {
            throw new IllegalStateException("Saga for order " + orderId + " is not rolled back: " + saga.getStatus());
        }
        saga.setStatus(SagaStatus.STARTED);
        saga.setFailedAt(null);
        saga.setFailedStep(null);
        saga.setErrorMessage(null);
        log.info("[ SO ] Restarting saga {} for order {}", saga.getSagaId(), orderId);
        return sagaStateRepository.save(saga);
    }

    /** Records a step after it has succeeded. */
    @Transactional
    public void recordStepCompleted(String sagaId, SagaStep step) {
        SagaState saga = getSaga(sagaId);
        saga.setCurrentStep(step);
        saga.setStatus(statusFor(step));
        if (step == SagaStep.COMPLETED) {
            saga.setCompletedAt(LocalDateTime.now());
        }
        sagaStateRepository.save(saga);
        log.info("[ SO ] Saga {} completed step {}", sagaId, step);
    }

    /**
     * Marks an order's saga as failed. Called once, when the message is given up on, not on every retry.
     * @return true if the order now needs compensation
     */
    @Transactional
    public boolean failSaga(String orderId, String failedStep, String errorMessage) {
        SagaState saga = sagaStateRepository.findByOrderId(orderId).orElse(null);
        if (saga == null) {
            log.warn("[ SO ] Order {} failed at {} before a saga was started", orderId, failedStep);
            return false;
        }
        if (saga.getStatus() == SagaStatus.COMPLETED) {
            log.warn("[ SO ] Ignoring failure for order {}: its saga already completed", orderId);
            return false;
        }

        saga.setStatus(SagaStatus.FAILED);
        saga.setFailedAt(LocalDateTime.now());
        saga.setFailedStep(failedStep);
        saga.setErrorMessage(truncate(errorMessage));
        sagaStateRepository.save(saga);
        log.warn("[ SO ] Saga {} failed at step: {}", saga.getSagaId(), failedStep);
        return true;
    }

    /** Records that every step was undone. */
    @Transactional
    public void recordRolledBack(String orderId) {
        SagaState saga = getSagaByOrderId(orderId);
        saga.setStatus(SagaStatus.CMS_COMPENSATED);
        saga.setCurrentStep(SagaStep.STARTED);
        sagaStateRepository.save(saga);
        log.info("[ SO ] Saga {} rolled back", saga.getSagaId());
    }

    /** Records a cancel that failed. currentStep is kept, so compensation can run again in full. */
    @Transactional
    public void recordCompensationFailed(String orderId, SagaStatus status) {
        SagaState saga = getSagaByOrderId(orderId);
        saga.setStatus(status);
        sagaStateRepository.save(saga);
        log.error("[ SO ] Saga {} could not be fully rolled back: {}", saga.getSagaId(), status);
    }

    public SagaState getSagaByOrderId(String orderId) {
        return sagaStateRepository.findByOrderId(orderId)
                .orElseThrow(() -> new IllegalStateException("No saga for order: " + orderId));
    }

    private SagaState getSaga(String sagaId) {
        return sagaStateRepository.findById(sagaId)
                .orElseThrow(() -> new IllegalStateException("Saga not found: " + sagaId));
    }

    // SagaStep and SagaStatus use the same names for every step
    private static SagaStatus statusFor(SagaStep step) {
        return SagaStatus.valueOf(step.name());
    }

    private static String truncate(String text) {
        return text == null || text.length() <= MAX_ERROR_LENGTH ? text : text.substring(0, MAX_ERROR_LENGTH);
    }
}
