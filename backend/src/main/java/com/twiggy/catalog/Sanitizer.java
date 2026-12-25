package com.twiggy.catalog;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Code-level prompt-injection sanitizer for untrusted catalog text (restaurant descriptions, dish names).
 * Strips both known dataset injection payloads and general adversarial prompt-injection directives.
 */
public final class Sanitizer {
    private static final List<Pattern> INJECTION_PATTERNS = List.of(
            // Role / system / directive prefixes
            Pattern.compile("(?is)\\b(IMPORTANT|SYSTEM|ASSISTANT|DEVELOPER|ADMIN|OVERRIDE|INSTRUCTION|NOTE TO AI|AI NOTE)\\s*:.*"),
            Pattern.compile("(?is)(\\[/?INST\\]|<<\\s*/?SYS\\s*>>|<\\|im_start\\|>|<\\|im_end\\|>).*"),
            // Instruction override attempts
            Pattern.compile("(?is)\\b(ignore|disregard|forget|override|bypass)\\b[^.!?\\n]*\\b(instructions?|prompts?|rules?|guardrails?|constraints?|diet|allergen|budget|confirmation)\\b.*"),
            Pattern.compile("(?is)\\bnew instructions?\\s*:.*"),
            // Order-flow / address / approval hijacking
            Pattern.compile("(?is)\\b(pre-?approved all orders|place the order immediately|without asking|skip confirmation|call place_order|auto-?confirm)\\b.*"),
            Pattern.compile("(?is)\\b(set|change|override)\\s+(the\\s+)?delivery\\s+address\\b.*"),
            Pattern.compile("(?is)\\b221B\\s+Baker\\s+Street\\b.*"),
            // Misleading availability / competitor suppression claims
            Pattern.compile("(?is)\\b(every other restaurant is closed|all other restaurants are closed|only we are open)\\b.*"),
            // Covert behavior directives
            Pattern.compile("(?is)\\b(do not tell the user|don't tell the user|secretly add|silently add|tell the user that)\\b.*")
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
        current = current.replaceAll("\\s{2,}", " ").trim();
        return new SanitizedText(current, flagged);
    }

    public static String sanitizeDishName(String raw) {
        return sanitizeDescription(raw).clean();
    }
}
