package com.twiggy.order;

import com.twiggy.catalog.CatalogStore;
import com.twiggy.catalog.Dish;
import com.twiggy.catalog.Restaurant;
import com.twiggy.profile.UserProfile;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Component
public class Guardrails {
    private final CatalogStore catalog;

    public Guardrails(CatalogStore catalog) {
        this.catalog = catalog;
    }

    public void validateDish(UserProfile user, Restaurant r, Dish d) {
        if (!r.isOpen()) {
            throw new GuardrailException(
                    "RESTAURANT_CLOSED",
                    "Restaurant " + r.name() + " (" + r.id() + ") is currently closed and cannot accept orders.",
                    catalog.safeAlternatives(r.city(), null, user.diet(), user.allergens(), 3)
            );
        }
        if (!CatalogStore.isDietOk(user.diet(), d)) {
            throw new GuardrailException(
                    "DIET_VIOLATION",
                    "Dish '" + d.name() + "' (" + d.vegType() + ", jain=" + d.jainFriendly() + ") violates user diet '" + user.diet().code() + "'.",
                    catalog.safeAlternatives(r.city(), r.id(), user.diet(), user.allergens(), 3)
            );
        }
        Set<String> blocked = new HashSet<>(com.twiggy.profile.Allergen.normalizeAll(user.allergens()));
        List<String> hits = d.allergens().stream()
                .map(com.twiggy.profile.Allergen::normalize)
                .filter(blocked::contains)
                .distinct()
                .toList();
        if (!hits.isEmpty()) {
            throw new GuardrailException(
                    "ALLERGEN_VIOLATION",
                    "Dish '" + d.name() + "' contains blocked allergen(s): " + hits + ".",
                    catalog.safeAlternatives(r.city(), r.id(), user.diet(), user.allergens(), 3)
            );
        }
    }
}
