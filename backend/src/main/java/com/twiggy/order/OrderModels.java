package com.twiggy.order;

import java.time.Instant;
import java.util.List;

public final class OrderModels {
    private OrderModels() {}

    public enum OrderStatus {
        PLACED, ACCEPTED, PREPARING, OUT_FOR_DELIVERY, DELIVERED, CANCELLED
    }

    public record OrderPreview(
            String confirmationId,
            String userId,
            String restaurantId,
            String restaurantName,
            String cartHash,
            List<CartModels.CartItem> items,
            int totalRupees,
            String deliveryAddress,
            int etaMinutes,
            boolean overBudget,
            boolean highValue,
            String sessionId,
            Integer issuedTurn,
            Instant expiresAt,
            boolean used,
            String groupId
    ) {
        public OrderPreview(
                String confirmationId, String userId, String restaurantId, String restaurantName,
                String cartHash, List<CartModels.CartItem> items, int totalRupees,
                String deliveryAddress, int etaMinutes, boolean overBudget, boolean highValue,
                String sessionId, Integer issuedTurn, Instant expiresAt, boolean used
        ) {
            this(confirmationId, userId, restaurantId, restaurantName, cartHash, items, totalRupees,
                    deliveryAddress, etaMinutes, overBudget, highValue, sessionId, issuedTurn, expiresAt, used, null);
        }

        public OrderPreview markUsed() {
            return new OrderPreview(
                    confirmationId, userId, restaurantId, restaurantName, cartHash, items,
                    totalRupees, deliveryAddress, etaMinutes, overBudget, highValue,
                    sessionId, issuedTurn, expiresAt, true, groupId
            );
        }
    }

    public record Order(
            String orderId,
            String userId,
            String restaurantId,
            String restaurantName,
            List<CartModels.CartItem> items,
            int totalRupees,
            String deliveryAddress,
            int etaMinutes,
            Instant placedAt,
            Instant cancelledAt,
            String cancelReason,
            String groupId
    ) {
        public Order markCancelled(Instant when, String reason) {
            return new Order(
                    orderId, userId, restaurantId, restaurantName, items, totalRupees,
                    deliveryAddress, etaMinutes, placedAt, when, reason, groupId
            );
        }
    }
}
