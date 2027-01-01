package com.swiftlogic.esb.Flows;

import com.swiftlogic.esb.Adaptor.CmsAdaptorClient;
import com.swiftlogic.esb.Adaptor.RosAdaptorClient;
import com.swiftlogic.esb.Adaptor.WmsAdaptorClient;
import com.swiftlogic.esb.Exceptions.IntegrationException;
import com.swiftlogic.esb.Exceptions.InvalidOrderException;
import com.swiftlogic.esb.Exceptions.NonRetryableIntegrationException;
import com.swiftlogic.esb.Exceptions.RetryableIntegrationException;
import com.swiftlogic.esb.Exceptions.ServiceOutageException;
import com.swiftlogic.esb.Models.IntegrationMessage;
import com.swiftlogic.esb.Models.Order;
import com.swiftlogic.esb.Models.OrderReadyEvent;
import com.swiftlogic.esb.Models.OrderStatus;
import com.swiftlogic.esb.Models.Package;
import com.swiftlogic.esb.Models.RosRequest;
import com.swiftlogic.esb.Models.SagaState;
import com.swiftlogic.esb.Models.SagaStatus;
import com.swiftlogic.esb.Models.SagaStep;
import com.swiftlogic.esb.Orchestrator.SagaCompensator;
import com.swiftlogic.esb.Orchestrator.SagaOrchestrator;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.integration.annotation.ServiceActivator;
import org.springframework.stereotype.Service;

import java.time.Instant;

@Service
@RequiredArgsConstructor
@Slf4j
public class IntegrationFlowServices {

    private final CmsAdaptorClient cmsAdaptorClient;
    private final WmsAdaptorClient wmsAdaptorClient;
    private final RosAdaptorClient rosAdaptorClient;
    private final SagaOrchestrator sagaOrchestrator;
    private final SagaCompensator sagaCompensator;

    /**
     * Places a new order in CMS and WMS, then stops. The warehouse reports later when it is packed.
     * Failures are thrown, never swallowed: the Kafka error handler decides whether to retry.
     * Not @Transactional, so each saga update commits before the next external call.
     */
    @ServiceActivator(inputChannel = "newOrderChannel")
    public void processNewOrder(IntegrationMessage<Order> message) {
        Order order = message.getPayload();
        validate(order);

        SagaState saga = openSaga(order);
        if (saga.hasCompleted(SagaStep.WMS_ADD_PACKAGE)) {
            log.info("Skipping duplicate order {}: already placed (saga {})", order.getOrderId(), saga.getSagaId());
            return;
        }

        applyDefaults(order);

        runStep(saga, SagaStep.CMS_ORDER_CREATED, "CMS", () -> {
            order.setStatus(OrderStatus.PROCESSING);
            cmsAdaptorClient.createOrder(order);
        });

        runStep(saga, SagaStep.WMS_ADD_PACKAGE, "WMS", () -> {
            order.setStatus(OrderStatus.IN_WAREHOUSE);
            wmsAdaptorClient.addPackages(order);
        });

        log.info("Order {} placed, waiting for the warehouse (saga {})", order.getOrderId(), saga.getSagaId());
    }

