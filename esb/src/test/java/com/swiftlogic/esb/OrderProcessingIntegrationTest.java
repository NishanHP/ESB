package com.swiftlogic.esb;

import com.jayway.jsonpath.JsonPath;
import com.swiftlogic.esb.Adaptor.CmsAdaptorClient;
import com.swiftlogic.esb.Adaptor.RosAdaptorClient;
import com.swiftlogic.esb.Adaptor.WmsAdaptorClient;
import com.swiftlogic.esb.Adaptor.WarehouseEventsServer;
import com.swiftlogic.esb.Exceptions.IntegrationException;
import com.swiftlogic.esb.Exceptions.NonRetryableIntegrationException;
import com.swiftlogic.esb.Exceptions.ServiceOutageException;
import com.swiftlogic.esb.Interface.OutboxRepository;
import com.swiftlogic.esb.Interface.SagaStateRepository;
import com.swiftlogic.esb.Models.Address;
import com.swiftlogic.esb.Models.CancelOrderRequest;
import com.swiftlogic.esb.Models.DeliveryDetails;
import com.swiftlogic.esb.Models.IntegrationMessage;
import com.swiftlogic.esb.Models.Order;
import com.swiftlogic.esb.Models.OrderItem;
import com.swiftlogic.esb.Models.OrderReadyEvent;
import com.swiftlogic.esb.Models.Package;
import com.swiftlogic.esb.Models.Recipient;
import com.swiftlogic.esb.Models.RosRequest;
import com.swiftlogic.esb.Models.SagaState;
import com.swiftlogic.esb.Models.SagaStatus;
import com.swiftlogic.esb.Models.SagaStep;
import com.swiftlogic.esb.Orchestrator.SagaCompensator;
import com.swiftlogic.esb.cms.CmsCancelReason;
import com.swiftlogic.esb.grpc.OrderReadyRequest;
import com.swiftlogic.esb.grpc.PackedParcel;
import com.swiftlogic.esb.grpc.WarehouseEventsGrpc;
import feign.FeignException;
import feign.Request;
import feign.Response;
import org.apache.kafka.common.serialization.StringDeserializer;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.stubbing.Stubber;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Sends real Kafka messages through the ESB. Only CMS, WMS and ROS are mocked. */
@SpringBootTest
@ActiveProfiles("test")
@EmbeddedKafka(partitions = 1)
@DirtiesContext
class OrderProcessingIntegrationTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final DeliveryDetails DELIVERY = new DeliveryDetails(
            new Recipient("Kamal", "0770000000"), new Address("1 Main St", "Matara", "81000"));
    private static final Package PARCEL = new Package("P1", 2.5, "40x30x10");

    @Autowired private KafkaTemplate<String, Object> kafkaTemplate;
    @Autowired private SagaStateRepository sagas;
    @Autowired private OutboxRepository outbox;
    @Autowired private SagaCompensator compensator;
    @Autowired private WarehouseEventsServer warehouseEvents;
    @Autowired private EmbeddedKafkaBroker broker;
    @MockBean private CmsAdaptorClient cms;
    @MockBean private WmsAdaptorClient wms;
    @MockBean private RosAdaptorClient ros;

    @BeforeEach
    void cmsKnowsEveryOrder() {
        when(cms.getDeliveryDetails(any())).thenReturn(DELIVERY);
    }

    @Test
    void newOrderIsPlacedAndThenWaitsForTheWarehouse() {
        String orderId = place();

        verify(cms).createOrder(any());
        verify(wms).addOrder(any());
        verify(ros, never()).addDeliveryPoints(any());
        assertThat(saga(orderId).getCompletedAt()).isNull();
    }

    @Test
    void readyOrderIsRoutedToTheAddressInCms() {
        String orderId = place();
        DeliveryDetails newDelivery = new DeliveryDetails(
                new Recipient("Nimal", "0710000000"), new Address("2 New St", "Kandy", null));
        when(cms.getDeliveryDetails(orderId)).thenReturn(newDelivery);
        ready(orderId);

        awaitStatus(orderId, SagaStatus.COMPLETED);
        ArgumentCaptor<RosRequest> request = ArgumentCaptor.forClass(RosRequest.class);
        verify(ros).addDeliveryPoints(request.capture());
        assertThat(request.getValue().getOrderId()).isEqualTo(orderId);
        assertThat(request.getValue().getAddress()).isEqualTo(newDelivery.address());
        assertThat(request.getValue().getRecipient()).isEqualTo(newDelivery.recipient());
        assertThat(request.getValue().getPackages()).containsExactly(PARCEL);
    }

    @Test
    void warehouseReportsReadyOrdersOverGrpc() {
        ManagedChannel channel = ManagedChannelBuilder.forAddress("localhost", warehouseEvents.getPort())
                .usePlaintext().build();
        try {
            var gateway = WarehouseEventsGrpc.newBlockingStub(channel);
            String orderId = place();

            gateway.orderReady(OrderReadyRequest.newBuilder().setOrderId(orderId)
                    .addPackages(PackedParcel.newBuilder().setPackageId("P1").setWeightKg(2.5).setDimensions("40x30x10"))
                    .build());
            awaitStatus(orderId, SagaStatus.COMPLETED);

            assertThatThrownBy(() -> gateway.orderReady(OrderReadyRequest.newBuilder().setOrderId(orderId).build()))
                    .satisfies(e -> assertThat(Status.fromThrowable(e).getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT));
        } finally {
            channel.shutdownNow();
        }
    }

    @Test
    void customersAreToldAboutEachChange() {
        String delivered = place();
        ready(delivered);
        assertThat(awaitStatusEvents(delivered, 3)).containsExactly("PLACED", "PACKED", "DELIVERY_PLANNED");

        failRos(422, 1);
        String held = place();
        ready(held);
        assertThat(awaitStatusEvents(held, 3)).containsExactly("PLACED", "PACKED", "ON_HOLD");

        doThrow(wmsRejected()).when(wms).addOrder(any());
        String cancelled = newOrderId();
        send(cancelled, "1 Main St");
        assertThat(awaitStatusEvents(cancelled, 1)).containsExactly("CANCELLED");

        String rejected = newOrderId();
        send(rejected, null);
        assertThat(awaitStatusEvents(rejected, 1)).containsExactly("REJECTED");
        await().atMost(TIMEOUT).untilAsserted(() -> assertThat(outbox.count()).isZero());
    }

    @Test
    void duplicateMessagesAreProcessedOnce() {
        String orderId = place();
        send(orderId, "1 Main St");
        String marker = place(); // messages are handled in order, so the duplicate is done too
        verify(cms, times(2)).createOrder(any());

        ready(orderId);
        ready(orderId);
        ready(marker);
        awaitStatus(marker, SagaStatus.COMPLETED);
        verify(ros, times(2)).addDeliveryPoints(any());
    }

    @Test
    void rosOutageIsRetriedUntilItEndsAndNeverCancels() {
        // Five attempts, one more than an ordinary failure gets
        failRos(503, 4);

        String orderId = place();
        ready(orderId);

        awaitStatus(orderId, SagaStatus.COMPLETED);
        verify(ros, times(5)).addDeliveryPoints(any());
        assertNothingCancelled();
    }

    @Test
    void orderRejectedByRosIsHeldAndCanBeResent() {
        failRos(422, 1);

        String orderId = place();
        ready(orderId);
        awaitDeadLetter("order-ready.dlt", orderId);
        assertThat(saga(orderId).getStatus()).isEqualTo(SagaStatus.ROS_ON_HOLD);
        assertThat(saga(orderId).getErrorMessage()).contains("422");
        assertNothingCancelled();

        ready(orderId);
        awaitStatus(orderId, SagaStatus.COMPLETED);
        assertThat(saga(orderId).getErrorMessage()).isNull();
    }

    @Test
    void readyOrderWaitsForCmsToComeBack() {
        when(cms.getDeliveryDetails(any()))
                .thenThrow(new ServiceOutageException("CMS", "CMS is unavailable", null))
                .thenReturn(DELIVERY);

        String orderId = place();
        ready(orderId);

        awaitStatus(orderId, SagaStatus.COMPLETED);
        assertNothingCancelled();
    }

    @Test
    void readyOrderThatCmsRefusesIsHeld() {
        when(cms.getDeliveryDetails(any())).thenThrow(cmsRejected());

        String orderId = place();
        ready(orderId);

        awaitDeadLetter("order-ready.dlt", orderId);
        assertThat(saga(orderId).getStatus()).isEqualTo(SagaStatus.ROS_ON_HOLD);
        assertThat(saga(orderId).getFailedStep()).isEqualTo("CMS");
        verify(ros, never()).addDeliveryPoints(any());
        assertNothingCancelled();
    }

    @Test
    void orderThatKeepsBreakingRosDoesNotBlockTheNextOne() {
        failRos(500, 4);

        String broken = place();
        String next = place();
        ready(broken);
        ready(next);

        awaitStatus(next, SagaStatus.COMPLETED);
        assertThat(saga(broken).getStatus()).isEqualTo(SagaStatus.ROS_ON_HOLD);
        assertNothingCancelled();
    }

    @Test
    void brokenDuplicateDoesNotCancelAPlacedOrder() {
        String orderId = place();
        send(orderId, null);

        awaitDeadLetter(orderId);
        assertThat(saga(orderId).getStatus()).isEqualTo(SagaStatus.WMS_ADD_PACKAGE);
        assertNothingCancelled();
    }

    @Test
    void readyMessageForAnUnknownOrCancelledOrderIsDeadLettered() {
        String unknown = newOrderId();
        ready(unknown);
        awaitDeadLetter("order-ready.dlt", unknown);

        doThrow(wmsRejected()).when(wms).addOrder(any());
        String cancelled = newOrderId();
        send(cancelled, "1 Main St");
        awaitDeadLetter(cancelled);
        ready(cancelled);
        awaitDeadLetter("order-ready.dlt", cancelled);

        assertRolledBack(cancelled);
        verify(ros, never()).addDeliveryPoints(any());
    }

    @Test
    void temporaryFailureResumesAtTheFailedStep() {
        doThrow(wmsDown()).doNothing().when(wms).addOrder(any());

        String orderId = newOrderId();
        send(orderId, "1 Main St");

        awaitStatus(orderId, SagaStatus.WMS_ADD_PACKAGE);
        verify(cms, times(1)).createOrder(any());
        verify(wms, times(2)).addOrder(any());
    }

    @Test
    void permanentFailureIsDeadLetteredWithoutRetry() {
        doThrow(wmsRejected()).when(wms).addOrder(any());

        String orderId = newOrderId();
        send(orderId, "1 Main St");

        awaitDeadLetter(orderId);
        assertThat(saga(orderId).getFailedStep()).isEqualTo("WMS");
        verify(wms, times(1)).addOrder(any());
        verify(ros, never()).addDeliveryPoints(any());
    }

    @Test
    void cmsFailureCancelsOnlyCms() {
        doThrow(cmsRejected()).when(cms).createOrder(any());

        String orderId = newOrderId();
        send(orderId, "1 Main St");

        awaitDeadLetter(orderId);
        assertRolledBack(orderId);
        verify(cms).cancelOrder(orderId, CmsCancelReason.ORDER_FAILED);
        verify(wms, never()).cancelOrder(any());
        verify(ros, never()).removeDeliveryPoints(any());
    }

    @Test
    void wmsFailureCancelsWmsThenCms() {
        doThrow(wmsRejected()).when(wms).addOrder(any());

        String orderId = newOrderId();
        send(orderId, "1 Main St");

        awaitDeadLetter(orderId);
        assertRolledBack(orderId);
        InOrder inOrder = inOrder(cms, wms);
        inOrder.verify(wms).cancelOrder(orderId);
        inOrder.verify(cms).cancelOrder(orderId, CmsCancelReason.ORDER_FAILED);
        verify(ros, never()).removeDeliveryPoints(any());
    }

    @Test
    void replayAfterRollbackRunsEveryStepAgain() {
        doThrow(wmsRejected()).doNothing().when(wms).addOrder(any());

        String orderId = newOrderId();
        send(orderId, "1 Main St");
        awaitDeadLetter(orderId);
        send(orderId, "1 Main St");

        awaitStatus(orderId, SagaStatus.WMS_ADD_PACKAGE);
        assertThat(saga(orderId).getFailedAt()).isNull();
        verify(cms, times(2)).createOrder(any());
        verify(wms, times(2)).addOrder(any());
    }

    @Test
    void failedCancelDoesNotStopTheOthersAndIsFinishedOnReplay() {
        doThrow(wmsRejected()).doNothing().when(wms).addOrder(any());
        doThrow(wmsDown()).doNothing().when(wms).cancelOrder(any());

        String orderId = newOrderId();
        send(orderId, "1 Main St");
        awaitDeadLetter(orderId);
        assertThat(saga(orderId).getStatus()).isEqualTo(SagaStatus.WMS_COMPENSATION_FAILED);
        verify(cms, times(1)).cancelOrder(orderId, CmsCancelReason.ORDER_FAILED);

        send(orderId, "1 Main St");
        awaitStatus(orderId, SagaStatus.WMS_ADD_PACKAGE);
        InOrder inOrder = inOrder(cms, wms);
        inOrder.verify(cms).createOrder(any());
        inOrder.verify(wms, times(2)).cancelOrder(orderId);
        inOrder.verify(cms).createOrder(any());
    }

    @Test
    void retryJobFinishesAFailedRollbackOnceItIsDue() throws InterruptedException {
        String orderId = failWithBrokenWmsCancel(1);
        SagaState failed = saga(orderId);
        assertThat(failed.getCompensationAttempts()).isEqualTo(1);
        assertThat(failed.getNextCompensationAt()).isAfter(LocalDateTime.now().plusSeconds(30));

        Thread.sleep(2500); // the job runs every second in tests, but this order isn't due yet
        verify(wms, times(1)).cancelOrder(orderId);

        updateSaga(orderId, saga -> saga.setNextCompensationAt(LocalDateTime.now()));
        awaitStatus(orderId, SagaStatus.CMS_COMPENSATED);
        assertRolledBack(orderId);
        assertThat(saga(orderId).getNextCompensationAt()).isNull();
        verify(wms, times(2)).cancelOrder(orderId);
    }

    @Test
    void retryJobWaitsLongerAfterEachFailure() {
        String orderId = failWithBrokenWmsCancel(2);

        updateSaga(orderId, saga -> saga.setNextCompensationAt(LocalDateTime.now()));

        await().atMost(TIMEOUT).untilAsserted(() ->
                assertThat(saga(orderId).getCompensationAttempts()).isEqualTo(2));
        assertThat(saga(orderId).getStatus()).isEqualTo(SagaStatus.WMS_COMPENSATION_FAILED);
        assertThat(saga(orderId).getNextCompensationAt()).isAfter(LocalDateTime.now().plusSeconds(90));
    }

    @Test
    void onlyOneRollbackRunsAtATime() throws InterruptedException {
        String orderId = failWithBrokenWmsCancel(1);
        updateSaga(orderId, saga -> {
            saga.setNextCompensationAt(LocalDateTime.now());
            saga.setCompensationLockedUntil(LocalDateTime.now().plusMinutes(5));
        });

        assertThat(compensator.compensate(orderId)).isFalse();
        Thread.sleep(2500); // the job must skip it too
        verify(wms, times(1)).cancelOrder(orderId);

        // An expired lock, as left by a crash, no longer blocks the job
        updateSaga(orderId, saga -> saga.setCompensationLockedUntil(LocalDateTime.now().minusSeconds(1)));
        awaitStatus(orderId, SagaStatus.CMS_COMPENSATED);
    }

    @Test
    void customerCanCancelAnOrderThatIsNotPacked() {
        String orderId = place();
        cancel(orderId);

        awaitStatus(orderId, SagaStatus.CMS_COMPENSATED);
        verify(cms).cancelOrder(orderId, CmsCancelReason.CUSTOMER_REQUEST);
        assertThat(awaitStatusEvents(orderId, 2)).containsExactly("PLACED", "CANCELLED");

        // Neither a repeat nor a replay of the order changes that
        cancel(orderId);
        send(orderId, "1 Main St");
        place();
        verify(cms, times(2)).createOrder(any()); // this order and the last one
        assertRolledBack(orderId);
    }

    @Test
    void warehouseDecidesWhetherAnOrderIsAlreadyPacked() {
        doThrow(wmsRejected()).when(wms).cancelOrder(any());
        String orderId = place();
        cancel(orderId);
        verify(wms, timeout(TIMEOUT.toMillis())).cancelOrder(orderId);

        ready(orderId); // the message was still on its way
        awaitStatus(orderId, SagaStatus.COMPLETED);
        assertThat(awaitStatusEvents(orderId, 3)).containsExactly("PLACED", "PACKED", "DELIVERY_PLANNED");

        cancel(orderId);
        awaitCancellationsHandled();
        assertThat(saga(orderId).getStatus()).isEqualTo(SagaStatus.COMPLETED);
        verify(wms, times(1)).cancelOrder(orderId);
        verify(cms, never()).cancelOrder(eq(orderId), any());
    }

    @Test
    void cancellationThatOvertakesItsOrderStopsIt() {
        String orderId = newOrderId();
        cancel(orderId);
        awaitStatus(orderId, SagaStatus.CMS_COMPENSATED);

        send(orderId, "1 Main St");
        place(); // messages are handled in order, so the cancelled one is done too
        verify(cms, times(1)).createOrder(any());
        assertThat(awaitStatusEvents(orderId, 1)).containsExactly("CANCELLED");
    }

    @Test
    void cancellationWaitsUntilTheOrderIsPlaced() {
        doThrow(wmsDown()).doThrow(wmsDown()).doNothing().when(wms).addOrder(any());
        String orderId = newOrderId();
        send(orderId, "1 Main St");
        awaitStatus(orderId, SagaStatus.CMS_ORDER_CREATED);
        cancel(orderId);

        awaitStatus(orderId, SagaStatus.CMS_COMPENSATED);
        assertThat(awaitStatusEvents(orderId, 2)).containsExactly("PLACED", "CANCELLED");
    }

    @Test
    void cancellationSurvivesAnOutage() {
        // Five attempts, one more than an ordinary failure gets
        doThrow(wmsDown(), wmsDown(), wmsDown(), wmsDown()).doNothing().when(wms).cancelOrder(any());
        String orderId = place();
        cancel(orderId);

        awaitStatus(orderId, SagaStatus.CMS_COMPENSATED);
        verify(cms).cancelOrder(orderId, CmsCancelReason.CUSTOMER_REQUEST);
    }

    @Test
    void invalidOrderIsDeadLetteredBeforeAnyCall() {
        String orderId = newOrderId();
        send(orderId, null);

        awaitDeadLetter(orderId);
        verify(cms, never()).createOrder(any());
        assertThat(sagas.findByOrderId(orderId)).isEmpty();
    }

    @Test
    void unreadableMessageDoesNotBlockLaterOrders() {
        String text = "not json " + UUID.randomUUID();
        kafkaTemplate.send("new-order", text.getBytes(StandardCharsets.UTF_8));
        String orderId = newOrderId();
        send(orderId, "1 Main St");

        awaitStatus(orderId, SagaStatus.WMS_ADD_PACKAGE);
        awaitDeadLetter(text);
    }

    /** Sends an order that WMS rejects and whose WMS cancel fails the given number of times. */
    private String failWithBrokenWmsCancel(int failures) {
        doThrow(wmsRejected()).when(wms).addOrder(any());
        Stubber cancel = doThrow(wmsDown());
        for (int i = 1; i < failures; i++) {
            cancel = cancel.doThrow(wmsDown());
        }
        cancel.doNothing().when(wms).cancelOrder(any());

        String orderId = newOrderId();
        send(orderId, "1 Main St");
        awaitDeadLetter(orderId);
        assertThat(saga(orderId).getStatus()).isEqualTo(SagaStatus.WMS_COMPENSATION_FAILED);
        return orderId;
    }

    private void failRos(int status, int times) {
        Stubber calls = doThrow(feignError(status));
        for (int i = 1; i < times; i++) {
            calls = calls.doThrow(feignError(status));
        }
        calls.doNothing().when(ros).addDeliveryPoints(any());
    }

    /** Places an order and waits until it is with the warehouse. */
    private String place() {
        String orderId = newOrderId();
        send(orderId, "1 Main St");
        awaitStatus(orderId, SagaStatus.WMS_ADD_PACKAGE);
        return orderId;
    }

    private void ready(String orderId) {
        kafkaTemplate.send("order-ready", orderId, IntegrationMessage.<OrderReadyEvent>builder()
                .correlationId(orderId)
                .payload(new OrderReadyEvent(orderId, List.of(PARCEL)))
                .build());
    }

    private void cancel(String orderId) {
        kafkaTemplate.send("order-cancellations", orderId, IntegrationMessage.<CancelOrderRequest>builder()
                .correlationId(orderId)
                .payload(new CancelOrderRequest(orderId))
                .build());
    }

    /** Cancellations are handled in order, so once this one is done, the earlier ones are too. */
    private void awaitCancellationsHandled() {
        String marker = newOrderId();
        cancel(marker);
        awaitStatus(marker, SagaStatus.CMS_COMPENSATED);
    }

    private void assertNothingCancelled() {
        verify(cms, never()).cancelOrder(any(), any());
        verify(wms, never()).cancelOrder(any());
        verify(ros, never()).removeDeliveryPoints(any());
    }

    private void updateSaga(String orderId, Consumer<SagaState> change) {
        SagaState saga = saga(orderId);
        change.accept(saga);
        sagas.save(saga);
    }

    private void send(String orderId, String street) {
        Order order = Order.builder()
                .orderId(orderId)
                .recipient(DELIVERY.recipient())
                .deliveryAddress(street == null ? null : new Address(street, "Matara", "81000"))
                .items(List.of(new OrderItem("LAPTOP-1", "Laptop", 1, new BigDecimal("250000.00"))))
                .totalAmount(new BigDecimal("250000.00"))
                .currency("LKR")
                .build();
        kafkaTemplate.send("new-order", orderId, IntegrationMessage.<Order>builder()
                .messageId(UUID.randomUUID().toString())
                .correlationId(orderId)
                .payload(order)
                .build());
    }

    private SagaState saga(String orderId) {
        return sagas.findByOrderId(orderId).orElseThrow();
    }

    private void assertRolledBack(String orderId) {
        assertThat(saga(orderId).getStatus()).isEqualTo(SagaStatus.CMS_COMPENSATED);
        assertThat(saga(orderId).getCurrentStep()).isEqualTo(SagaStep.STARTED);
    }

    private void awaitStatus(String orderId, SagaStatus status) {
        await().atMost(TIMEOUT).untilAsserted(() ->
                assertThat(sagas.findByOrderId(orderId)).map(SagaState::getStatus).contains(status));
    }

    private void awaitDeadLetter(String text) {
        awaitDeadLetter("new-order.dlt", text);
    }

    private void awaitDeadLetter(String topic, String text) {
        var props = KafkaTestUtils.consumerProps(UUID.randomUUID().toString(), "false", broker);
        props.put("auto.offset.reset", "earliest");
        try (var consumer = new DefaultKafkaConsumerFactory<String, String>(
                props, new StringDeserializer(), new StringDeserializer()).createConsumer()) {
            consumer.subscribe(List.of(topic));
            await().atMost(TIMEOUT).until(() ->
                    StreamSupport.stream(consumer.poll(Duration.ofMillis(500)).spliterator(), false)
                            .anyMatch(record -> record.value().contains(text)));
        }
    }

    /** Reads the order-status topic until the order has this many events. */
    private List<String> awaitStatusEvents(String orderId, int count) {
        var props = KafkaTestUtils.consumerProps(UUID.randomUUID().toString(), "false", broker);
        props.put("auto.offset.reset", "earliest");
        List<String> statuses = new ArrayList<>();
        try (var consumer = new DefaultKafkaConsumerFactory<String, String>(
                props, new StringDeserializer(), new StringDeserializer()).createConsumer()) {
            consumer.subscribe(List.of("order-status"));
            await().atMost(TIMEOUT).until(() -> {
                consumer.poll(Duration.ofMillis(500)).forEach(record -> {
                    if (orderId.equals(record.key())) {
                        statuses.add(JsonPath.read(record.value(), "$.payload.status"));
                        Instant.parse(JsonPath.read(record.value(), "$.payload.occurredAt")); // other languages can read it
                    }
                });
                return statuses.size() >= count;
            });
        }
        return statuses;
    }

    private static String newOrderId() {
        return "ORD-" + UUID.randomUUID();
    }

    private static IntegrationException cmsRejected() {
        return new NonRetryableIntegrationException("CMS", "CMS rejected the request", null);
    }

    private static IntegrationException wmsDown() {
        return new ServiceOutageException("WMS", "WMS is unavailable", null);
    }

    private static IntegrationException wmsRejected() {
        return new NonRetryableIntegrationException("WMS", "WMS rejected the request", null);
    }

    private static FeignException feignError(int status) {
        Request request = Request.create(
                Request.HttpMethod.POST, "http://test", Map.of(), null, StandardCharsets.UTF_8, null);
        return FeignException.errorStatus("test", Response.builder().status(status).request(request).build());
    }
}
