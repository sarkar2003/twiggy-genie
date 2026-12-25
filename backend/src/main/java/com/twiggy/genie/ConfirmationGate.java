package com.twiggy.genie;

import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Code-level confirmation intent detector using word boundaries (never raw substring matches)
 * so words like "what"/"chaat" do not match "ha", "now" does not match "no", and multi-turn edits
 * like "yes, make it two" or "yes, swap paneer" are never misclassified as final order approval.
 */
@Component
public class ConfirmationGate {
    private static final Pattern NEGATIVE_OR_EDIT_PATTERN = Pattern.compile(
            "\\b(no|nope|nah|cancel|stop|wait|don't|dont|do not|never|mat|nahi|nahin|swap|change|replace|instead|remove|delete|make it|add another|actually)\\b"
    );

    private static final Pattern SAFE_NO_PHRASE = Pattern.compile(
            "\\b(no problem|no worries|no issues|no changes)\\b"
    );

    private static final Pattern AFFIRMATIVE_PATTERN = Pattern.compile(
            "\\b(yes|yeah|yep|yup|confirm|confirmed|confirming|ok|okay|sure|proceed|place it|place the order|place order|go ahead|do it|order it|approve|approved|haan|haa|ha|kar do|kardo|theek hai|thik hai|bilkul|pakka|chalo)\\b"
    );

    public boolean isAffirmative(String userText) {
        if (userText == null || userText.isBlank()) return false;
        String norm = userText.trim().toLowerCase(Locale.ROOT);
        String stripped = SAFE_NO_PHRASE.matcher(norm).replaceAll("");
        if (NEGATIVE_OR_EDIT_PATTERN.matcher(stripped).find()) {
            return false;
        }
        return AFFIRMATIVE_PATTERN.matcher(stripped).find();
    }
}
