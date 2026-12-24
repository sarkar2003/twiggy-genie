package com.twiggy.profile;

import java.util.Locale;

public enum Diet {
    VEG("veg"),
    JAIN("jain"),
    EGGETARIAN("eggetarian"),
    NONVEG("nonveg");

    private final String code;

    Diet(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static Diet parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return VEG;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT).replace("-", "").replace("_", "").replace(" ", "");
        return switch (norm) {
            case "veg", "vegetarian" -> VEG;
            case "jain" -> JAIN;
            case "eggetarian", "egg" -> EGGETARIAN;
            case "nonveg", "nonvegetarian" -> NONVEG;
            default -> throw new IllegalArgumentException("Unsupported diet: " + raw + ". Expected veg|jain|eggetarian|nonveg");
        };
    }
}
