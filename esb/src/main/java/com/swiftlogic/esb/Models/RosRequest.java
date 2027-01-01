package com.swiftlogic.esb.Models;

import lombok.Builder;
import lombok.Getter;
import lombok.Setter;

import java.util.List;

@Builder
@Getter
@Setter
public class RosRequest {
    private String orderId;
    private Recipient recipient;
    private Address address;
    private List<Package> packages;
}
