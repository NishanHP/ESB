package com.swiftlogic.esb.Models;

/** The customer wants to cancel an order. The same request can arrive twice. */
public record CancelOrderRequest(String orderId) {
}
