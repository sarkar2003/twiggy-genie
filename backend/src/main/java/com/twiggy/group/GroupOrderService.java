package com.twiggy.group;

import com.twiggy.catalog.CatalogStore;
import com.twiggy.catalog.Dish;
import com.twiggy.catalog.Restaurant;
import com.twiggy.order.CartModels;
import com.twiggy.order.CommerceService;
import com.twiggy.order.GuardrailException;
import com.twiggy.order.Guardrails;
import com.twiggy.profile.Allergen;
import com.twiggy.profile.Diet;
import com.twiggy.profile.UserProfile;
import com.twiggy.storage.DataStore;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

@Service
public class GroupOrderService {
    private final DataStore store;
    private final CatalogStore catalog;
    private final Guardrails guardrails;
    private final CommerceService commerce;

    public GroupOrderService(DataStore store, CatalogStore catalog, Guardrails guardrails, CommerceService commerce) {
        this.store = store;
        this.catalog = catalog;
        this.guardrails = guardrails;
        this.commerce = commerce;
    }

    public GroupOrderModels.GroupOrder create(UserProfile host, String restaurantId) {
        CartModels.Cart hostCart = store.getCart(host.id());
        // Prefer host's active cart restaurant if restaurantId is blank
        String targetRestId = (restaurantId != null && !restaurantId.isBlank())
                ? restaurantId
                : (hostCart.restaurantId() != null ? hostCart.restaurantId() : "R001");

        Restaurant r = catalog.findRestaurant(targetRestId)
                .orElseThrow(() -> new IllegalArgumentException("Restaurant not found: " + targetRestId));
        if (!r.isOpen()) {
            throw new GuardrailException("RESTAURANT_CLOSED", "Cannot start a group order for closed restaurant " + r.name(), List.of());
        }

        // Seed the group with the host's existing cart items from this restaurant (without clearing host's cart!)
        Map<String, GroupOrderModels.ParticipantEntry> participants = new LinkedHashMap<>();
        if (hostCart.restaurantId() != null && hostCart.restaurantId().equals(r.id()) && !hostCart.items().isEmpty()) {
            String hostLabel = (host.name() == null || host.name().isBlank() ? "Host" : host.name()) + " (Host)";
            participants.put(host.id(), new GroupOrderModels.ParticipantEntry(
                    host.id(), hostLabel, host.diet().code(), host.allergens(), List.copyOf(hostCart.items())
            ));
        }

        String groupId = "grp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        GroupOrderModels.GroupOrder group = new GroupOrderModels.GroupOrder(
                groupId, host.id(), r.id(), r.name(), r.city(),
                GroupOrderModels.GroupStatus.OPEN, participants, Instant.now()
        );
        store.saveGroupOrder(group);
        return group;
    }

    public GroupOrderModels.GroupOrder get(String groupId) {
        return store.findGroupOrder(groupId)
                .orElseThrow(() -> new IllegalArgumentException("Group order not found: " + groupId));
    }

    public GroupOrderModels.GroupOrder addItem(
            String groupId, String participantId, String participantName,
            String dietRaw, List<String> allergensRaw, String dishId, int deltaQuantity
    ) {
        GroupOrderModels.GroupOrder g = get(groupId);
        if (g.status() != GroupOrderModels.GroupStatus.OPEN) {
            throw new GuardrailException("GROUP_LOCKED", "Group order is already " + g.status(), List.of());
        }
        Restaurant r = catalog.findRestaurant(g.restaurantId()).orElseThrow();
        Dish d = catalog.findDish(dishId)
                .orElseThrow(() -> new IllegalArgumentException("Dish not found: " + dishId));
        if (!d.restaurantId().equals(g.restaurantId())) {
            throw new GuardrailException("WRONG_RESTAURANT", "Dish must belong to " + g.restaurantName(), List.of());
        }

        Diet diet = Diet.parse(dietRaw);
        List<String> allergens = Allergen.normalizeAll(allergensRaw);
        UserProfile participantProfile = UserProfile.ephemeral(g.city(), diet, allergens);
        if (deltaQuantity > 0) {
            guardrails.validateDish(participantProfile, r, d);
        }

        Map<String, GroupOrderModels.ParticipantEntry> participants = new LinkedHashMap<>(g.participants());
        String pid = (participantId == null || participantId.isBlank())
                ? "p_" + UUID.randomUUID().toString().substring(0, 6) : participantId;
        GroupOrderModels.ParticipantEntry existing = participants.get(pid);
        List<CartModels.CartItem> items = existing == null ? new ArrayList<>() : new ArrayList<>(existing.items());

        int prevQty = 0;
        for (CartModels.CartItem it : items) {
            if (it.dishId().equals(dishId)) {
                prevQty = it.quantity();
                break;
            }
        }
        items.removeIf(it -> it.dishId().equals(dishId));
        int newQty = deltaQuantity == 0 ? 0 : Math.max(0, prevQty + deltaQuantity);
        if (newQty > 0) {
            items.add(new CartModels.CartItem(d.id(), d.name(), newQty, d.price(), d.prepMinutes()));
        }

        if (items.isEmpty()) {
            participants.remove(pid);
        } else {
            participants.put(pid, new GroupOrderModels.ParticipantEntry(
                    pid, participantName == null || participantName.isBlank() ? "Friend" : participantName,
                    diet.code(), allergens, List.copyOf(items)
            ));
        }

        GroupOrderModels.GroupOrder updated = new GroupOrderModels.GroupOrder(
                g.groupId(), g.hostUid(), g.restaurantId(), g.restaurantName(), g.city(),
                g.status(), participants, g.createdAt()
        );
        store.saveGroupOrder(updated);
        return updated;
    }

    public Map<String, Object> importAndPreview(UserProfile host, String groupId) {
        GroupOrderModels.GroupOrder g = get(groupId);
        if (!g.hostUid().equals(host.id())) {
            throw new GuardrailException("FORBIDDEN", "Only the host can checkout this group order.", List.of());
        }
        Map<String, Integer> mergedQty = new LinkedHashMap<>();
        Map<String, CartModels.CartItem> itemMeta = new HashMap<>();
        for (GroupOrderModels.ParticipantEntry p : g.participants().values()) {
            for (CartModels.CartItem it : p.items()) {
                mergedQty.merge(it.dishId(), it.quantity(), Integer::sum);
                itemMeta.put(it.dishId(), it);
            }
        }
        if (mergedQty.isEmpty()) {
            throw new GuardrailException("EMPTY_GROUP", "No items have been added to this group order yet.", List.of());
        }
        List<CartModels.CartItem> merged = mergedQty.entrySet().stream()
                .map(e -> {
                    CartModels.CartItem m = itemMeta.get(e.getKey());
                    return new CartModels.CartItem(m.dishId(), m.dishName(), e.getValue(), m.unitPrice(), m.prepMinutes());
                }).toList();
        store.saveCart(new CartModels.Cart(host.id(), g.restaurantId(), g.restaurantName(), merged, Instant.now()));

        GroupOrderModels.GroupOrder locked = new GroupOrderModels.GroupOrder(
                g.groupId(), g.hostUid(), g.restaurantId(), g.restaurantName(), g.city(),
                GroupOrderModels.GroupStatus.LOCKED, g.participants(), g.createdAt()
        );
        store.saveGroupOrder(locked);
        return commerce.previewOrder(host, null, null);
    }
}
