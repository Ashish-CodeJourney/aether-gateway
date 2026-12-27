package com.example.support;

import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
class OrderRepository {

    private final Map<String, Order> orders = Map.of(
            "A-1001", new Order("A-1001", Order.Status.SHIPPED, "DHL", LocalDate.of(2027, 1, 4)),
            "A-1002", new Order("A-1002", Order.Status.PROCESSING, null, LocalDate.of(2027, 1, 9)),
            "A-1003", new Order("A-1003", Order.Status.DELIVERED, "UPS", LocalDate.of(2026, 12, 20)));

    Optional<Order> findById(String orderId) {
        return Optional.ofNullable(orders.get(orderId));
    }
}
