package com.twiggy.group;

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

    public GroupOrderController(GroupOrderService groupService) {
        this.groupService = groupService;
    }

    @ExceptionHandler(GuardrailException.class)
    public ResponseEntity<Map<String, Object>> handleGuardrail(GuardrailException ex) {
        return ResponseEntity.badRequest().body(ex.toPayload());
    }

    public record CreateGroupRequest(String restaurant_id) {}

    public record AddGroupItemRequest(
            String participant_id, String participant_name,
            String diet, List<String> allergens,
            String dish_id, Integer quantity
    ) {}

    @PostMapping
    public Map<String, Object> create(Authentication auth, @RequestBody CreateGroupRequest req) {
        GroupOrderModels.GroupOrder g = groupService.create((UserProfile) auth.getPrincipal(), req.restaurant_id());
        return Map.of("group", g, "share_path", "/#/group/" + g.groupId());
    }

    @GetMapping("/{groupId}/public")
    public GroupOrderModels.GroupOrder getPublic(@PathVariable String groupId) {
        return groupService.get(groupId);
    }

    @PostMapping("/{groupId}/public")
    public GroupOrderModels.GroupOrder addItemPublic(@PathVariable String groupId, @RequestBody AddGroupItemRequest req) {
        return groupService.addItem(
                groupId, req.participant_id(), req.participant_name(),
                req.diet(), req.allergens(), req.dish_id(), req.quantity() == null ? 1 : req.quantity()
        );
    }

    @PostMapping("/{groupId}/checkout")
    public Map<String, Object> checkout(Authentication auth, @PathVariable String groupId) {
        return groupService.importAndPreview((UserProfile) auth.getPrincipal(), groupId);
    }
}
