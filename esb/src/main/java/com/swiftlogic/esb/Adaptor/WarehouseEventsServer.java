package com.swiftlogic.esb.Adaptor;

import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;

/** Runs the gRPC server that the Go gateway calls. */
@Component
@Slf4j
public class WarehouseEventsServer implements SmartLifecycle {

    private final Server server;
    private volatile boolean running;

    public WarehouseEventsServer(WarehouseEventsService service,
                                 @Value("${esb.grpc.server.host}") String host,
                                 @Value("${esb.grpc.server.port}") int port) {
        this.server = NettyServerBuilder.forAddress(new InetSocketAddress(host, port)).addService(service).build();
    }

    @Override
    public void start() {
        try {
            server.start();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not start the gRPC server", e);
        }
        running = true;
        log.info("Listening for warehouse events on port {}", getPort());
    }

    @Override
    public void stop() {
        server.shutdown();
        try {
            if (!server.awaitTermination(5, TimeUnit.SECONDS)) {
                server.shutdownNow();
            }
        } catch (InterruptedException e) {
            server.shutdownNow();
            Thread.currentThread().interrupt();
        }
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    public int getPort() {
        return server.getPort();
    }
}
