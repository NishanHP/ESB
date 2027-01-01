package com.swiftlogic.esb.Exceptions;

import lombok.Getter;

/**
 * Base class for failures while processing an order.
 * Use a subclass, because the type decides whether Kafka retries the message.
 */
@Getter
public abstract class IntegrationException extends RuntimeException {

    /** The step or system that failed, such as CMS or VALIDATION. */
    private final String failedStep;

    protected IntegrationException(String failedStep, String message, Throwable cause) {
        super(message, cause);
        this.failedStep = failedStep;
    }

    /** Spring Kafka wraps listener exceptions. Returns the IntegrationException inside, or else the root cause. */
    public static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while (!(current instanceof IntegrationException) && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }
}
