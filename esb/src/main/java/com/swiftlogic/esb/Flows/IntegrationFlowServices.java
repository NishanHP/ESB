package com.swiftlogic.esb.Flows;

import com.swiftlogic.esb.Adaptor.CmsAdaptorClient;
import com.swiftlogic.esb.Adaptor.RosAdaptorClient;
import com.swiftlogic.esb.Adaptor.WmsAdaptorClient;
import com.swiftlogic.esb.Exceptions.IntegrationException;
import com.swiftlogic.esb.Exceptions.InvalidOrderException;
import com.swiftlogic.esb.Exceptions.NonRetryableIntegrationException;
import com.swiftlogic.esb.Exceptions.RetryableIntegrationException;
import com.swiftlogic.esb.Models.IntegrationMessage;
import com.swiftlogic.esb.Models.Order;
import com.swiftlogic.esb.Models.OrderStatus;
import com.swiftlogic.esb.Models.Package;
import com.swiftlogic.esb.Models.PackageRequest;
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
import java.util.List;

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
     * Runs a new order through CMS, WMS and ROS.
     * Failures are thrown, never swallowed: the Kafka error handler decides whether to retry.
     * Not @Transactional, so each saga update commits before the next external call.
     */
    @ServiceActivator(inputChannel = "newOrderChannel")
    public void processNewOrder(IntegrationMessage<Order> message) {
        Order order = message.getPayload();
        validate(order);

        SagaState saga = openSaga(order.getOrderId());
        if (saga.getStatus() == SagaStatus.COMPLETED) {
            log.info("Skipping duplicate order {}: saga {} already completed", order.getOrderId(), saga.getSagaId());
            return;
        }

        applyDefaults(order);

        runStep(saga, SagaStep.CMS_ORDER_CREATED, "CMS", () -> {
            order.setStatus(OrderStatus.PROCESSING);
            cmsAdaptorClient.createOrder(order);
        });

        runStep(saga, SagaStep.WMS_ADD_PACKAGE, "WMS", () -> {
            order.setStatus(OrderStatus.IN_WAREHOUSE);
            packagesOf(order).forEach(pkg -> addPackageToWms(order, pkg));
        });

        runStep(saga, SagaStep.ROS_ADD_DELIVERY_POINTS, "ROS", () -> {
            order.setStatus(OrderStatus.ROUTE_PLANNED);
            rosAdaptorClient.addDeliveryPoints(RosRequest.builder()
                    .orderId(order.getOrderId())
                    .address(order.getCustomerAddress())
                    .build());
        });

        sagaOrchestrator.recordStepCompleted(saga.getSagaId(), SagaStep.COMPLETED);
        log.info("Order {} completed (saga {})", order.getOrderId(), saga.getSagaId());
    }

    // A replayed order must be fully undone before it runs again
    private SagaState openSaga(String orderId) {
        SagaState saga = sagaOrchestrator.getOrStartSaga(orderId);
        if (!saga.hasFailed()) {
            return saga;
        }
        if (!saga.isRolledBack() && !sagaCompensator.compensate(orderId)) {
            throw new RetryableIntegrationException("COMPENSATION",
                    "Order " + orderId + " can't restart until its earlier attempt is cancelled", null);
        }
        return sagaOrchestrator.restartSaga(orderId);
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
        boolean temporary = status <= 0 || status >= 500 || status == 408 || status == 429;
        return temporary
                ? new RetryableIntegrationException(system, system + " is unavailable: " + e.getMessage(), e)
                : new NonRetryableIntegrationException(system, system + " rejected the request: " + e.getMessage(), e);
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
        for (Package pkg : packagesOf(order)) {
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
        if (packagesOf(order).isEmpty()) {
            log.warn("Order {} has no packages for WMS", order.getOrderId());
        }
    }

    private void addPackageToWms(Order order, Package pkg) {
        wmsAdaptorClient.addPackageRequest(PackageRequest.builder()
                .packageId(pkg.getPackageId())
                .orderId(order.getOrderId())
                .weight(pkg.getWeight())
                .dimensions(pkg.getDimensions())
                .customerId(order.getCustomerId())
                .build());
    }

    private static List<Package> packagesOf(Order order) {
        return order.getPackages() == null ? List.of() : order.getPackages();
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }
}
