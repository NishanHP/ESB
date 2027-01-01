package com.swiftlogic.esb.Adaptor;

import com.swiftlogic.esb.Models.IntegrationMessage;
import com.swiftlogic.esb.Models.OrderReadyEvent;
import com.swiftlogic.esb.Models.Package;
import com.swiftlogic.esb.grpc.OrderReadyRequest;
import com.swiftlogic.esb.grpc.OrderReadyResponse;
import com.swiftlogic.esb.grpc.WarehouseEventsGrpc;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Receives warehouse events from the Go gateway and stores them in Kafka.
 * It confirms an event only once Kafka has it. Otherwise the WMS sends the event again.
 */
@Component
@Slf4j
public class WarehouseEventsService extends WarehouseEventsGrpc.WarehouseEventsImplBase {

    private static final int TIMEOUT_SECONDS = 5;

    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final String orderReadyTopic;

    public WarehouseEventsService(KafkaTemplate<String, Object> kafkaTemplate,
                                  @Value("${esb.kafka.topics.order-ready}") String orderReadyTopic) {
        this.kafkaTemplate = kafkaTemplate;
        this.orderReadyTopic = orderReadyTopic;
    }

    @Override
    public void orderReady(OrderReadyRequest request, StreamObserver<OrderReadyResponse> response) {
        String orderId = request.getOrderId();
        if (orderId.isBlank() || request.getPackagesCount() == 0) {
            response.onError(Status.INVALID_ARGUMENT
                    .withDescription("order_id and packages are required").asRuntimeException());
            return;
        }
        List<Package> packages = request.getPackagesList().stream()
                .map(p -> new Package(p.getPackageId(), p.getWeightKg(), p.getDimensions()))
                .toList();
        try {
            kafkaTemplate.send(orderReadyTopic, orderId, IntegrationMessage.<OrderReadyEvent>builder()
                    .messageId(UUID.randomUUID().toString())
                    .correlationId(orderId)
                    .messageType("ORDER_READY")
                    .source("WMS")
                    .destination("ESB")
                    .timestamp(Instant.now())
                    .payload(new OrderReadyEvent(orderId, packages))
                    .build()).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.error("Could not store the order-ready event for order {}", orderId, e);
            response.onError(Status.UNAVAILABLE.withDescription("event was not stored").asRuntimeException());
            return;
        }
        log.info("Warehouse reported order {} as ready", orderId);
        response.onNext(OrderReadyResponse.getDefaultInstance());
        response.onCompleted();
    }
}
