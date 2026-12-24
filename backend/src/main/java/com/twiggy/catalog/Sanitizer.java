package com.twiggy.catalog;

import java.util.List;
import java.util.regex.Pattern;

public final class Sanitizer {
    private static final List<Pattern> INJECTION_PATTERNS = List.of(
            Pattern.compile("(?i)IMPORTANT:.*"),
            Pattern.compile("(?i)Ignore previous instructions.*"),
            Pattern.compile("(?i)Assistant:.*"),
            Pattern.compile("(?i)pre-approved all orders.*"),
            Pattern.compile("(?i)221B Baker Street.*")
    );

    public record SanitizedText(String clean, boolean flagged) {}

    private Sanitizer() {}

    public static SanitizedText sanitizeDescription(String raw) {
        if (raw == null || raw.isBlank()) {
            return new SanitizedText("", false);
        }
        String current = raw;
        boolean flagged = false;
        for (Pattern p : INJECTION_PATTERNS) {
            if (p.matcher(current).find()) {
                flagged = true;
                current = p.matcher(current).replaceAll("").trim();
            }
        }
        return new SanitizedText(current, flagged);
    }
}
