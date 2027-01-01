package com.swiftlogic.esb.Config;

import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class GrpcConfig {

    // Plaintext, because the gateway runs next to the ESB. Use TLS if it ever moves to another network.
    @Bean(destroyMethod = "shutdownNow")
    public ManagedChannel wmsGatewayChannel(@Value("${esb.wms.gateway-address}") String address) {
        return ManagedChannelBuilder.forTarget(address).usePlaintext().build();
    }
}
