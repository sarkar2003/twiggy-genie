package com.twiggy.group;

import com.twiggy.catalog.CatalogStore;
import com.twiggy.order.GuardrailException;
import com.twiggy.profile.UserProfile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/groups")
public class GroupOrderController {
    private final GroupOrderService groupService;
    private final CatalogStore catalog;

    public GroupOrderController(GroupOrderService groupService, CatalogStore catalog) {
        this.groupService = groupService;
        this.catalog = catalog;
    }

    @ExceptionHandler(GuardrailException.class)
    public ResponseEntity<Map<String, Object>> handleGuardrail(GuardrailException ex) {
        return ResponseEntity.badRequest().body(ex.toPayload());
    }

    public record CreateGroupRequest(String restaurant_id) {}

    public record AddGroupItemRequest(
            String participant_id,
            String edit_token,
            String participant_name,
            String diet,
            List<String> allergens,
            String dish_id,
            Integer quantity
    ) {}

    @GetMapping("/active")
    public Map<String, Object> getActive(Authentication auth) {
        return groupService.findActiveForHost((UserProfile) auth.getPrincipal())
                .map(g -> Map.<String, Object>of("active", true, "group", g, "share_path", "/#/group/" + g.groupId()))
                .orElseGet(() -> Map.of("active", false));
    }

    @PostMapping
    public Map<String, Object> create(Authentication auth, @RequestBody CreateGroupRequest req) {
        GroupOrderModels.GroupOrder g = groupService.createOrGetActive((UserProfile) auth.getPrincipal(), req.restaurant_id());
        return Map.of("group", g, "share_path", "/#/group/" + g.groupId());
    }

    @GetMapping("/{groupId}/public")
    public GroupOrderModels.GroupOrder getPublic(@PathVariable String groupId) {
        return groupService.get(groupId);
    }

    @GetMapping("/{groupId}/menu/public")
    public Map<String, Object> getGroupMenuPublic(@PathVariable String groupId) {
        GroupOrderModels.GroupOrder g = groupService.get(groupId);
        return Map.of(
                "group_id", g.groupId(),
                "restaurant_id", g.restaurantId(),
                "restaurant_name", g.restaurantName(),
                "city", g.city(),
                "dishes", catalog.menuFor(g.restaurantId())
        );
    }

    /** Public endpoint for friends (cannot modify Host items or another friend's items). */
    @PostMapping("/{groupId}/public")
    public GroupOrderModels.GroupOrder addItemPublic(@PathVariable String groupId, @RequestBody AddGroupItemRequest req) {
        return groupService.updateParticipantItem(
                groupId, null, req.participant_id(), req.edit_token(), req.participant_name(),
                req.diet(), req.allergens(), req.dish_id(), req.quantity() == null ? 1 : req.quantity()
        );
    }

    /** Authenticated endpoint allowing the Host (or signed-in user) to modify their own items. */
    @PostMapping("/{groupId}/items")
    public GroupOrderModels.GroupOrder updateItemAuthenticated(
            Authentication auth, @PathVariable String groupId, @RequestBody AddGroupItemRequest req
    ) {
        UserProfile user = (UserProfile) auth.getPrincipal();
        return groupService.updateParticipantItem(
                groupId, user.id(), req.participant_id() != null ? req.participant_id() : user.id(),
                req.edit_token(), req.participant_name() != null ? req.participant_name() : user.name() + " (Host)",
                req.diet() != null ? req.diet() : user.diet().code(),
                req.allergens() != null ? req.allergens() : user.allergens(),
                req.dish_id(), req.quantity() == null ? 1 : req.quantity()
        );
    }

    public record PlaceGroupOrderRequest(String confirmation_id, Boolean high_value_confirmed) {}

    @PostMapping("/{groupId}/checkout")
    public Map<String, Object> checkout(Authentication auth, @PathVariable String groupId) {
        return groupService.importAndPreview((UserProfile) auth.getPrincipal(), groupId);
    }

    @PostMapping("/{groupId}/place")
    public Map<String, Object> place(
            Authentication auth, @PathVariable String groupId, @RequestBody PlaceGroupOrderRequest req
    ) {
        return groupService.placeGroupOrder(
                (UserProfile) auth.getPrincipal(),
                groupId,
                req != null ? req.confirmation_id() : null,
                req != null && Boolean.TRUE.equals(req.high_value_confirmed())
        );
    }
}
