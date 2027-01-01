package com.swiftlogic.esb.Models;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** The warehouse has packed an order and it can be shipped. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderReadyEvent {
    private String orderId;
}
