package com.twiggy.group;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.twiggy.order.CartModels;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class GroupOrderModels {
    private GroupOrderModels() {}

    public enum GroupStatus {
        OPEN, LOCKED, PLACED
    }

    public record ParticipantEntry(
            String participantId,
            String name,
            String diet,
            List<String> allergens,
            List<CartModels.CartItem> items,
            @JsonIgnore String ownerSecretHash
    ) {
        public ParticipantEntry(
                String participantId, String name, String diet,
                List<String> allergens, List<CartModels.CartItem> items
        ) {
            this(participantId, name, diet, allergens, items, null);
        }
    }

    public record GroupOrder(
            String groupId,
            String hostUid,
            String restaurantId,
            String restaurantName,
            String city,
            GroupStatus status,
            Map<String, ParticipantEntry> participants,
            Instant createdAt
    ) {
        public int totalRupees() {
            return participants.values().stream()
                    .flatMap(p -> p.items().stream())
                    .mapToInt(CartModels.CartItem::lineTotal)
                    .sum();
        }
    }
}
