package com.swiftlogic.esb.Exceptions;

/** A temporary failure (timeout, connection refused, 5xx). Trying again may work. */
public class RetryableIntegrationException extends IntegrationException {

    public RetryableIntegrationException(String failedStep, String message, Throwable cause) {
        super(failedStep, message, cause);
    }
}
