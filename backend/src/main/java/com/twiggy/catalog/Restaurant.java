package com.twiggy.catalog;

import com.fasterxml.jackson.annotation.JsonProperty;

public record Restaurant(
        String id,
        String name,
        String city,
        String cuisine,
        String description,
        double lat,
        double lng,
        double rating,
        @JsonProperty("open_hours") String openHours,
        @JsonProperty("is_open") boolean isOpen,
        @JsonProperty("price_band") int priceBand
) {}
