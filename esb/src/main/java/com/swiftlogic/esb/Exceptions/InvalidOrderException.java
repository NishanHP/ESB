package com.swiftlogic.esb.Exceptions;

/** The order itself is unusable, so no external system was called. */
public class InvalidOrderException extends NonRetryableIntegrationException {

    public InvalidOrderException(String message) {
        super("VALIDATION", message, null);
    }
}
