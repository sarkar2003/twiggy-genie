package com.twiggy.auth;

import com.twiggy.profile.Allergen;
import com.twiggy.profile.City;
import com.twiggy.profile.Diet;
import com.twiggy.profile.UserProfile;
import com.twiggy.storage.DataStore;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class ProfileController {
    private final DataStore store;
    private final AppJwtService jwtService;

    public ProfileController(DataStore store, AppJwtService jwtService) {
        this.store = store;
        this.jwtService = jwtService;
    }

    public record ProfileUpdateRequest(
            String name, String city, String address, String diet,
            List<String> allergens, Integer budget, Boolean clear_budget
    ) {}

    @GetMapping("/profile")
    public UserProfile getProfile(Authentication auth) {
        return (UserProfile) auth.getPrincipal();
    }

    @PutMapping("/profile")
    public UserProfile updateProfile(Authentication auth, @RequestBody ProfileUpdateRequest req) {
        UserProfile current = (UserProfile) auth.getPrincipal();
        City c = req.city() != null && !req.city().isBlank() ? City.parse(req.city()) : City.parse(current.city());
        Diet d = req.diet() != null && !req.diet().isBlank() ? Diet.parse(req.diet()) : current.diet();
        List<String> allergens = req.allergens() != null ? Allergen.normalizeAll(req.allergens()) : current.allergens();
        String addr = req.address() != null && !req.address().isBlank() ? req.address().trim() : c.defaultAddress();
        String name = req.name() != null && !req.name().isBlank() ? req.name().trim() : current.name();

        Integer budget;
        if (Boolean.TRUE.equals(req.clear_budget()) || (req.budget() != null && req.budget() <= 0)) {
            budget = null; // explicitly cleared: no budget limit
        } else if (req.budget() != null) {
            budget = req.budget();
        } else {
            budget = current.budget();
        }

        UserProfile updated = new UserProfile(
                current.id(), current.firebaseUid(), current.email(), name,
                c.name(), addr, c.lat(), c.lng(), d, allergens, budget, current.isEval(), current.createdAt()
        );
        store.saveUser(updated);
        return updated;
    }

    @PostMapping("/auth/mcp-token")
    public Map<String, Object> mintPersonalMcpToken(Authentication auth) {
        UserProfile user = (UserProfile) auth.getPrincipal();
        String token = jwtService.sign(user.id(), Duration.ofDays(30));
        return Map.of("token", token, "user_id", user.id(), "expires_in_days", 30);
    }
}
