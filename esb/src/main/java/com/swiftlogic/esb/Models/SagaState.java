package com.swiftlogic.esb.Models;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;

@Entity
@Table(name = "saga_state")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EntityListeners(AuditingEntityListener.class)
public class SagaState {

    @Id
    @Column(name = "saga_id")
    private String sagaId;

    // One saga per order. The database rejects a second one, even from another ESB instance.
    @Column(name = "order_id", nullable = false, unique = true)
    private String orderId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status")
    private SagaStatus status;

    // The last step that finished successfully
    @Enumerated(EnumType.STRING)
    @Column(name = "current_step")
    private SagaStep currentStep;

    @CreatedDate
    @Column(name = "started_at")
    private LocalDateTime startedAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    @Column(name = "failed_at")
    private LocalDateTime failedAt;

    @LastModifiedDate
    @Column(name = "last_updated")
    private LocalDateTime lastUpdated;

    @Column(name = "failed_step")
    private String failedStep;

    @Column(name = "error_message", length = 1000)
    private String errorMessage;

    // Failed rollback attempts so far. Nullable, so the column can be added to a table that has rows.
    @Column(name = "compensation_attempts")
    private Integer compensationAttempts;

    // When the retry job may try the rollback again
    @Column(name = "next_compensation_at")
    private LocalDateTime nextCompensationAt;

    // Set while a rollback is running, so only one runs at a time
    @Column(name = "compensation_locked_until")
    private LocalDateTime compensationLockedUntil;

    // Such an order is never placed again. Nullable, so the column can be added to a table that has rows.
    @Column(name = "cancelled_by_customer")
    private Boolean cancelledByCustomer;

    // Stops two ESB instances from overwriting each other's updates
    @Version
    @Column(name = "version")
    private Long version;

    public boolean hasCompleted(SagaStep step) {
        return currentStep != null && currentStep.compareTo(step) >= 0;
    }

    public boolean hasFailed() {
        return failedAt != null;
    }

    public boolean wasCancelledByCustomer() {
        return Boolean.TRUE.equals(cancelledByCustomer);
    }

    /** True once every step is undone. CMS is always the last one. */
    public boolean isRolledBack() {
        return status == SagaStatus.CMS_COMPENSATED;
    }
}
