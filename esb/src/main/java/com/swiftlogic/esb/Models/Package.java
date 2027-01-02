package com.swiftlogic.esb.Models;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** A parcel the warehouse packed. It isn't known until the order is ready. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Package {
    private String packageId;
    private double weightKg;
    private String dimensions;
}
