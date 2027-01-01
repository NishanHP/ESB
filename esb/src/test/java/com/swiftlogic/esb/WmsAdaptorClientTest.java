package com.swiftlogic.esb;

import com.swiftlogic.esb.Adaptor.WmsAdaptorClient;
import com.swiftlogic.esb.Exceptions.NonRetryableIntegrationException;
import com.swiftlogic.esb.Exceptions.RetryableIntegrationException;
import com.swiftlogic.esb.Exceptions.ServiceOutageException;
import com.swiftlogic.esb.Models.Order;
import com.swiftlogic.esb.Models.Package;
import com.swiftlogic.esb.grpc.AddPackagesRequest;
import com.swiftlogic.esb.grpc.AddPackagesResponse;
import com.swiftlogic.esb.grpc.CancelOrderRequest;
import com.swiftlogic.esb.grpc.CancelOrderResponse;
import com.swiftlogic.esb.grpc.WmsGatewayGrpc;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Talks to a fake gateway over real gRPC. */
class WmsAdaptorClientTest {

    private final FakeGateway gateway = new FakeGateway();
    private Server server;
    private ManagedChannel channel;
    private WmsAdaptorClient wms;

    @BeforeEach
    void start() throws IOException {
        server = ServerBuilder.forPort(0).addService(gateway).build().start();
        channel = ManagedChannelBuilder.forAddress("localhost", server.getPort()).usePlaintext().build();
        wms = new WmsAdaptorClient(channel);
    }

    @AfterEach
    void stop() {
        channel.shutdownNow();
        server.shutdownNow();
    }

    @Test
    void sendsTheWholeOrderInOneCall() {
        wms.addPackages(order());

        assertThat(gateway.received.getOrderId()).isEqualTo("O1");
        assertThat(gateway.received.getCustomerId()).isEqualTo("C1");
        assertThat(gateway.received.getPackagesList()).extracting("packageId").containsExactly("P1", "P2");
        assertThat(gateway.received.getPackages(0).getWeight()).isEqualTo(2.5);
        assertThat(gateway.received.getPackages(1).hasWeight()).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = Status.Code.class, names = {"UNAVAILABLE", "DEADLINE_EXCEEDED"})
    void outagesAreReportedAsOutages(Status.Code code) {
        gateway.answer = code.toStatus();
        assertThatThrownBy(() -> wms.addPackages(order())).isInstanceOf(ServiceOutageException.class);
    }

    @Test
    void refusalsAreNotRetried() {
        gateway.answer = Status.FAILED_PRECONDITION.withDescription("already packed");
        assertThatThrownBy(() -> wms.cancelOrder("O1"))
                .isInstanceOf(NonRetryableIntegrationException.class).hasMessageContaining("already packed");
    }

    @Test
    void otherErrorsAreRetriedButAreNotAnOutage() {
        gateway.answer = Status.INTERNAL;
        assertThatThrownBy(() -> wms.addPackages(order())).isExactlyInstanceOf(RetryableIntegrationException.class);
    }

    @Test
    void cancellingAnUnknownOrderIsFine() {
        gateway.answer = Status.NOT_FOUND;
        assertThatCode(() -> wms.cancelOrder("O1")).doesNotThrowAnyException();
    }

    @Test
    void stoppedGatewayIsAnOutage() {
        server.shutdownNow();
        assertThatThrownBy(() -> wms.cancelOrder("O1")).isInstanceOf(ServiceOutageException.class);
    }

    private static Order order() {
        return Order.builder().orderId("O1").customerId("C1").packages(List.of(
                Package.builder().packageId("P1").weight(2.5).build(),
                Package.builder().packageId("P2").build())).build();
    }

    private static class FakeGateway extends WmsGatewayGrpc.WmsGatewayImplBase {
        private volatile Status answer = Status.OK;
        private volatile AddPackagesRequest received;

        @Override
        public void addPackages(AddPackagesRequest request, StreamObserver<AddPackagesResponse> response) {
            received = request;
            reply(response, AddPackagesResponse.getDefaultInstance());
        }

        @Override
        public void cancelOrder(CancelOrderRequest request, StreamObserver<CancelOrderResponse> response) {
            reply(response, CancelOrderResponse.getDefaultInstance());
        }

        private <T> void reply(StreamObserver<T> response, T value) {
            if (!answer.isOk()) {
                response.onError(answer.asRuntimeException());
                return;
            }
            response.onNext(value);
            response.onCompleted();
        }
    }
}
