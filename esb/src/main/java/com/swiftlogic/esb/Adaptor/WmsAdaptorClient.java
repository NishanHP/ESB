package com.swiftlogic.esb.Adaptor;

import com.swiftlogic.esb.Exceptions.IntegrationException;
import com.swiftlogic.esb.Exceptions.NonRetryableIntegrationException;
import com.swiftlogic.esb.Exceptions.RetryableIntegrationException;
import com.swiftlogic.esb.Exceptions.ServiceOutageException;
import com.swiftlogic.esb.Models.Order;
import com.swiftlogic.esb.Models.Package;
import com.swiftlogic.esb.grpc.AddPackagesRequest;
import com.swiftlogic.esb.grpc.CancelOrderRequest;
import com.swiftlogic.esb.grpc.PackageItem;
import com.swiftlogic.esb.grpc.WmsGatewayGrpc;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Calls the WMS through the Go gateway, which speaks the WMS's TCP protocol. */
@Component
@Slf4j
public class WmsAdaptorClient {

    private static final int TIMEOUT_SECONDS = 5;

    private final ManagedChannel channel;
    private final WmsGatewayGrpc.WmsGatewayBlockingStub gateway;

    public WmsAdaptorClient(ManagedChannel wmsGatewayChannel) {
        this.channel = wmsGatewayChannel;
        this.gateway = WmsGatewayGrpc.newBlockingStub(wmsGatewayChannel);
    }

    public void addPackages(Order order) {
        AddPackagesRequest.Builder request = AddPackagesRequest.newBuilder()
                .setOrderId(order.getOrderId())
                .setCustomerId(order.getCustomerId());
        for (Package pkg : order.getPackages()) {
            PackageItem.Builder item = PackageItem.newBuilder().setPackageId(pkg.getPackageId());
            if (pkg.getWeight() != null) {
                item.setWeight(pkg.getWeight());
            }
            if (pkg.getDimensions() != null) {
                item.setDimensions(pkg.getDimensions());
            }
            request.addPackages(item);
        }
        call(stub -> stub.addPackages(request.build()));
    }

    /** Cancels an order. An order the WMS doesn't know counts as cancelled. */
    public void cancelOrder(String orderId) {
        try {
            call(stub -> stub.cancelOrder(CancelOrderRequest.newBuilder().setOrderId(orderId).build()));
        } catch (NonRetryableIntegrationException e) {
            if (Status.fromThrowable(e).getCode() != Status.Code.NOT_FOUND) {
                throw e;
            }
            log.info("Order {} was not in WMS, nothing to cancel", orderId);
        }
    }

    private void call(Consumer<WmsGatewayGrpc.WmsGatewayBlockingStub> call) {
        try {
            call.accept(gateway.withDeadlineAfter(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        } catch (StatusRuntimeException e) {
            throw toIntegrationException(e);
        }
    }

    private IntegrationException toIntegrationException(StatusRuntimeException e) {
        return switch (e.getStatus().getCode()) {
            case UNAVAILABLE, DEADLINE_EXCEEDED, RESOURCE_EXHAUSTED -> {
                // gRPC waits longer and longer between reconnects. Our own retries decide the pace instead.
                channel.resetConnectBackoff();
                yield new ServiceOutageException("WMS", "WMS is unavailable: " + e.getMessage(), e);
            }
            case FAILED_PRECONDITION, INVALID_ARGUMENT, NOT_FOUND, UNIMPLEMENTED ->
                    new NonRetryableIntegrationException("WMS", "WMS rejected the request: " + e.getMessage(), e);
            default -> new RetryableIntegrationException("WMS", "WMS had an error: " + e.getMessage(), e);
        };
    }
}
