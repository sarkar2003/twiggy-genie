package com.twiggy.profile;

import java.util.List;
import java.util.Locale;
import java.util.Map;

public record City(String name, double lat, double lng, String defaultAddress) {
    public static final Map<String, City> BY_KEY = Map.of(
            "bengaluru", new City("Bengaluru", 12.9680, 77.5871, "MG Road, Bengaluru"),
            "bangalore", new City("Bengaluru", 12.9680, 77.5871, "MG Road, Bengaluru"),
            "mumbai", new City("Mumbai", 19.0590, 72.8782, "Bandra West, Mumbai"),
            "delhi", new City("Delhi", 28.6225, 77.2146, "Connaught Place, Delhi"),
            "hyderabad", new City("Hyderabad", 17.3892, 78.4804, "Banjara Hills, Hyderabad"),
            "pune", new City("Pune", 18.5116, 73.8745, "FC Road, Pune"),
            "chennai", new City("Chennai", 13.0689, 80.2747, "T. Nagar, Chennai")
    );

    public static final List<String> SUPPORTED = List.of(
            "Bengaluru", "Mumbai", "Delhi", "Hyderabad", "Pune", "Chennai"
    );

    public static City parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return BY_KEY.get("bengaluru");
        }
        City c = BY_KEY.get(raw.trim().toLowerCase(Locale.ROOT));
        if (c == null) {
            throw new IllegalArgumentException("Unsupported city: " + raw + ". Supported: " + SUPPORTED);
        }
        return c;
    }
}
