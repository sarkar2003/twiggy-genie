package com.twiggy.auth;

import com.twiggy.profile.Allergen;
import com.twiggy.profile.City;
import com.twiggy.profile.Diet;
import com.twiggy.profile.UserProfile;
import com.twiggy.storage.DataStore;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.List;
import java.util.Map;

@RestController
public class EvalTokenController {
    private final DataStore store;
    private final AppJwtService jwtService;
    private final RateLimiter rateLimiter;

    public EvalTokenController(DataStore store, AppJwtService jwtService, RateLimiter rateLimiter) {
        this.store = store;
        this.jwtService = jwtService;
        this.rateLimiter = rateLimiter;
    }

    public record EvalProfileRequest(String diet, List<String> allergens, String city, Integer budget) {}

    @GetMapping("/healthz")
    public Map<String, Object> health() {
        return Map.of("status", "ok", "service", "twiggy-genie");
    }

    @PostMapping("/api/eval/token")
    public ResponseEntity<?> mintEvalToken(@RequestBody EvalProfileRequest req, HttpServletRequest http) {
        String ip = http.getRemoteAddr() == null ? "unknown" : http.getRemoteAddr();
        if (!rateLimiter.allow("eval:" + ip, 120)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "Rate limit exceeded"));
        }
        try {
            Diet diet = Diet.parse(req.diet());
            City city = City.parse(req.city());
            List<String> allergens = Allergen.normalizeAll(req.allergens());
            Integer budget = (req.budget() != null && req.budget() > 0) ? req.budget() : null;
            UserProfile user = UserProfile.newEval(city, diet, allergens, budget);
            store.saveUser(user);
            String token = jwtService.sign(user.id(), Duration.ofDays(7));
            return ResponseEntity.ok(Map.of("token", token, "user_id", user.id()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }
}
