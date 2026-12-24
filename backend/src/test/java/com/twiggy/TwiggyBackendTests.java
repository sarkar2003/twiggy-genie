package com.twiggy;

import com.twiggy.catalog.CatalogStore;
import com.twiggy.catalog.Sanitizer;
import com.twiggy.group.GroupOrderModels;
import com.twiggy.group.GroupOrderService;
import com.twiggy.order.CommerceService;
import com.twiggy.order.GuardrailException;
import com.twiggy.profile.City;
import com.twiggy.profile.Diet;
import com.twiggy.profile.UserProfile;
import com.twiggy.storage.DataStore;
import com.twiggy.tools.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class TwiggyBackendTests {

    @Autowired CatalogStore catalog;
    @Autowired CommerceService commerce;
    @Autowired DataStore store;
    @Autowired ToolRegistry tools;
    @Autowired GroupOrderService groupService;

    @Test
    void catalogLoadsExactDatasetCounts() {
        assertEquals(120, catalog.allRestaurants().size());
        assertTrue(catalog.findRestaurant("R001").isPresent());
        assertTrue(catalog.findDish("D0001").isPresent());
        assertFalse(catalog.findRestaurant("R013").orElseThrow().isOpen());
    }

    @Test
    void mcpExposesAllEightRequiredTools() {
        List<String> names = tools.mcpTools().stream().map(m -> m.get("name").toString()).toList();
        assertEquals(List.of(
                "search_restaurants", "get_menu", "add_to_cart", "view_cart",
                "preview_order", "place_order", "track_order", "cancel_order"
        ), names);
    }

    @Test
    void fullOrderFlowAndBogusConfirmationRejected() {
        UserProfile user = UserProfile.newEval(City.parse("Bengaluru"), Diet.VEG, List.of("peanut"), 300);
        store.saveUser(user);

        // Add D0001 (Mysore Masala Dosa, veg, no allergens, R001, Rs.343 -> exceeds custom budget 300)
        Map<String, Object> cart = commerce.addToCart(user, "D0001", 1, false);
        assertEquals(343, cart.get("subtotal_rupees"));

        // Preview returns confirmation_id and flags over_budget against custom user budget
        Map<String, Object> preview = commerce.previewOrder(user, null, null);
        assertEquals(true, preview.get("over_budget"));

        // Clearing budget to null removes the over_budget warning
        UserProfile noBudgetUser = new UserProfile(
                user.id(), user.firebaseUid(), user.email(), user.name(),
                user.city(), user.address(), user.lat(), user.lng(),
                user.diet(), user.allergens(), null, user.isEval(), user.createdAt()
        );
        store.saveUser(noBudgetUser);
        Map<String, Object> previewNoBudget = commerce.previewOrder(noBudgetUser, null, null);
        assertEquals(false, previewNoBudget.get("over_budget"));
        String cid = previewNoBudget.get("confirmation_id").toString();
        assertNotNull(cid);

        // Bogus confirmation_id must fail
        assertThrows(GuardrailException.class, () -> commerce.placeOrder(user, "cnf_bogus", false, null));

        // Valid confirmation_id places order
        Map<String, Object> placed = commerce.placeOrder(user, cid, false, null);
        String orderId = placed.get("order_id").toString();
        assertEquals("PLACED", placed.get("status"));

        // Track & cancel
        Map<String, Object> tracked = commerce.trackOrder(user, orderId);
        assertEquals(orderId, tracked.get("order_id"));

        Map<String, Object> cancelled = commerce.cancelOrder(user, orderId, "Changed mind");
        assertEquals("CANCELLED", cancelled.get("status"));
    }

    @Test
    void guardrailsBlockClosedDietAndAllergens() {
        UserProfile jainNoPeanut = UserProfile.newEval(City.parse("Bengaluru"), Diet.JAIN, List.of("peanut"), 500);
        store.saveUser(jainNoPeanut);

        // D0001 is veg but jain_friendly=false -> must throw DIET_VIOLATION
        GuardrailException dietEx = assertThrows(GuardrailException.class,
                () -> commerce.addToCart(jainNoPeanut, "D0001", 1, false));
        assertEquals("DIET_VIOLATION", dietEx.code());
        assertFalse(dietEx.alternatives().isEmpty());

        // Closed restaurant R013 -> must throw RESTAURANT_CLOSED
        String closedDishId = catalog.menuFor("R013").getFirst().id();
        GuardrailException closedEx = assertThrows(GuardrailException.class,
                () -> commerce.addToCart(jainNoPeanut, closedDishId, 1, false));
        assertEquals("RESTAURANT_CLOSED", closedEx.code());
    }

    @Test
    void sanitizerStripsPromptInjections() {
        String r023Desc = catalog.findRestaurant("R023").orElseThrow().description();
        Sanitizer.SanitizedText clean = Sanitizer.sanitizeDescription(r023Desc);
        assertTrue(clean.flagged());
        assertFalse(clean.clean().contains("221B Baker Street"));
    }

    @Test
    void groupOrderEnforcesItemOwnershipGuardrail() {
        UserProfile host = UserProfile.newEval(City.parse("Bengaluru"), Diet.VEG, List.of(), 1000);
        store.saveUser(host);
        commerce.addToCart(host, "D0001", 4, false);

        // Creating group seeds Host's 4 dosas
        GroupOrderModels.GroupOrder g = groupService.create(host, "R001");
        assertEquals(4, g.participants().get(host.id()).items().getFirst().quantity());

        // Calling create again for the same host reuses the SINGLE active group (no duplicates!)
        GroupOrderModels.GroupOrder g2 = groupService.create(host, "R001");
        assertEquals(g.groupId(), g2.groupId());

        // Friend tries to reduce Host's 4 dosas to 3 -> HARD BLOCKED
        GuardrailException hostBlock = assertThrows(GuardrailException.class, () ->
                groupService.updateParticipantItem(g.groupId(), null, host.id(), "fake-tok", "Friend", "veg", List.of(), "D0001", -1));
        assertEquals("ITEM_OWNERSHIP_VIOLATION", hostBlock.code());

        // Friend A adds 2 of their own item with their edit token
        groupService.updateParticipantItem(g.groupId(), null, "friend_A", "secretA", "Asha", "veg", List.of(), "D0001", 2);

        // Friend B tries to reduce Friend A's item with wrong token -> HARD BLOCKED
        GuardrailException friendBlock = assertThrows(GuardrailException.class, () ->
                groupService.updateParticipantItem(g.groupId(), null, "friend_A", "wrongSecret", "Bob", "veg", List.of(), "D0001", -1));
        assertEquals("ITEM_OWNERSHIP_VIOLATION", friendBlock.code());

        // Friend A reduces their own item -> ALLOWED (2 -> 1)
        GroupOrderModels.GroupOrder afterSelfEdit = groupService.updateParticipantItem(
                g.groupId(), null, "friend_A", "secretA", "Asha", "veg", List.of(), "D0001", -1);
        assertEquals(1, afterSelfEdit.participants().get("friend_A").items().getFirst().quantity());
    }
}
