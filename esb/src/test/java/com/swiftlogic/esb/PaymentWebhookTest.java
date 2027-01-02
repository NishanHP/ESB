package com.swiftlogic.esb;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftlogic.esb.Adaptor.PaymentSignature;
import com.swiftlogic.esb.Adaptor.PaymentWebhookController;
import com.swiftlogic.esb.Config.KafkaConfig;
import com.swiftlogic.esb.Config.SecurityConfig;
import com.swiftlogic.esb.Models.IntegrationMessage;
import com.swiftlogic.esb.Models.PaymentEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Sends requests through the real security rules and controller. Only Kafka is mocked. */
class PaymentWebhookTest {

    private static final long NOW = 1798800000;
    private static final String SECRET = "secret";
    private static final String PAYMENT = """
            {"id":"pay_1","type":"payment.succeeded","orderId":"ORD-1","amount":253000,"currency":"LKR","card":"visa"}""";

    private final PaymentSignature signature =
            new PaymentSignature(SECRET, Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC));
    private KafkaTemplate<String, Object> kafka;
    private MockMvc http;

    @EnableWebMvc
    @EnableWebSecurity
    static class WebConfig {
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        kafka = mock(KafkaTemplate.class);
        when(kafka.send(anyString(), anyString(), any())).thenReturn(CompletableFuture.completedFuture(null));
        var mapper = new KafkaConfig().objectMapper();

        var context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(WebConfig.class, SecurityConfig.class);
        context.addBeanFactoryPostProcessor(beans -> beans.registerSingleton("webhook",
                new PaymentWebhookController(signature, mapper, kafka, "payment-events")));
        context.refresh();
        http = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void signedPaymentIsStoredInKafka() throws Exception {
        assertThat(send(PAYMENT, sign(PAYMENT, NOW))).isEqualTo(200);

        ArgumentCaptor<Object> message = ArgumentCaptor.forClass(Object.class);
        verify(kafka).send(eq("payment-events"), eq("ORD-1"), message.capture());
        assertThat(((IntegrationMessage<?>) message.getValue()).getPayload()).isEqualTo(
                new PaymentEvent("pay_1", "payment.succeeded", "ORD-1", new BigDecimal("253000"), "LKR"));
        // The Order API compares the amount as a number
        assertThat(new ObjectMapper().valueToTree(new PaymentEvent("p", "t", "o", new BigDecimal("1.5"), "LKR"))
                .get("amount").isNumber()).isTrue();
    }

    @Test
    void forgedChangedOrOldMessagesAreRefused() throws Exception {
        assertThat(send(PAYMENT, null)).isEqualTo(401);
        assertThat(send(PAYMENT, "t=" + NOW + ",v1=" + "0".repeat(64))).isEqualTo(401);
        assertThat(send(PAYMENT.replace("253000", "1"), sign(PAYMENT, NOW))).isEqualTo(401);
        assertThat(send(PAYMENT, sign(PAYMENT, NOW - 301))).isEqualTo(401);
        assertThat(send(PAYMENT, sign(PAYMENT, NOW + 301))).isEqualTo(401);
        verifyNoInteractions(kafka);
    }

    @Test
    void acceptsTheSignatureThatTheOrderApiMakes() {
        // The same example is in orderApi/test/payments.test.js
        assertThat(signature.isValid("t=1798800000,v1=f4e12b1c4843084be0f7c4af3eb19e808fde2a7d24d15f7b80d8ec2bc7fbebad",
                "{\"id\":\"p1\"}".getBytes(StandardCharsets.UTF_8))).isTrue();
    }

    @Test
    void unusableMessagesAreNotStored() throws Exception {
        for (String body : new String[]{"not json", "null", "{}", PAYMENT.replace("253000", "-1"), PAYMENT.replace("ORD-1", " ")}) {
            assertThat(send(body, sign(body, NOW))).as(body).isEqualTo(400);
        }
        String tooLarge = " ".repeat(64 * 1024 + 1);
        assertThat(send(tooLarge, sign(tooLarge, NOW))).isEqualTo(413);
        verifyNoInteractions(kafka);
    }

    @Test
    void otherEventsAreConfirmedButIgnored() throws Exception {
        String failed = "{\"id\":\"pay_2\",\"type\":\"payment.failed\",\"orderId\":\"ORD-1\"}";
        assertThat(send(failed, sign(failed, NOW))).isEqualTo(200);
        verifyNoInteractions(kafka);
    }

    @Test
    void asksTheGatewayToTryAgainWhenKafkaIsDown() throws Exception {
        when(kafka.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("Kafka is down")));
        assertThat(send(PAYMENT, sign(PAYMENT, NOW))).isEqualTo(503);
    }

    @Test
    void nothingElseIsOpen() throws Exception {
        assertThat(http.perform(get("/webhooks/payments")).andReturn().getResponse().getStatus()).isEqualTo(403);
        assertThat(http.perform(get("/login")).andReturn().getResponse().getStatus()).isEqualTo(403);
    }

    private int send(String body, String header) throws Exception {
        var request = post("/webhooks/payments").contentType("application/json").content(body);
        if (header != null) {
            request.header("x-payment-signature", header);
        }
        return http.perform(request).andReturn().getResponse().getStatus();
    }

    private static String sign(String body, long seconds) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] hmac = mac.doFinal((seconds + "." + body).getBytes(StandardCharsets.UTF_8));
        return "t=" + seconds + ",v1=" + HexFormat.of().formatHex(hmac);
    }
}
