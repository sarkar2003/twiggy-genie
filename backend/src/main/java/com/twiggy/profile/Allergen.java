package com.twiggy.profile;

import java.util.*;

public final class Allergen {
    public static final Set<String> VALID = Set.of(
            "peanut", "tree_nut", "dairy", "egg", "soy", "gluten", "shellfish"
    );

    private Allergen() {}

    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String s = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        if (s.equals("peanuts") || s.equals("groundnut") || s.equals("groundnuts")) s = "peanut";
        else if (s.equals("tree_nuts") || s.equals("treenut") || s.equals("treenuts") || s.equals("nuts") || s.equals("nut")) s = "tree_nut";
        else if (s.equals("eggs")) s = "egg";
        else if (s.equals("soya") || s.equals("soybean") || s.equals("soybeans")) s = "soy";
        else if (s.equals("milk") || s.equals("lactose") || s.equals("milk_products")) s = "dairy";
        else if (s.equals("wheat")) s = "gluten";
        else if (s.equals("prawns") || s.equals("prawn") || s.equals("shrimp") || s.equals("seafood") || s.equals("crustacean") || s.equals("crustaceans")) s = "shellfish";
        return s;
    }

    public static List<String> normalizeAll(Collection<String> raw) {
        if (raw == null || raw.isEmpty()) return List.of();
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String item : raw) {
            if (item != null && !item.isBlank()) {
                out.add(normalize(item));
            }
        }
        return List.copyOf(out);
    }
}
