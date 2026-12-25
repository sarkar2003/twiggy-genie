package com.twiggy.auth;

import com.twiggy.profile.Allergen;
import com.twiggy.profile.City;
import com.twiggy.profile.Diet;
import com.twiggy.profile.UserProfile;
import com.twiggy.storage.DataStore;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * First-class REST sign-up and log-in with BCrypt password hashing + signed JWT tokens,
 * complementing Firebase Auth (Email/Password + Google OAuth) in the Flutter Web UI.
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final DataStore store;
    private final AppJwtService jwtService;
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public AuthController(DataStore store, AppJwtService jwtService) {
        this.store = store;
        this.jwtService = jwtService;
    }

    public record SignupRequest(
            String email, String password, String name,
            String city, String address, String diet,
            List<String> allergens, Integer budget
    ) {}

    public record LoginRequest(String email, String password) {}

    @PostMapping("/signup")
    public ResponseEntity<?> signup(@RequestBody SignupRequest req) {
        if (req == null || req.email() == null || !req.email().contains("@")) {
            return ResponseEntity.badRequest().body(Map.of("error", true, "message", "A valid email address is required."));
        }
        if (req.password() == null || req.password().length() < 6) {
            return ResponseEntity.badRequest().body(Map.of("error", true, "message", "Password must be at least 6 characters."));
        }
        String normEmail = req.email().trim().toLowerCase(Locale.ROOT);
        if (store.findLocalCredentialByEmail(normEmail).isPresent()) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", true, "message", "An account with this email already exists."));
        }
        try {
            City c = City.parse(req.city());
            Diet d = Diet.parse(req.diet());
            List<String> allergens = Allergen.normalizeAll(req.allergens());
            String addr = (req.address() != null && !req.address().isBlank()) ? req.address().trim() : c.defaultAddress();
            String name = (req.name() != null && !req.name().isBlank()) ? req.name().trim() : normEmail.split("@")[0];
            Integer budget = (req.budget() != null && req.budget() > 0) ? req.budget() : 500;

            String uid = "usr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            UserProfile user = new UserProfile(
                    uid, null, normEmail, name, c.name(), addr, c.lat(), c.lng(),
                    d, allergens, budget, false, Instant.now()
            );
            store.saveUser(user);
            store.saveLocalCredential(new DataStore.LocalCredential(normEmail, passwordEncoder.encode(req.password()), uid));
            String token = jwtService.sign(uid, Duration.ofDays(30));
            return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("token", token, "user_id", uid, "user", user));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", true, "message", ex.getMessage()));
        }
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody LoginRequest req) {
        if (req == null || req.email() == null || req.password() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", true, "message", "Email and password are required."));
        }
        String normEmail = req.email().trim().toLowerCase(Locale.ROOT);
        var credOpt = store.findLocalCredentialByEmail(normEmail);
        if (credOpt.isEmpty() || !passwordEncoder.matches(req.password(), credOpt.get().passwordHash())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", true, "message", "Invalid email or password."));
        }
        UserProfile user = store.findUserById(credOpt.get().userId()).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", true, "message", "User profile not found."));
        }
        String token = jwtService.sign(user.id(), Duration.ofDays(30));
        return ResponseEntity.ok(Map.of("token", token, "user_id", user.id(), "user", user));
    }
}