    /**
     * Sends a packed order to ROS. From here the order only goes forward: failures are retried or put on
     * hold, but nothing is cancelled.
     */
    public void processOrderReady(IntegrationMessage<OrderReadyEvent> message) {
        OrderReadyEvent event = message.getPayload();
        if (event == null || isBlank(event.getOrderId())) {
            throw new InvalidOrderException("Order-ready message has no orderId");
        }
        String orderId = event.getOrderId();
        SagaState saga = sagaOrchestrator.findSaga(orderId)
                .orElseThrow(() -> new InvalidOrderException("The warehouse reported an unknown order: " + orderId));

        if (saga.getStatus() == SagaStatus.COMPLETED) {
            log.info("Skipping duplicate order-ready message for order {}", orderId);
            return;
        }
        if (saga.hasFailed()) {
            throw new InvalidOrderException("The warehouse packed order " + orderId + ", which was cancelled");
        }
        if (!saga.hasCompleted(SagaStep.WMS_ADD_PACKAGE)) {
            // The warehouse can be quicker than our own bookkeeping, so allow a few retries
            throw new RetryableIntegrationException("ESB", "Order " + orderId + " is not fully placed yet", null);
        }

        if (!saga.hasCompleted(SagaStep.ORDER_READY)) {
            sagaOrchestrator.recordStepCompleted(saga.getSagaId(), SagaStep.ORDER_READY);
        }
        runStep(saga, SagaStep.ROS_ADD_DELIVERY_POINTS, "ROS", () ->
                rosAdaptorClient.addDeliveryPoints(RosRequest.builder()
                        .orderId(orderId)
                        .address(saga.getDeliveryAddress())
                        .build()));

        sagaOrchestrator.recordStepCompleted(saga.getSagaId(), SagaStep.COMPLETED);
        log.info("Order {} completed (saga {})", orderId, saga.getSagaId());
    }

    // A replayed order must be fully undone before it runs again
    private SagaState openSaga(Order order) {
        String orderId = order.getOrderId();
        SagaState saga = sagaOrchestrator.getOrStartSaga(orderId, order.getCustomerAddress());
        if (!saga.hasFailed()) {
            return saga;
        }
        if (!saga.isRolledBack() && !sagaCompensator.compensate(orderId)) {
            throw new RetryableIntegrationException("COMPENSATION",
                    "Order " + orderId + " can't restart until its earlier attempt is cancelled", null);
        }
        return sagaOrchestrator.restartSaga(orderId, order.getCustomerAddress());
    }

    /**
     * Runs one step unless an earlier attempt already finished it.
     * A crash between the call and the save repeats the call, so external systems must accept repeats.
     */
    private void runStep(SagaState saga, SagaStep step, String system, Runnable call) {
        if (saga.hasCompleted(step)) {
            log.info("Skipping step {} for order {}: already done", step, saga.getOrderId());
            return;
        }
        try {
            call.run();
        } catch (FeignException e) {
            throw toIntegrationException(system, e);
        }
        sagaOrchestrator.recordStepCompleted(saga.getSagaId(), step);
    }

    private IntegrationException toIntegrationException(String system, FeignException e) {
        int status = e.status();
        // Feign reports a status of 0 or below when there was no HTTP response
        if (status <= 0 || status == 408 || status == 429 || (status >= 502 && status <= 504)) {
            return new ServiceOutageException(system, system + " is unavailable: " + e.getMessage(), e);
        }
        if (status >= 500) {
            // The system is up but failed on this request, so the order itself may be the cause
            return new RetryableIntegrationException(system, system + " had an error: " + e.getMessage(), e);
        }
        return new NonRetryableIntegrationException(system, system + " rejected the request: " + e.getMessage(), e);
    }

    // Checked before any external call, so a bad order can't be left half-processed
    private void validate(Order order) {
        if (order == null) {
            throw new InvalidOrderException("Message has no order payload");
        }
        if (isBlank(order.getOrderId())) {
            throw new InvalidOrderException("Order has no orderId");
        }
        if (isBlank(order.getCustomerAddress())) {
            throw new InvalidOrderException("Order " + order.getOrderId() + " has no customerAddress");
        }
        if (order.getPackages() == null || order.getPackages().isEmpty()) {
            throw new InvalidOrderException("Order " + order.getOrderId() + " has no packages");
        }
        for (Package pkg : order.getPackages()) {
            if (pkg == null || isBlank(pkg.getPackageId())) {
                throw new InvalidOrderException("Order " + order.getOrderId() + " has a package without a packageId");
            }
        }
    }

    private void applyDefaults(Order order) {
        if (order.getCustomerId() == null) {
            order.setCustomerId("CUS-" + order.getOrderId());
        }
        if (order.getOrderDate() == null) {
            order.setOrderDate(Instant.now());
        }
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }
}
