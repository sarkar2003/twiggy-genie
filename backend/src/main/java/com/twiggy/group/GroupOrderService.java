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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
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

    public Optional<GroupOrderModels.GroupOrder> findActiveForHost(UserProfile host) {
        return store.findOpenGroupByHost(host.id());
    }

    /**
     * Single active group per host/session:
     * If the host already has an OPEN group, reuses that exact groupId and syncs the host's latest cart items
     * instead of creating duplicate group instances.
     */
    public GroupOrderModels.GroupOrder createOrGetActive(UserProfile host, String restaurantId) {
        CartModels.Cart hostCart = store.getCart(host.id());
        Optional<GroupOrderModels.GroupOrder> existingOpt = store.findOpenGroupByHost(host.id());
        if (existingOpt.isPresent()) {
            GroupOrderModels.GroupOrder existing = existingOpt.get();
            Map<String, GroupOrderModels.ParticipantEntry> participants = new LinkedHashMap<>(existing.participants());
            if (hostCart.restaurantId() != null && hostCart.restaurantId().equals(existing.restaurantId()) && !hostCart.items().isEmpty()) {
                String hostLabel = (host.name() == null || host.name().isBlank() ? "Host" : host.name()) + " (Host)";
                participants.put(host.id(), new GroupOrderModels.ParticipantEntry(
                        host.id(), hostLabel, host.diet().code(), host.allergens(),
                        List.copyOf(hostCart.items()), sha256("HOST:" + host.id())
                ));
                GroupOrderModels.GroupOrder synced = new GroupOrderModels.GroupOrder(
                        existing.groupId(), existing.hostUid(), existing.restaurantId(), existing.restaurantName(),
                        existing.city(), existing.status(), participants, existing.createdAt()
                );
                store.saveGroupOrder(synced);
                return synced;
            }
            return existing;
        }

        String targetRestId = (restaurantId != null && !restaurantId.isBlank())
                ? restaurantId
                : (hostCart.restaurantId() != null ? hostCart.restaurantId() : "R001");

        Restaurant r = catalog.findRestaurant(targetRestId)
                .orElseThrow(() -> new IllegalArgumentException("Restaurant not found: " + targetRestId));
        if (!r.isOpen()) {
            throw new GuardrailException("RESTAURANT_CLOSED", "Cannot start a group order for closed restaurant " + r.name(), List.of());
        }

        // Seed the group with the host's existing cart items (owned strictly by hostUid)
        Map<String, GroupOrderModels.ParticipantEntry> participants = new LinkedHashMap<>();
        if (hostCart.restaurantId() != null && hostCart.restaurantId().equals(r.id()) && !hostCart.items().isEmpty()) {
            String hostLabel = (host.name() == null || host.name().isBlank() ? "Host" : host.name()) + " (Host)";
            participants.put(host.id(), new GroupOrderModels.ParticipantEntry(
                    host.id(), hostLabel, host.diet().code(), host.allergens(),
                    List.copyOf(hostCart.items()), sha256("HOST:" + host.id())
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

    public GroupOrderModels.GroupOrder create(UserProfile host, String restaurantId) {
        return createOrGetActive(host, restaurantId);
    }

    public GroupOrderModels.GroupOrder get(String groupId) {
        return store.findGroupOrder(groupId)
                .orElseThrow(() -> new IllegalArgumentException("Group order not found: " + groupId));
    }

    /**
     * Enforces per-participant item ownership:
     * - Host items (participantId == group.hostUid) can ONLY be modified by the authenticated Host.
     * - Friend items can ONLY be modified by the caller presenting that friend's matching editToken.
     */
    public GroupOrderModels.GroupOrder updateParticipantItem(
            String groupId,
            String authenticatedUid,
            String participantId,
            String editToken,
            String participantName,
            String dietRaw,
            List<String> allergensRaw,
            String dishId,
            int deltaQuantity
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

        String pid = (participantId == null || participantId.isBlank())
                ? (authenticatedUid != null ? authenticatedUid : "p_" + UUID.randomUUID().toString().substring(0, 6))
                : participantId;

        // Hard Guardrail 1: Protect Host's items from any non-Host modification
        if (pid.equals(g.hostUid()) && !Objects.equals(authenticatedUid, g.hostUid())) {
            throw new GuardrailException(
                    "ITEM_OWNERSHIP_VIOLATION",
                    "Only the host who added these items can increase, reduce, or remove them.",
                    List.of()
            );
        }

        Map<String, GroupOrderModels.ParticipantEntry> participants = new LinkedHashMap<>(g.participants());
        GroupOrderModels.ParticipantEntry existing = participants.get(pid);

        String callerHash = pid.equals(g.hostUid())
                ? sha256("HOST:" + g.hostUid())
                : (editToken == null || editToken.isBlank() ? null : sha256(pid + ":" + editToken));

        // Hard Guardrail 2: Protect existing friend's items from any other caller
        if (existing != null && existing.ownerSecretHash() != null) {
            if (callerHash == null || !existing.ownerSecretHash().equals(callerHash)) {
                throw new GuardrailException(
                        "ITEM_OWNERSHIP_VIOLATION",
                        "Only " + existing.name() + " (the person who added this item) can change its quantity.",
                        List.of()
                );
            }
        }

        Diet diet = Diet.parse(dietRaw);
        List<String> allergens = Allergen.normalizeAll(allergensRaw);
        UserProfile participantProfile = UserProfile.ephemeral(g.city(), diet, allergens);
        if (deltaQuantity > 0) {
            guardrails.validateDish(participantProfile, r, d);
        }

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
            String secretToStore = existing != null && existing.ownerSecretHash() != null
                    ? existing.ownerSecretHash()
                    : callerHash;
            String displayName = participantName == null || participantName.isBlank()
                    ? (existing != null ? existing.name() : "Friend")
                    : participantName;
            participants.put(pid, new GroupOrderModels.ParticipantEntry(
                    pid, displayName, diet.code(), allergens, List.copyOf(items), secretToStore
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
        Restaurant r = catalog.findRestaurant(g.restaurantId()).orElseThrow();
        if (!r.isOpen()) {
            throw new GuardrailException("RESTAURANT_CLOSED", "Restaurant " + r.name() + " is closed.", List.of());
        }
        Map<String, Integer> mergedQty = new LinkedHashMap<>();
        Map<String, CartModels.CartItem> itemMeta = new HashMap<>();
        for (GroupOrderModels.ParticipantEntry p : g.participants().values()) {
            UserProfile participantProfile = UserProfile.ephemeral(g.city(), Diet.parse(p.diet()), Allergen.normalizeAll(p.allergens()));
            for (CartModels.CartItem it : p.items()) {
                Dish d = catalog.findDish(it.dishId()).orElseThrow();
                guardrails.validateDish(participantProfile, r, d);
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
        return commerce.previewGroupOrder(host, g.groupId());
    }

    public Map<String, Object> placeGroupOrder(UserProfile host, String groupId, String confirmationId, boolean highValueConfirmed) {
        GroupOrderModels.GroupOrder g = get(groupId);
        if (!g.hostUid().equals(host.id())) {
            throw new GuardrailException("FORBIDDEN", "Only the host can place this group order.", List.of());
        }
        Map<String, Object> placed = commerce.placeOrder(host, confirmationId, highValueConfirmed, groupId);
        GroupOrderModels.GroupOrder done = new GroupOrderModels.GroupOrder(
                g.groupId(), g.hostUid(), g.restaurantId(), g.restaurantName(), g.city(),
                GroupOrderModels.GroupStatus.PLACED, g.participants(), g.createdAt()
        );
        store.saveGroupOrder(done);
        return placed;
    }

    private static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
