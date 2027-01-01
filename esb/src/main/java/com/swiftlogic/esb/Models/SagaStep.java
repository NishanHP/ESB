package com.swiftlogic.esb.Models;

/** The steps of an order, in the order they happen. Each name also exists in SagaStatus. */
public enum SagaStep {
    STARTED,
    CMS_ORDER_CREATED,
    WMS_ADD_PACKAGE,
    ORDER_READY,
    ROS_ADD_DELIVERY_POINTS,
    COMPLETED
}
