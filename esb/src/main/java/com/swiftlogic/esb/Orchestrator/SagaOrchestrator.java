package com.swiftlogic.esb.Orchestrator;

import com.swiftlogic.esb.Exceptions.OrderInProgressException;
import com.swiftlogic.esb.Interface.OutboxRepository;
import com.swiftlogic.esb.Interface.SagaStateRepository;
import com.swiftlogic.esb.Models.CustomerOrderStatus;
import com.swiftlogic.esb.Models.OutboxEntry;
import com.swiftlogic.esb.Models.SagaState;
import com.swiftlogic.esb.Models.SagaStatus;
import com.swiftlogic.esb.Models.SagaStep;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * Owns the saga state. Each method commits on its own, so progress survives a crash.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SagaOrchestrator {

    private static final int MAX_ERROR_LENGTH = 1000;
    private static final Duration FIRST_RETRY_DELAY = Duration.ofMinutes(1);
    private static final Duration MAX_RETRY_DELAY = Duration.ofHours(1);
    // Must be longer than a login and two cancel calls can take: 3 x (5s connect + 5s read)
    private static final Duration COMPENSATION_LOCK = Duration.ofMinutes(1);

    private final SagaStateRepository sagaStateRepository;
    private final OutboxRepository outbox;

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
        clearCompensation(saga);
        log.info("[ SO ] Restarting saga {} for order {}", saga.getSagaId(), orderId);
        return sagaStateRepository.save(saga);
    }

    /** Records a step after it has succeeded. */
    @Transactional
    public void recordStepCompleted(String sagaId, SagaStep step) {
        SagaState saga = getSaga(sagaId);
        saga.setCurrentStep(step);
        saga.setStatus(statusFor(step));
        saga.setFailedStep(null);
        saga.setErrorMessage(null);
        if (step == SagaStep.COMPLETED) {
            saga.setCompletedAt(LocalDateTime.now());
        }
        sagaStateRepository.save(saga);
        switch (step) {
            case WMS_ADD_PACKAGE -> announce(saga.getOrderId(), CustomerOrderStatus.PLACED);
            case ORDER_READY -> announce(saga.getOrderId(), CustomerOrderStatus.PACKED);
            case COMPLETED -> announce(saga.getOrderId(), CustomerOrderStatus.DELIVERY_PLANNED);
            default -> { } // not interesting for a customer
        }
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
            announce(orderId, CustomerOrderStatus.REJECTED);
            return false;
        }
        // Such as a broken duplicate of an order the warehouse is already handling
        if (saga.hasCompleted(SagaStep.WMS_ADD_PACKAGE)) {
            log.warn("[ SO ] Ignoring failure for order {}: it was already placed", orderId);
            return false;
        }

        if (!saga.hasFailed()) {
            announce(orderId, CustomerOrderStatus.CANCELLED);
        }
        saga.setStatus(SagaStatus.FAILED);
        saga.setFailedAt(LocalDateTime.now());
        saga.setFailedStep(failedStep);
        saga.setErrorMessage(truncate(errorMessage));
        // The caller rolls back straight away. The retry job takes over if the ESB crashes first.
        saga.setCompensationAttempts(0);
        saga.setNextCompensationAt(LocalDateTime.now().plus(FIRST_RETRY_DELAY));
        sagaStateRepository.save(saga);
        log.warn("[ SO ] Saga {} failed at step: {}", saga.getSagaId(), failedStep);
        return true;
    }

    /**
     * Records that the customer cancelled an order. The caller must have made sure that it isn't packed.
     * An order that hasn't arrived yet is remembered as cancelled, so it isn't placed when it does.
     * @return true if the order now needs compensation
     */
    @Transactional
    public boolean cancelForCustomer(String orderId) {
        SagaState existing = sagaStateRepository.findByOrderId(orderId).orElse(null);
        if (existing != null && !existing.hasFailed() && !existing.hasCompleted(SagaStep.WMS_ADD_PACKAGE)) {
            throw new OrderInProgressException(orderId); // the order arrived a moment ago
        }
        SagaState saga = existing != null ? existing : getOrStartSaga(orderId);
        saga.setCancelledByCustomer(true);
        if (saga.hasFailed()) {
            sagaStateRepository.save(saga); // already being rolled back, and now it can't be replayed either
            return false;
        }

        saga.setFailedAt(LocalDateTime.now());
        saga.setErrorMessage("Cancelled by the customer");
        if (existing == null) {
            saga.setStatus(SagaStatus.CMS_COMPENSATED); // there is nothing to undo
        } else {
            saga.setStatus(SagaStatus.FAILED);
            saga.setCompensationAttempts(0);
            saga.setNextCompensationAt(LocalDateTime.now().plus(FIRST_RETRY_DELAY)); // as in failSaga
        }
        sagaStateRepository.save(saga);
        announce(orderId, CustomerOrderStatus.CANCELLED);
        log.info("[ SO ] Order {} was cancelled by the customer", orderId);
        return existing != null;
    }

    /** Puts a packed order on hold because it can't be routed. It is never cancelled. */
    @Transactional
    public void holdRouting(String orderId, String failedStep, String errorMessage) {
        SagaState saga = sagaStateRepository.findByOrderId(orderId).orElse(null);
        if (saga == null || !saga.hasCompleted(SagaStep.ORDER_READY) || saga.getStatus() == SagaStatus.COMPLETED) {
            log.warn("[ SO ] Order {} is not waiting for a route, so it was not put on hold", orderId);
            return;
        }
        if (saga.getStatus() != SagaStatus.ROS_ON_HOLD) {
            announce(orderId, CustomerOrderStatus.ON_HOLD);
        }
        saga.setStatus(SagaStatus.ROS_ON_HOLD);
        saga.setFailedStep(failedStep);
        saga.setErrorMessage(truncate(errorMessage));
        sagaStateRepository.save(saga);
        log.error("[ SO ] Order {} is packed but can't be routed. Someone needs to look at it", orderId);
    }

    public Optional<SagaState> findSaga(String orderId) {
        return sagaStateRepository.findByOrderId(orderId);
    }

    /**
     * Claims the right to roll an order back, so a replay and the retry job can't both do it.
     * The claim expires, so a crash can't block the order for good.
     * @return false if there is nothing to undo or a rollback is already running
     */
    @Transactional
    public boolean lockForCompensation(String orderId) {
        SagaState saga = getSagaByOrderId(orderId);
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime lockedUntil = saga.getCompensationLockedUntil();
        if (!saga.hasFailed() || saga.isRolledBack() || (lockedUntil != null && lockedUntil.isAfter(now))) {
            return false;
        }
        saga.setCompensationLockedUntil(now.plus(COMPENSATION_LOCK));
        sagaStateRepository.save(saga);
        return true;
    }

    /** Records that every step was undone. */
    @Transactional
    public void recordRolledBack(String orderId) {
        SagaState saga = getSagaByOrderId(orderId);
        saga.setStatus(SagaStatus.CMS_COMPENSATED);
        saga.setCurrentStep(SagaStep.STARTED);
        clearCompensation(saga);
        sagaStateRepository.save(saga);
        log.info("[ SO ] Saga {} rolled back", saga.getSagaId());
    }

    /**
     * Records a cancel that failed and schedules the next try, doubling the wait up to an hour.
     * currentStep is kept, so compensation can run again in full.
     */
    @Transactional
    public void recordCompensationFailed(String orderId, SagaStatus status) {
        SagaState saga = getSagaByOrderId(orderId);
        int attempts = saga.getCompensationAttempts() == null ? 1 : saga.getCompensationAttempts() + 1;
        LocalDateTime nextTry = LocalDateTime.now().plus(retryDelay(attempts));
        saga.setStatus(status);
        saga.setCompensationAttempts(attempts);
        saga.setNextCompensationAt(nextTry);
        saga.setCompensationLockedUntil(null);
        sagaStateRepository.save(saga);
        log.error("[ SO ] Saga {} could not be fully rolled back: {} (attempt {}, next try at {})",
                saga.getSagaId(), status, attempts, nextTry);
    }

    public SagaState getSagaByOrderId(String orderId) {
        return sagaStateRepository.findByOrderId(orderId)
                .orElseThrow(() -> new IllegalStateException("No saga for order: " + orderId));
    }

    // 1, 2, 4, 8, 16 and 32 minutes, then every hour
    private static Duration retryDelay(int attempts) {
        Duration delay = FIRST_RETRY_DELAY.multipliedBy(1L << Math.min(attempts - 1, 6));
        return delay.compareTo(MAX_RETRY_DELAY) > 0 ? MAX_RETRY_DELAY : delay;
    }

    private static void clearCompensation(SagaState saga) {
        saga.setCompensationAttempts(null);
        saga.setNextCompensationAt(null);
        saga.setCompensationLockedUntil(null);
    }

    // Saved in the same transaction as the saga. OrderStatusPublisher sends it.
    private void announce(String orderId, CustomerOrderStatus status) {
        outbox.save(OutboxEntry.builder()
                .eventId(UUID.randomUUID().toString())
                .orderId(orderId)
                .status(status.name())
                .occurredAt(Instant.now())
                .build());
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
