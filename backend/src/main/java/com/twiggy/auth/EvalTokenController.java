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

    public record EvalProfileRequest(String diet, List<String> allergens, String city, Number budget, String address) {}

    @GetMapping("/healthz")
    public Map<String, Object> health() {
        return Map.of("status", "ok", "service", "twiggy-genie");
    }

    @PostMapping("/api/eval/token")
    public ResponseEntity<?> mintEvalToken(@RequestBody(required = false) EvalProfileRequest req, HttpServletRequest http) {
        String forwarded = http.getHeader("X-Forwarded-For");
        String ip = (forwarded != null && !forwarded.isBlank())
                ? forwarded.split(",")[0].trim()
                : (http.getRemoteAddr() == null ? "unknown" : http.getRemoteAddr());
        if (!rateLimiter.allow("eval:" + ip, 300)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "Rate limit exceeded"));
        }
        try {
            EvalProfileRequest r = req == null ? new EvalProfileRequest(null, null, null, null, null) : req;
            Diet diet = Diet.parse(r.diet());
            City city = City.parse(r.city());
            List<String> allergens = Allergen.normalizeAll(r.allergens());
            Integer budget = (r.budget() != null && r.budget().intValue() > 0) ? r.budget().intValue() : null;
            UserProfile user = UserProfile.newEval(city, diet, allergens, budget);
            if (r.address() != null && !r.address().isBlank()) {
                user = new UserProfile(
                        user.id(), user.firebaseUid(), user.email(), user.name(),
                        user.city(), r.address().trim(), user.lat(), user.lng(),
                        user.diet(), user.allergens(), user.budget(), user.isEval(), user.createdAt()
                );
            }
            store.saveUser(user);
            String token = jwtService.sign(user.id(), Duration.ofDays(7));
            return ResponseEntity.ok(Map.of("token", token, "user_id", user.id()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }
}
