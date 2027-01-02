package com.swiftlogic.esb.Models;

/** What customers see. It hides how the ESB works, so the saga can change without breaking other systems. */
public enum CustomerOrderStatus {
    PLACED,            // the warehouse has it
    PACKED,
    ON_HOLD,           // packed, but something needs sorting out before delivery
    DELIVERY_PLANNED,
    CANCELLED,         // by the customer, or because it could not be placed
    REJECTED           // the order itself was not valid
}
