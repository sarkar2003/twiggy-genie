package com.twiggy.catalog;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.twiggy.profile.Diet;
import jakarta.annotation.PostConstruct;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.*;
import java.util.stream.Collectors;

@Component
public class CatalogStore {
    private final ObjectMapper mapper = new ObjectMapper();
    private Map<String, Restaurant> restaurantsById = Map.of();
    private Map<String, Dish> dishesById = Map.of();
    private Map<String, List<Dish>> dishesByRestaurant = Map.of();
    private List<Restaurant> allRestaurants = List.of();

    @PostConstruct
    public void load() throws IOException {
        List<Restaurant> restaurants;
        List<Dish> dishes;
        try (InputStream rIn = new ClassPathResource("data/restaurants.json").getInputStream();
             InputStream dIn = new ClassPathResource("data/dishes.json").getInputStream()) {
            restaurants = mapper.readValue(rIn, new TypeReference<>() {});
            dishes = mapper.readValue(dIn, new TypeReference<>() {});
        }
        this.allRestaurants = List.copyOf(restaurants);
        this.restaurantsById = restaurants.stream().collect(Collectors.toUnmodifiableMap(Restaurant::id, r -> r));
        this.dishesById = dishes.stream().collect(Collectors.toUnmodifiableMap(Dish::id, d -> d));
        this.dishesByRestaurant = dishes.stream().collect(Collectors.groupingBy(Dish::restaurantId, Collectors.toUnmodifiableList()));
    }

    public Optional<Restaurant> findRestaurant(String id) {
        return Optional.ofNullable(restaurantsById.get(id));
    }

    public Optional<Dish> findDish(String id) {
        return Optional.ofNullable(dishesById.get(id));
    }

    public List<Dish> menuFor(String restaurantId) {
        return dishesByRestaurant.getOrDefault(restaurantId, List.of());
    }

    public List<Restaurant> allRestaurants() {
        return allRestaurants;
    }

    public int minPrepMinutes(String restaurantId) {
        return menuFor(restaurantId).stream().mapToInt(Dish::prepMinutes).min().orElse(15);
    }

    public List<Map<String, Object>> safeAlternatives(String city, String preferredRestaurantId, Diet diet, List<String> userAllergens, int limit) {
        Set<String> blocked = new HashSet<>(userAllergens == null ? List.of() : userAllergens);
        List<Dish> candidates = new ArrayList<>();
        if (preferredRestaurantId != null) {
            for (Dish d : menuFor(preferredRestaurantId)) {
                if (isDietOk(diet, d) && d.allergens().stream().noneMatch(blocked::contains)) {
                    candidates.add(d);
                }
            }
        }
        if (candidates.size() < limit) {
            for (Restaurant r : allRestaurants) {
                if (!r.isOpen() || !r.city().equalsIgnoreCase(city) || r.id().equals(preferredRestaurantId)) continue;
                for (Dish d : menuFor(r.id())) {
                    if (isDietOk(diet, d) && d.allergens().stream().noneMatch(blocked::contains)) {
                        candidates.add(d);
                        if (candidates.size() >= limit * 3) break;
                    }
                }
                if (candidates.size() >= limit * 3) break;
            }
        }
        return candidates.stream()
                .sorted(Comparator.comparingDouble(Dish::rating).reversed())
                .limit(limit)
                .map(d -> {
                    Restaurant r = restaurantsById.get(d.restaurantId());
                    return Map.<String, Object>of(
                            "dish_id", d.id(),
                            "dish_name", d.name(),
                            "restaurant_id", d.restaurantId(),
                            "restaurant_name", r != null ? r.name() : d.restaurantId(),
                            "price", d.price(),
                            "veg_type", d.vegType(),
                            "jain_friendly", d.jainFriendly()
                    );
                })
                .toList();
    }

    public static boolean isDietOk(Diet diet, Dish d) {
        return switch (diet) {
            case JAIN -> "veg".equals(d.vegType()) && d.jainFriendly();
            case VEG -> "veg".equals(d.vegType());
            case EGGETARIAN -> "veg".equals(d.vegType()) || "egg".equals(d.vegType());
            case NONVEG -> true;
        };
    }
}
