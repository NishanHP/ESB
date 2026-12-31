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
}
