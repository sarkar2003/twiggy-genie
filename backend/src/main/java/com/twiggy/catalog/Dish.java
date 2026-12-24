package com.twiggy.catalog;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record Dish(
        String id,
        @JsonProperty("restaurant_id") String restaurantId,
        String name,
        @JsonProperty("veg_type") String vegType,
        @JsonProperty("jain_friendly") boolean jainFriendly,
        @JsonProperty("spice_level") int spiceLevel,
        List<String> allergens,
        int price,
        @JsonProperty("prep_minutes") int prepMinutes,
        double rating
) {}
