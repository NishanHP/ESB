package com.swiftlogic.esb.Models;

import lombok.Builder;
import lombok.Getter;
import lombok.Setter;

import java.util.List;

@Builder
@Getter
@Setter
public class RosRequest {
    private String address;
    private String orderId;
    private List<Package> packages;
}
