package com.swiftlogic.esb.Orchestrator;

import com.swiftlogic.esb.Adaptor.CmsAdaptorClient;
import com.swiftlogic.esb.Adaptor.WmsAdaptorClient;
import com.swiftlogic.esb.Exceptions.IntegrationException;
import com.swiftlogic.esb.Models.SagaState;
import com.swiftlogic.esb.Models.SagaStatus;
import com.swiftlogic.esb.Models.SagaStep;
import com.swiftlogic.esb.cms.CmsCancelReason;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Undoes an order that couldn't be placed, or that the customer cancelled, by cancelling its steps in reverse order.
 * ROS is not here on purpose: once an order is packed, it only goes forward.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class SagaCompensator {

    private final CmsAdaptorClient cmsAdaptorClient;
    private final WmsAdaptorClient wmsAdaptorClient;
    private final SagaOrchestrator sagaOrchestrator;

    /**
     * Cancels the completed steps and also the one that failed, because a call that timed out
     * may still have taken effect. One failed cancel doesn't stop the others.
     * Safe to run again.
     * @return true if everything was undone, false if a cancel failed or another rollback is running
     */
    public boolean compensate(String orderId) {
        if (!lock(orderId)) {
            log.info("Not rolling back order {}: nothing to undo, or a rollback is already running", orderId);
            return false;
        }

        SagaState saga = sagaOrchestrator.getSagaByOrderId(orderId);
        List<SagaStatus> failures = new ArrayList<>();

        // WMS can only have been tried if CMS completed
        if (saga.hasCompleted(SagaStep.CMS_ORDER_CREATED)
                && !cancel("WMS", orderId, () -> wmsAdaptorClient.cancelOrder(orderId))) {
            failures.add(SagaStatus.WMS_COMPENSATION_FAILED);
        }
        CmsCancelReason reason = saga.wasCancelledByCustomer()
                ? CmsCancelReason.CUSTOMER_REQUEST : CmsCancelReason.ORDER_FAILED;
        if (!cancel("CMS", orderId, () -> cmsAdaptorClient.cancelOrder(orderId, reason))) {
            failures.add(SagaStatus.CMS_COMPENSATION_FAILED);
        }

        if (failures.isEmpty()) {
            sagaOrchestrator.recordRolledBack(orderId);
            return true;
        }
        // The saga holds one status, so it shows the first failure. The log has them all.
        sagaOrchestrator.recordCompensationFailed(orderId, failures.get(0));
        return false;
    }

    private boolean lock(String orderId) {
        try {
            return sagaOrchestrator.lockForCompensation(orderId);
        } catch (OptimisticLockingFailureException e) {
            return false; // Another rollback claimed it at the same moment
        }
    }

    private boolean cancel(String system, String orderId, Runnable call) {
        try {
            call.run();
            log.info("Cancelled order {} in {}", orderId, system);
            return true;
        } catch (IntegrationException e) {
            log.error("Could not cancel order {} in {}", orderId, system, e);
            return false;
        }
    }
}
