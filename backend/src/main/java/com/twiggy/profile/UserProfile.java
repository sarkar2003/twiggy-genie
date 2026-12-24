package com.twiggy.profile;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record UserProfile(
        String id,
        String firebaseUid,
        String email,
        String name,
        String city,
        String address,
        double lat,
        double lng,
        Diet diet,
        List<String> allergens,
        Integer budget,
        boolean isEval,
        Instant createdAt
) {
    public static UserProfile newEval(City city, Diet diet, List<String> allergens, Integer budget) {
        return new UserProfile(
                "eval_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                null,
                null,
                "Eval User",
                city.name(),
                city.defaultAddress(),
                city.lat(),
                city.lng(),
                diet,
                allergens == null ? List.of() : List.copyOf(allergens),
                budget,
                true,
                Instant.now()
        );
    }

    public static UserProfile newFirebase(String firebaseUid, String email, String name) {
        City c = City.parse("Bengaluru");
        return new UserProfile(
                "usr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                firebaseUid,
                email,
                name != null && !name.isBlank() ? name : "Twiggy User",
                c.name(),
                c.defaultAddress(),
                c.lat(),
                c.lng(),
                Diet.VEG,
                List.of(),
                500,
                false,
                Instant.now()
        );
    }

    public static UserProfile ephemeral(String cityName, Diet diet, List<String> allergens) {
        City c = City.parse(cityName);
        return new UserProfile(
                "guest_" + UUID.randomUUID().toString().substring(0, 8),
                null, null, "Guest",
                c.name(), c.defaultAddress(), c.lat(), c.lng(),
                diet, allergens == null ? List.of() : List.copyOf(allergens),
                null, false, Instant.now()
        );
    }
}
