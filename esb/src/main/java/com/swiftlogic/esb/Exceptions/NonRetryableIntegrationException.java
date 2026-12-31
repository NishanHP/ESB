package com.swiftlogic.esb.Exceptions;

/** A permanent failure (such as a 4xx response). The message goes straight to the dead-letter topic. */
public class NonRetryableIntegrationException extends IntegrationException {

    public NonRetryableIntegrationException(String failedStep, String message, Throwable cause) {
        super(failedStep, message, cause);
    }
}
