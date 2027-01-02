package com.swiftlogic.esb.Exceptions;

/** The order is still being placed, so what was asked has to wait until that has worked or failed. */
public class OrderInProgressException extends RetryableIntegrationException {

    public OrderInProgressException(String orderId) {
        super("ESB", "Order " + orderId + " is still being placed", null);
    }
}
