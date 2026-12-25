package com.twiggy.order;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class OrderStatusClock {
    private final long stepSeconds;

    public OrderStatusClock(@Value("${twiggy.sim-step-seconds:15}") long stepSeconds) {
        this.stepSeconds = Math.max(1, stepSeconds);
    }

    public OrderModels.OrderStatus deriveStatus(OrderModels.Order order, Instant now) {
        if (order.cancelledAt() != null) {
            return OrderModels.OrderStatus.CANCELLED;
        }
        long elapsed = Math.max(0, Duration.between(order.placedAt(), now).getSeconds());
        if (elapsed < stepSeconds) return OrderModels.OrderStatus.PLACED;
        if (elapsed < stepSeconds * 2) return OrderModels.OrderStatus.ACCEPTED;
        if (elapsed < stepSeconds * 3) return OrderModels.OrderStatus.PREPARING;
        if (elapsed < stepSeconds * 4) return OrderModels.OrderStatus.OUT_FOR_DELIVERY;
        return OrderModels.OrderStatus.DELIVERED;
    }

    public int remainingEtaMinutes(OrderModels.Order order, Instant now) {
        OrderModels.OrderStatus st = deriveStatus(order, now);
        if (st == OrderModels.OrderStatus.DELIVERED || st == OrderModels.OrderStatus.CANCELLED) return 0;
        long elapsedMin = Math.max(0, Duration.between(order.placedAt(), now).toMinutes());
        return (int) Math.max(1, order.etaMinutes() - elapsedMin);
    }

    public Map<String, Object> timeline(OrderModels.Order order, Instant now) {
        OrderModels.OrderStatus st = deriveStatus(order, now);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("order_id", order.orderId());
        out.put("status", st.name());
        out.put("restaurant_id", order.restaurantId());
        out.put("restaurant_name", order.restaurantName());
        out.put("items", order.items());
        out.put("total_rupees", order.totalRupees());
        out.put("delivery_address", order.deliveryAddress());
        out.put("remaining_eta_minutes", remainingEtaMinutes(order, now));
        out.put("placed_at", order.placedAt().toString());
        if (order.cancelledAt() != null) {
            out.put("cancelled_at", order.cancelledAt().toString());
            out.put("cancel_reason", order.cancelReason() == null ? "" : order.cancelReason());
        }
        return out;
    }
}
