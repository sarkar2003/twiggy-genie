package com.twiggy.genie;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

@Component
public class ConfirmationGate {
    private static final List<String> AFFIRMATIVE_TOKENS = List.of(
            "yes", "yeah", "yep", "yup", "confirm", "confirmed", "place it", "place the order",
            "go ahead", "proceed", "ok place", "okay place", "do it", "sure", "haan", "ha", "kar do", "kardo", "theek hai"
    );

    public boolean isAffirmative(String userText) {
        if (userText == null || userText.isBlank()) return false;
        String norm = userText.trim().toLowerCase(Locale.ROOT);
        if (norm.contains("no") && !norm.contains("no problem") && !norm.contains("no worries")) {
            return false;
        }
        for (String tok : AFFIRMATIVE_TOKENS) {
            if (norm.equals(tok) || norm.contains(tok)) {
                return true;
            }
        }
        return false;
    }
}
