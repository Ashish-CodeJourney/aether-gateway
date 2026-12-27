package com.example.support;

import java.time.LocalDate;

record Order(String orderId, Status status, String carrier, LocalDate estimatedDelivery) {

    enum Status {
        PROCESSING,
        SHIPPED,
        DELIVERED
    }
}
