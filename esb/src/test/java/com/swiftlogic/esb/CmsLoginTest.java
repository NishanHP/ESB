package com.swiftlogic.esb;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.swiftlogic.esb.Adaptor.CmsAdaptorClient;
import com.swiftlogic.esb.Adaptor.ServiceTokenProvider;
import com.swiftlogic.esb.Config.CmsConfig;
import com.swiftlogic.esb.Config.OAuthConfig;
import com.swiftlogic.esb.Exceptions.ServiceOutageException;
import com.swiftlogic.esb.cms.CmsCancelReason;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Uses real HTTP against a fake Keycloak and a fake CMS. */
class CmsLoginTest {

    private final AtomicInteger logins = new AtomicInteger();
    private final List<String> sentToCms = new CopyOnWriteArrayList<>();
    private volatile int keycloakStatus = 200;
    private volatile String refusedToken;
    private HttpServer server;
    private CmsAdaptorClient cms;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/token", exchange -> reply(exchange, keycloakStatus, "application/json",
                "{\"access_token\":\"token-%d\",\"token_type\":\"Bearer\",\"expires_in\":300}"
                        .formatted(logins.incrementAndGet())));
        server.createContext("/ws", exchange -> {
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            sentToCms.add(authorization);
            if (("Bearer " + refusedToken).equals(authorization)) {
                exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
                reply(exchange, 401, "application/json", "{}");
                return;
            }
            reply(exchange, 200, "text/xml", """
                    <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>
                    <CancelOrderResponse xmlns="http://swiftlogistics.com/cms/v1">
                    <orderId>O1</orderId><status>CANCELLED</status></CancelOrderResponse></s:Body></s:Envelope>""");
        });
        server.start();
        String url = "http://localhost:" + server.getAddress().getPort();

        var registrations = new InMemoryClientRegistrationRepository(ClientRegistration.withRegistrationId("esb")
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .clientId("esb").clientSecret("secret").tokenUri(url + "/token").build());
        var clients = new InMemoryOAuth2AuthorizedClientService(registrations);
        var tokens = new ServiceTokenProvider(new OAuthConfig().serviceClientManager(registrations, clients), clients);
        CmsConfig config = new CmsConfig();
        var marshaller = config.cmsMarshaller();
        marshaller.afterPropertiesSet();
        cms = new CmsAdaptorClient(config.cmsTemplate(marshaller, tokens, url + "/ws"), tokens);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void sendsTheTokenAndReusesIt() {
        cancelOrder();
        cancelOrder();

        assertThat(sentToCms).containsExactly("Bearer token-1", "Bearer token-1");
        assertThat(logins).hasValue(1);
    }

    @Test
    void refusedTokenIsReplacedOnTheNextTry() {
        refusedToken = "token-1";

        assertThatThrownBy(this::cancelOrder).isInstanceOf(ServiceOutageException.class);
        cancelOrder();

        assertThat(sentToCms).containsExactly("Bearer token-1", "Bearer token-2");
    }

    @Test
    void failedLoginIsAnOutageAndNothingIsSent() {
        for (int status : new int[]{401, 503}) {
            keycloakStatus = status;
            assertThatThrownBy(this::cancelOrder)
                    .isInstanceOf(ServiceOutageException.class).hasMessageContaining("Keycloak");
        }
        assertThat(sentToCms).isEmpty();
    }

    private void cancelOrder() {
        cms.cancelOrder("O1", CmsCancelReason.ORDER_FAILED);
    }

    private static void reply(HttpExchange exchange, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
