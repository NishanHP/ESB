package com.swiftlogic.esb.Models;

import java.math.BigDecimal;

/** What the payment gateway reports. The gateway can send the same event twice, with the same id. */
public record PaymentEvent(String id, String type, String orderId, BigDecimal amount, String currency) {

    public static final String SUCCEEDED = "payment.succeeded";

    public boolean isComplete() {
        return hasText(id) && hasText(orderId) && hasText(currency) && amount != null && amount.signum() > 0;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
