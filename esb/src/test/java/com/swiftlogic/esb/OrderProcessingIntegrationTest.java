package com.swiftlogic.esb;

import com.swiftlogic.esb.Adaptor.CmsAdaptorClient;
import com.swiftlogic.esb.Adaptor.RosAdaptorClient;
import com.swiftlogic.esb.Adaptor.WmsAdaptorClient;
import com.swiftlogic.esb.Interface.SagaStateRepository;
import com.swiftlogic.esb.Models.IntegrationMessage;
import com.swiftlogic.esb.Models.Order;
import com.swiftlogic.esb.Models.Package;
import com.swiftlogic.esb.Models.SagaState;
import com.swiftlogic.esb.Models.SagaStatus;
import com.swiftlogic.esb.Models.SagaStep;
import feign.FeignException;
import feign.Request;
import feign.Response;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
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

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** Sends real Kafka messages through the ESB. Only CMS, WMS and ROS are mocked. */
@SpringBootTest
@ActiveProfiles("test")
@EmbeddedKafka(partitions = 1)
@DirtiesContext
class OrderProcessingIntegrationTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    @Autowired private KafkaTemplate<String, Object> kafkaTemplate;
    @Autowired private SagaStateRepository sagas;
    @Autowired private EmbeddedKafkaBroker broker;
    @MockBean private CmsAdaptorClient cms;
    @MockBean private WmsAdaptorClient wms;
    @MockBean private RosAdaptorClient ros;

    @Test
    void duplicateOrderIsProcessedOnce() {
        String orderId = newOrderId();
        send(orderId, "1 Main St");
        send(orderId, "1 Main St");
        // Messages are handled in order, so once this one is done the duplicate was handled too
        String marker = newOrderId();
        send(marker, "1 Main St");

        awaitStatus(marker, SagaStatus.COMPLETED);
        assertThat(saga(orderId).getStatus()).isEqualTo(SagaStatus.COMPLETED);
        verify(cms, times(2)).createOrder(any()); // one for the order, one for the marker
        verify(ros, times(2)).addDeliveryPoints(any());
    }

    @Test
    void temporaryFailureResumesAtTheFailedStep() {
        FeignException unavailable = feignError(503);
        doThrow(unavailable).doNothing().when(wms).addPackageRequest(any());

        String orderId = newOrderId();
        send(orderId, "1 Main St");

        awaitStatus(orderId, SagaStatus.COMPLETED);
        verify(cms, times(1)).createOrder(any());
        verify(wms, times(2)).addPackageRequest(any());
    }

    @Test
    void permanentFailureIsDeadLetteredWithoutRetry() {
        doThrow(feignError(422)).when(wms).addPackageRequest(any());

        String orderId = newOrderId();
        send(orderId, "1 Main St");

        awaitDeadLetter(orderId);
        assertThat(saga(orderId).getFailedStep()).isEqualTo("WMS");
        verify(wms, times(1)).addPackageRequest(any());
        verify(ros, never()).addDeliveryPoints(any());
    }

    @Test
    void cmsFailureCancelsOnlyCms() {
        doThrow(feignError(422)).when(cms).createOrder(any());

        String orderId = newOrderId();
        send(orderId, "1 Main St");

        awaitDeadLetter(orderId);
        assertRolledBack(orderId);
        verify(cms).cancelOrder(orderId);
        verify(wms, never()).removePackage(any());
        verify(ros, never()).removeDeliveryPoints(any());
    }

    @Test
    void wmsFailureCancelsWmsThenCms() {
        doThrow(feignError(422)).when(wms).addPackageRequest(any());

        String orderId = newOrderId();
        send(orderId, "1 Main St");

        awaitDeadLetter(orderId);
        assertRolledBack(orderId);
        InOrder inOrder = inOrder(cms, wms);
        inOrder.verify(wms).removePackage(orderId);
        inOrder.verify(cms).cancelOrder(orderId);
        verify(ros, never()).removeDeliveryPoints(any());
    }

    @Test
    void rosFailureCancelsEverythingInReverse() {
        doThrow(feignError(422)).when(ros).addDeliveryPoints(any());

        String orderId = newOrderId();
        send(orderId, "1 Main St");

        awaitDeadLetter(orderId);
        assertRolledBack(orderId);
        InOrder inOrder = inOrder(cms, wms, ros);
        inOrder.verify(ros).removeDeliveryPoints(orderId);
        inOrder.verify(wms).removePackage(orderId);
        inOrder.verify(cms).cancelOrder(orderId);
    }

    @Test
    void cancellingSomethingThatIsNotThereCountsAsUndone() {
        doThrow(feignError(422)).when(wms).addPackageRequest(any());
        doThrow(feignError(404)).when(wms).removePackage(any());

        String orderId = newOrderId();
        send(orderId, "1 Main St");

        awaitDeadLetter(orderId);
        assertRolledBack(orderId);
    }

    @Test
    void replayAfterRollbackRunsEveryStepAgain() {
        doThrow(feignError(422)).doNothing().when(ros).addDeliveryPoints(any());

        String orderId = newOrderId();
        send(orderId, "1 Main St");
        awaitDeadLetter(orderId);
        send(orderId, "1 Main St");

        awaitStatus(orderId, SagaStatus.COMPLETED);
        assertThat(saga(orderId).getFailedAt()).isNull();
        verify(cms, times(2)).createOrder(any());
        verify(wms, times(2)).addPackageRequest(any());
        verify(ros, times(2)).addDeliveryPoints(any());
    }

    @Test
    void failedCancelDoesNotStopTheOthersAndIsFinishedOnReplay() {
        doThrow(feignError(422)).doNothing().when(ros).addDeliveryPoints(any());
        doThrow(feignError(503)).doNothing().when(wms).removePackage(any());

        String orderId = newOrderId();
        send(orderId, "1 Main St");
        awaitDeadLetter(orderId);
        assertThat(saga(orderId).getStatus()).isEqualTo(SagaStatus.WMS_COMPENSATION_FAILED);
        verify(cms, times(1)).cancelOrder(orderId);

        send(orderId, "1 Main St");
        awaitStatus(orderId, SagaStatus.COMPLETED);
        InOrder inOrder = inOrder(cms, wms);
        inOrder.verify(cms).createOrder(any());
        inOrder.verify(wms, times(2)).removePackage(orderId);
        inOrder.verify(cms).createOrder(any());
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

        awaitStatus(orderId, SagaStatus.COMPLETED);
        awaitDeadLetter(text);
    }

    private void send(String orderId, String address) {
        Order order = Order.builder()
                .orderId(orderId)
                .customerAddress(address)
                .packages(List.of(Package.builder().packageId("PKG1").weight(2.5).build()))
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
        var props = KafkaTestUtils.consumerProps(UUID.randomUUID().toString(), "false", broker);
        props.put("auto.offset.reset", "earliest");
        try (Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<>(
                props, new StringDeserializer(), new StringDeserializer()).createConsumer()) {
            consumer.subscribe(List.of("new-order.dlt"));
            await().atMost(TIMEOUT).until(() ->
                    StreamSupport.stream(consumer.poll(Duration.ofMillis(500)).spliterator(), false)
                            .anyMatch(record -> record.value().contains(text)));
        }
    }

    private static String newOrderId() {
        return "ORD-" + UUID.randomUUID();
    }

    private static FeignException feignError(int status) {
        Request request = Request.create(
                Request.HttpMethod.POST, "http://test", Map.of(), null, StandardCharsets.UTF_8, null);
        return FeignException.errorStatus("test", Response.builder().status(status).request(request).build());
    }
}
