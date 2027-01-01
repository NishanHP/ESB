package com.swiftlogic.esb.Models;

/** Where an order goes, as CMS knows it now. */
public record DeliveryDetails(Recipient recipient, Address address) {
}
