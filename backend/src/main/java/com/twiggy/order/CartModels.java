package com.twiggy.order;

import java.time.Instant;
import java.util.List;

public final class CartModels {
    private CartModels() {}

    public record CartItem(String dishId, String dishName, int quantity, int unitPrice, int prepMinutes) {
        public int lineTotal() {
            return quantity * unitPrice;
        }
    }

    public record Cart(String userId, String restaurantId, String restaurantName, List<CartItem> items, Instant updatedAt) {
        public int subtotal() {
            return items.stream().mapToInt(CartItem::lineTotal).sum();
        }

        public int maxPrepMinutes() {
            return items.stream().mapToInt(CartItem::prepMinutes).max().orElse(15);
        }

        public String cartHash() {
            StringBuilder sb = new StringBuilder(restaurantId == null ? "" : restaurantId);
            for (CartItem it : items) {
                sb.append('|').append(it.dishId()).append(':').append(it.quantity()).append(':').append(it.unitPrice());
            }
            return Integer.toHexString(sb.toString().hashCode());
        }

        public static Cart empty(String userId) {
            return new Cart(userId, null, null, List.of(), Instant.now());
        }
    }
}
