package com.swiftlogic.esb.Orchestrator;

import com.swiftlogic.esb.Adaptor.CmsAdaptorClient;
import com.swiftlogic.esb.Adaptor.RosAdaptorClient;
import com.swiftlogic.esb.Adaptor.WmsAdaptorClient;
import com.swiftlogic.esb.Models.SagaState;
import com.swiftlogic.esb.Models.SagaStatus;
import com.swiftlogic.esb.Models.SagaStep;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** Undoes a failed order by cancelling its steps in reverse order. */
@Component
@RequiredArgsConstructor
@Slf4j
public class SagaCompensator {

    private final CmsAdaptorClient cmsAdaptorClient;
    private final WmsAdaptorClient wmsAdaptorClient;
    private final RosAdaptorClient rosAdaptorClient;
    private final SagaOrchestrator sagaOrchestrator;

    /**
     * Cancels the completed steps and also the one that failed, because a call that timed out
     * may still have taken effect. One failed cancel doesn't stop the others.
     * Safe to run again.
     * @return true if everything was undone
     */
    public boolean compensate(String orderId) {
        SagaState saga = sagaOrchestrator.getSagaByOrderId(orderId);
        List<SagaStatus> failures = new ArrayList<>();

        // Each step can only have been tried if the one before it completed
        if (saga.hasCompleted(SagaStep.WMS_ADD_PACKAGE)
                && !cancel("ROS", orderId, () -> rosAdaptorClient.removeDeliveryPoints(orderId))) {
            failures.add(SagaStatus.ROS_COMPENSATION_FAILED);
        }
        if (saga.hasCompleted(SagaStep.CMS_ORDER_CREATED)
                && !cancel("WMS", orderId, () -> wmsAdaptorClient.removePackage(orderId))) {
            failures.add(SagaStatus.WMS_COMPENSATION_FAILED);
        }
        if (!cancel("CMS", orderId, () -> cmsAdaptorClient.cancelOrder(orderId))) {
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

    private boolean cancel(String system, String orderId, Runnable call) {
        try {
            call.run();
            log.info("Cancelled order {} in {}", orderId, system);
            return true;
        } catch (FeignException.NotFound e) {
            log.info("Order {} was not in {}, nothing to cancel", orderId, system);
            return true;
        } catch (FeignException e) {
            log.error("Could not cancel order {} in {}", orderId, system, e);
            return false;
        }
    }
}
