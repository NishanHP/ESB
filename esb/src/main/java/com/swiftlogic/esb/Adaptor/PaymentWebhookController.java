package com.swiftlogic.esb.Adaptor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.swiftlogic.esb.Models.IntegrationMessage;
import com.swiftlogic.esb.Models.PaymentEvent;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

/**
 * Receives payments from the payment gateway and stores them in Kafka. It answers 200 only once Kafka has one.
 * On any other answer the gateway sends it again, so receivers must accept the same event twice.
 */
@RestController
@Slf4j
public class PaymentWebhookController {

    private static final int MAX_BYTES = 64 * 1024;
    private static final int TIMEOUT_SECONDS = 5;

    private final PaymentSignature signature;
    private final ObjectMapper objectMapper;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final String topic;

    public PaymentWebhookController(PaymentSignature signature, ObjectMapper objectMapper,
                                    KafkaTemplate<String, Object> kafkaTemplate,
                                    @Value("${esb.kafka.topics.payment-events}") String topic) {
        this.signature = signature;
        this.objectMapper = objectMapper;
        this.kafkaTemplate = kafkaTemplate;
        this.topic = topic;
    }

    @PostMapping("/webhooks/payments")
    public ResponseEntity<Void> paymentReported(
            @RequestHeader(name = "x-payment-signature", required = false) String header,
            HttpServletRequest request) throws IOException {
        // The signature covers the exact bytes, so they are checked before anything reads them as JSON
        byte[] body = request.getInputStream().readNBytes(MAX_BYTES + 1);
        if (body.length > MAX_BYTES) {
            return answer(HttpStatus.PAYLOAD_TOO_LARGE);
        }
        if (!signature.isValid(header, body)) {
            log.warn("Refused a payment message without a valid signature");
            return answer(HttpStatus.UNAUTHORIZED);
        }

        PaymentEvent event = read(body);
        if (event == null || event.type() == null) {
            return answer(HttpStatus.BAD_REQUEST);
        }
        if (!PaymentEvent.SUCCEEDED.equals(event.type())) {
            log.info("Ignored payment event {} of type {}", event.id(), event.type());
            return answer(HttpStatus.OK); // otherwise the gateway keeps sending it
        }
        if (!event.isComplete()) {
            return answer(HttpStatus.BAD_REQUEST);
        }
        return answer(publish(event) ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE);
    }

    private PaymentEvent read(byte[] body) {
        try {
            return objectMapper.readValue(body, PaymentEvent.class);
        } catch (IOException e) {
            log.warn("Could not read a signed payment message: {}", e.getMessage());
            return null;
        }
    }

    private boolean publish(PaymentEvent event) {
        try {
            kafkaTemplate.send(topic, event.orderId(), IntegrationMessage.<PaymentEvent>builder()
                    .messageId(event.id())
                    .correlationId(event.orderId())
                    .messageType("PAYMENT_SUCCEEDED")
                    .source("PAYMENT_GATEWAY")
                    .destination("ORDER_API")
                    .timestamp(Instant.now())
                    .payload(event)
                    .build()).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.error("Could not store payment {} for order {}", event.id(), event.orderId(), e);
            return false;
        }
        log.info("Payment {} received for order {}", event.id(), event.orderId());
        return true;
    }

    private static ResponseEntity<Void> answer(HttpStatus status) {
        return ResponseEntity.status(status).build();
    }
}
