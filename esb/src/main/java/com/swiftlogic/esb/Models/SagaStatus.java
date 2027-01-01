package com.swiftlogic.esb.Models;

public enum SagaStatus {
    STARTED,
    CMS_ORDER_CREATED,
    WMS_ADD_PACKAGE,          // placed, waiting for the warehouse to pack it
    ORDER_READY,              // packed: from here the order only goes forward
    ROS_ON_HOLD,              // ROS can't route it, someone has to look at it
    ROS_ADD_DELIVERY_POINTS,
    COMPLETED,
    CMS_COMPENSATED,
    WMS_COMPENSATED,
    CMS_COMPENSATION_FAILED,
    WMS_COMPENSATION_FAILED,
    FAILED
}
