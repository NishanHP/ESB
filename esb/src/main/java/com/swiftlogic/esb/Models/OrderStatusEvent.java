package com.swiftlogic.esb.Models;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.Instant;

/** Tells other systems that an order's status changed. The same event can be sent twice, with the same eventId. */
public record OrderStatusEvent(
        String eventId,
        String orderId,
        CustomerOrderStatus status,
        @JsonFormat(shape = JsonFormat.Shape.STRING) Instant occurredAt) {
}
