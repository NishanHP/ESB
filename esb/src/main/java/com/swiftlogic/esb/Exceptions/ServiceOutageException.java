package com.swiftlogic.esb.Exceptions;

/** The system is unreachable or overloaded, so the failure has nothing to do with this order. */
public class ServiceOutageException extends RetryableIntegrationException {

    public ServiceOutageException(String failedStep, String message, Throwable cause) {
        super(failedStep, message, cause);
    }
}
