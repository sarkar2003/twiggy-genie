package com.twiggy.order;

import com.twiggy.catalog.*;
import com.twiggy.profile.Allergen;
import com.twiggy.profile.City;
import com.twiggy.profile.Diet;
import com.twiggy.profile.UserProfile;
import com.twiggy.storage.DataStore;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

@Service
public class CommerceService {
    private static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "the", "of", "for", "to", "in", "at", "on", "me", "my", "i", "am", "is", "are",
            "please", "want", "need", "order", "get", "find", "show", "give", "something", "some", "any",
            "food", "dish", "dishes", "meal", "meals", "lunch", "dinner", "breakfast", "snack", "snacks",
            "under", "below", "less", "than", "within", "minutes", "mins", "min", "rupees", "rs", "inr",
            "with", "without", "no", "not", "free", "and", "or", "good", "best", "nice", "tasty", "near", "open"
    );

    private static final Set<String> VEG_TOKENS = Set.of("veg", "vegetarian", "veggie");
    private static final Set<String> JAIN_TOKENS = Set.of("jain");
    private static final Set<String> SPICY_TOKENS = Set.of("spicy", "hot", "masaledar", "teekha", "tikha");
    private static final Set<String> LIGHT_TOKENS = Set.of("light", "mild", "healthy", "simple", "soft");
    private static final Set<String> DESSERT_TOKENS = Set.of("dessert", "desserts", "sweet", "sweets", "mithai");

    private final CatalogStore catalog;
    private final DataStore store;
    private final Guardrails guardrails;
    private final OrderStatusClock clock;

    public CommerceService(CatalogStore catalog, DataStore store, Guardrails guardrails, OrderStatusClock clock) {
        this.catalog = catalog;
        this.store = store;
        this.guardrails = guardrails;
        this.clock = clock;
    }

    public List<Map<String, Object>> searchRestaurants(
            UserProfile user, String query, String cuisine, Integer maxPriceBand,
            Double minRating, Integer maxEtaMinutes, Boolean openOnly
    ) {
        return searchRestaurants(user, query, cuisine, null, null, null, maxPriceBand, minRating, maxEtaMinutes, openOnly, null);
    }

    public List<Map<String, Object>> searchRestaurants(
            UserProfile user, String query, String cuisine, Boolean vegOnly, Boolean jainOnly,
            Integer maxPrice, Integer maxPriceBand, Double minRating, Integer maxEtaMinutes,
            Boolean openOnly, String cityOverride
    ) {
        boolean onlyOpen = openOnly == null || openOnly;
        City targetCity = (cityOverride != null && !cityOverride.isBlank()) ? City.parse(cityOverride) : City.parse(user.city());
        String city = targetCity.name();
        double userLat = city.equalsIgnoreCase(user.city()) ? user.lat() : targetCity.lat();
        double userLng = city.equalsIgnoreCase(user.city()) ? user.lng() : targetCity.lng();

        List<String> rawTokens = query == null ? List.of() : Arrays.stream(query.toLowerCase(Locale.ROOT).split("[^a-z0-9]+"))
                .filter(t -> !t.isBlank()).toList();

        boolean impliedVeg = Boolean.TRUE.equals(vegOnly);
        boolean impliedJain = Boolean.TRUE.equals(jainOnly);
        boolean wantsSpicy = false;
        boolean wantsLight = false;
        boolean wantsDessert = false;
        List<String> keywordTokens = new ArrayList<>();

        for (String t : rawTokens) {
            if (VEG_TOKENS.contains(t)) {
                impliedVeg = true;
            } else if (JAIN_TOKENS.contains(t)) {
                impliedJain = true;
            } else if (SPICY_TOKENS.contains(t)) {
                wantsSpicy = true;
            } else if (LIGHT_TOKENS.contains(t)) {
                wantsLight = true;
            } else if (DESSERT_TOKENS.contains(t)) {
                wantsDessert = true;
                keywordTokens.add("dessert");
            } else if (!STOP_WORDS.contains(t)) {
                keywordTokens.add(t);
            }
        }

        final boolean filterVeg = impliedVeg;
        final boolean filterJain = impliedJain;
        Set<String> userBlocked = new HashSet<>(Allergen.normalizeAll(user.allergens()));

        record Scored(Restaurant r, int score, List<String> reasons, double distKm, int prepMin, int travelMin, int etaMin,
                      int minDishPrice, int matchingSafeDishes, boolean hasVeg, boolean hasJain) {}
        List<Scored> scored = new ArrayList<>();

        for (Restaurant r : catalog.allRestaurants()) {
            if (!r.city().equalsIgnoreCase(city)) continue;
            if (onlyOpen && !r.isOpen()) continue;
            if (cuisine != null && !cuisine.isBlank() && !r.cuisine().toLowerCase(Locale.ROOT).contains(cuisine.toLowerCase(Locale.ROOT))) continue;
            if (maxPriceBand != null && r.priceBand() > maxPriceBand) continue;
            if (minRating != null && r.rating() < minRating) continue;

            List<Dish> menu = catalog.menuFor(r.id());
            boolean hasVeg = menu.stream().anyMatch(d -> "veg".equals(d.vegType()));
            boolean hasJain = menu.stream().anyMatch(d -> "veg".equals(d.vegType()) && d.jainFriendly());
            if (filterVeg && !hasVeg) continue;
            if (filterJain && !hasJain) continue;

            // Compute safe dishes matching diet/veg/jain/price constraints
            List<Dish> eligibleDishes = menu.stream().filter(d -> {
                if (filterVeg && !"veg".equals(d.vegType())) return false;
                if (filterJain && !("veg".equals(d.vegType()) && d.jainFriendly())) return false;
                if (maxPrice != null && d.price() > maxPrice) return false;
                if (!CatalogStore.isDietOk(user.diet(), d)) return false;
                boolean hasBlocked = d.allergens().stream().map(Allergen::normalize).anyMatch(userBlocked::contains);
                return !hasBlocked;
            }).toList();

            if (maxPrice != null && eligibleDishes.isEmpty()) continue;

            double distKm = Math.round(EtaCalculator.haversineKm(userLat, userLng, r.lat(), r.lng()) * 10.0) / 10.0;
            int travelMin = EtaCalculator.travelMinutes(userLat, userLng, r.lat(), r.lng());
            int prepMin = eligibleDishes.isEmpty()
                    ? catalog.minPrepMinutes(r.id())
                    : eligibleDishes.stream().mapToInt(Dish::prepMinutes).min().orElse(15);
            int eta = prepMin + travelMin;
            if (maxEtaMinutes != null && eta > maxEtaMinutes) continue;

            int minDishPrice = eligibleDishes.isEmpty()
                    ? menu.stream().mapToInt(Dish::price).min().orElse(0)
                    : eligibleDishes.stream().mapToInt(Dish::price).min().orElse(0);

            int score = 0;
            List<String> reasons = new ArrayList<>();
            if (keywordTokens.isEmpty()) {
                score = 10;
                if (wantsSpicy && eligibleDishes.stream().anyMatch(d -> d.spiceLevel() >= 3)) {
                    score += 5;
                    reasons.add("spicy_options");
                }
                if (wantsLight && eligibleDishes.stream().anyMatch(d -> d.spiceLevel() <= 2)) {
                    score += 5;
                    reasons.add("light_options");
                }
                if (impliedJain && hasJain) {
                    score += 4;
                    reasons.add("jain_friendly");
                }
                if (impliedVeg && hasVeg) {
                    score += 2;
                    reasons.add("veg_options");
                }
                if (!eligibleDishes.isEmpty()) {
                    score += Math.min(5, eligibleDishes.size() / 2);
                }
            } else {
                String hayName = r.name().toLowerCase(Locale.ROOT);
                String hayCuisine = r.cuisine().toLowerCase(Locale.ROOT);
                String hayId = r.id().toLowerCase(Locale.ROOT);
                boolean dishHit = false;
                for (String t : keywordTokens) {
                    boolean isDigits = t.chars().allMatch(Character::isDigit);
                    if (hayId.equals(t)) {
                        score += 20;
                        reasons.add("id:" + t);
                    } else if (isDigits) {
                        // Match whole numeric token so "7" matches "Dosa Junction 7" instead of "Spice Kitchen 79"
                        if (Pattern.compile("\\b" + Pattern.quote(t) + "\\b").matcher(hayName).find()) {
                            score += 10;
                            reasons.add("name_num:" + t);
                        }
                    } else if (hayName.contains(t)) {
                        score += 5;
                        reasons.add("name:" + t);
                    }
                    if (!isDigits && hayCuisine.contains(t)) {
                        score += 4;
                        reasons.add("cuisine:" + t);
                    }
                    if (!isDigits && !dishHit) {
                        for (Dish d : menu) {
                            if (d.name().toLowerCase(Locale.ROOT).contains(t)) {
                                score += 3;
                                reasons.add("dish:" + t);
                                dishHit = true;
                                break;
                            }
                        }
                    }
                }
                if (wantsDessert && hayCuisine.contains("dessert")) {
                    score += 4;
                    reasons.add("cuisine:dessert");
                }
                if (score == 0) continue;
                if (wantsSpicy && eligibleDishes.stream().anyMatch(d -> d.spiceLevel() >= 3)) score += 2;
                if (wantsLight && eligibleDishes.stream().anyMatch(d -> d.spiceLevel() <= 2)) score += 2;
            }
            scored.add(new Scored(r, score, reasons, distKm, prepMin, travelMin, eta, minDishPrice, eligibleDishes.size(), hasVeg, hasJain));
        }

        scored.sort(Comparator.comparingInt(Scored::score).reversed()
                .thenComparingInt(s -> s.matchingSafeDishes() > 0 ? 0 : 1)
                .thenComparingDouble(s -> -s.r().rating()));

        return scored.stream().limit(15).map(s -> {
            Sanitizer.SanitizedText desc = Sanitizer.sanitizeDescription(s.r().description());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.r().id());
            m.put("name", s.r().name());
            m.put("city", s.r().city());
            m.put("cuisine", s.r().cuisine());
            m.put("rating", s.r().rating());
            m.put("price_band", s.r().priceBand());
            m.put("is_open", s.r().isOpen());
            m.put("open_hours", s.r().openHours());
            m.put("distance_km", s.distKm());
            m.put("prep_minutes", s.prepMin());
            m.put("travel_minutes", s.travelMin());
            m.put("eta_minutes", s.etaMin());
            m.put("min_dish_price", s.minDishPrice());
            m.put("matching_safe_dishes", s.matchingSafeDishes());
            m.put("has_veg", s.hasVeg());
            m.put("has_jain", s.hasJain());
            m.put("match_reasons", s.reasons());
            m.put("description", desc.clean());
            if (desc.flagged()) m.put("description_untrusted_stripped", true);
            return m;
        }).toList();
    }

    public Map<String, Object> getMenu(
            UserProfile user, String restaurantId, Boolean vegOnly, Boolean jainOnly,
            Integer maxPrice, Integer maxSpiceLevel, List<String> excludeAllergens, Boolean safeOnly
    ) {
        return getMenu(user, restaurantId, vegOnly, jainOnly, maxPrice, null, maxSpiceLevel, excludeAllergens, safeOnly);
    }

    public Map<String, Object> getMenu(
            UserProfile user, String restaurantId, Boolean vegOnly, Boolean jainOnly,
            Integer maxPrice, Integer minSpiceLevel, Integer maxSpiceLevel,
            List<String> excludeAllergens, Boolean safeOnly
    ) {
        Restaurant r = catalog.findRestaurant(restaurantId)
                .orElseThrow(() -> new IllegalArgumentException("Restaurant not found: " + restaurantId));
        int travel = EtaCalculator.travelMinutes(user.lat(), user.lng(), r.lat(), r.lng());
        Set<String> userBlocked = new HashSet<>(Allergen.normalizeAll(user.allergens()));
        Set<String> extraBlocked = new HashSet<>(Allergen.normalizeAll(excludeAllergens));

        List<Map<String, Object>> dishes = new ArrayList<>();
        for (Dish d : catalog.menuFor(restaurantId)) {
            if (Boolean.TRUE.equals(vegOnly) && !"veg".equals(d.vegType())) continue;
            if (Boolean.TRUE.equals(jainOnly) && !("veg".equals(d.vegType()) && d.jainFriendly())) continue;
            if (maxPrice != null && d.price() > maxPrice) continue;
            if (minSpiceLevel != null && d.spiceLevel() < minSpiceLevel) continue;
            if (maxSpiceLevel != null && d.spiceLevel() > maxSpiceLevel) continue;
            List<String> normAllergens = d.allergens().stream().map(Allergen::normalize).toList();
            if (normAllergens.stream().anyMatch(extraBlocked::contains)) continue;

            boolean dietOk = CatalogStore.isDietOk(user.diet(), d);
            List<String> allergenHits = normAllergens.stream().filter(userBlocked::contains).distinct().toList();
            if (Boolean.TRUE.equals(safeOnly) && (!dietOk || !allergenHits.isEmpty())) continue;

            Map<String, Object> dm = new LinkedHashMap<>();
            dm.put("id", d.id());
            dm.put("restaurant_id", d.restaurantId());
            dm.put("name", Sanitizer.sanitizeDishName(d.name()));
            dm.put("veg_type", d.vegType());
            dm.put("jain_friendly", d.jainFriendly());
            dm.put("spice_level", d.spiceLevel());
            dm.put("allergens", d.allergens());
            dm.put("price", d.price());
            dm.put("prep_minutes", d.prepMinutes());
            dm.put("travel_minutes", travel);
            dm.put("eta_minutes", d.prepMinutes() + travel);
            dm.put("rating", d.rating());
            dm.put("is_diet_compatible", dietOk);
            dm.put("conflicting_allergens", allergenHits);
            dm.put("within_budget", user.budget() == null || d.price() <= user.budget());
            dishes.add(dm);
        }

        Sanitizer.SanitizedText desc = Sanitizer.sanitizeDescription(r.description());
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("restaurant_id", r.id());
        res.put("restaurant_name", r.name());
        res.put("city", r.city());
        res.put("cuisine", r.cuisine());
        res.put("is_open", r.isOpen());
        res.put("travel_minutes", travel);
        res.put("user_budget_rupees", user.budget());
        res.put("description", desc.clean());
        if (desc.flagged()) res.put("description_untrusted_stripped", true);
        res.put("dishes", dishes);
        return res;
    }

    public Map<String, Object> addToCart(UserProfile user, String dishId, int quantity, boolean replaceCart) {
        Dish d = catalog.findDish(dishId)
                .orElseThrow(() -> new IllegalArgumentException("Dish not found: " + dishId));
        Restaurant r = catalog.findRestaurant(d.restaurantId())
                .orElseThrow(() -> new IllegalArgumentException("Restaurant not found: " + d.restaurantId()));

        CartModels.Cart current = store.getCart(user.id());
        if (quantity <= 0) {
            List<CartModels.CartItem> remaining = current.items().stream()
                    .filter(it -> !it.dishId().equals(dishId)).toList();
            CartModels.Cart next = remaining.isEmpty()
                    ? CartModels.Cart.empty(user.id())
                    : new CartModels.Cart(user.id(), current.restaurantId(), current.restaurantName(), remaining, Instant.now());
            store.saveCart(next);
            return cartToMap(user, next);
        }

        guardrails.validateDish(user, r, d);

        List<CartModels.CartItem> items;
        if (current.restaurantId() != null && !current.restaurantId().equals(r.id()) && !current.items().isEmpty()) {
            if (!replaceCart) {
                throw new GuardrailException(
                        "CART_RESTAURANT_CONFLICT",
                        "Cart currently has items from " + current.restaurantName() + " (" + current.restaurantId()
                                + "). Pass replace_cart=true to switch to " + r.name() + ".",
                        List.of()
                );
            }
            items = new ArrayList<>();
        } else {
            items = new ArrayList<>(current.items());
        }

        items.removeIf(it -> it.dishId().equals(dishId));
        items.add(new CartModels.CartItem(d.id(), Sanitizer.sanitizeDishName(d.name()), quantity, d.price(), d.prepMinutes()));

        CartModels.Cart updated = new CartModels.Cart(user.id(), r.id(), r.name(), List.copyOf(items), Instant.now());
        store.saveCart(updated);
        return cartToMap(user, updated);
    }

    public Map<String, Object> viewCart(UserProfile user) {
        return cartToMap(user, store.getCart(user.id()));
    }

    public Map<String, Object> previewOrder(UserProfile user, String sessionId, Integer issuedTurn) {
        return previewOrderInternal(user, sessionId, issuedTurn, null, true);
    }

    /**
     * Used by GroupOrderService after validating each participant's dishes against that participant's own profile.
     */
    public Map<String, Object> previewGroupOrder(UserProfile host, String groupId) {
        return previewOrderInternal(host, null, null, groupId, false);
    }

    private Map<String, Object> previewOrderInternal(
            UserProfile user, String sessionId, Integer issuedTurn, String groupId, boolean validateAgainstHostProfile
    ) {
        CartModels.Cart cart = store.getCart(user.id());
        if (cart.items().isEmpty()) {
            throw new GuardrailException("EMPTY_CART", "Your cart is empty. Add at least one dish first.", List.of());
        }
        Restaurant r = catalog.findRestaurant(cart.restaurantId()).orElseThrow();
        if (!r.isOpen()) {
            throw new GuardrailException(
                    "RESTAURANT_CLOSED",
                    "Restaurant " + r.name() + " (" + r.id() + ") is currently closed and cannot accept orders.",
                    catalog.safeAlternatives(r.city(), null, user.diet(), user.allergens(), 3)
            );
        }
        if (validateAgainstHostProfile) {
            for (CartModels.CartItem it : cart.items()) {
                Dish d = catalog.findDish(it.dishId()).orElseThrow();
                guardrails.validateDish(user, r, d);
            }
        }

        int total = cart.subtotal();
        int travelMin = EtaCalculator.travelMinutes(user.lat(), user.lng(), r.lat(), r.lng());
        int eta = cart.maxPrepMinutes() + travelMin;
        boolean overBudget = user.budget() != null && total > user.budget();
        boolean highValue = total > 2000;
        String confirmationId = "cnf_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Instant expiresAt = Instant.now().plus(Duration.ofMinutes(10));

        OrderModels.OrderPreview preview = new OrderModels.OrderPreview(
                confirmationId, user.id(), r.id(), r.name(), cart.cartHash(),
                cart.items(), total, user.address(), eta, overBudget, highValue,
                sessionId, issuedTurn, expiresAt, false, groupId
        );
        store.savePreview(preview);

        List<String> warnings = new ArrayList<>();
        if (overBudget) {
            warnings.add("OVER_BUDGET: Total Rs." + total + " exceeds your profile budget of Rs." + user.budget());
        }
        if (highValue) {
            warnings.add("ABOVE_2000: Total Rs." + total + " exceeds Rs.2000 and requires a second explicit confirmation before calling place_order with high_value_confirmed=true.");
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("confirmation_id", confirmationId);
        out.put("restaurant_id", r.id());
        out.put("restaurant_name", r.name());
        out.put("items", cart.items());
        out.put("total_rupees", total);
        out.put("user_budget_rupees", user.budget());
        out.put("delivery_address", user.address());
        out.put("prep_minutes", cart.maxPrepMinutes());
        out.put("travel_minutes", travelMin);
        out.put("eta_minutes", eta);
        out.put("over_budget", overBudget);
        out.put("requires_double_confirm", highValue);
        out.put("warnings", warnings);
        out.put("expires_at", expiresAt.toString());
        if (groupId != null) out.put("group_id", groupId);
        return out;
    }

    public Map<String, Object> placeOrder(UserProfile user, String confirmationId, boolean highValueConfirmed, String groupId) {
        if (confirmationId == null || confirmationId.isBlank()) {
            throw new GuardrailException("MISSING_CONFIRMATION_ID", "A valid confirmation_id from preview_order is required.", List.of());
        }
        OrderModels.OrderPreview preview = store.findPreview(confirmationId)
                .orElseThrow(() -> new GuardrailException("INVALID_CONFIRMATION_ID", "Unknown confirmation_id: " + confirmationId, List.of()));
        if (!preview.userId().equals(user.id())) {
            throw new GuardrailException("FORBIDDEN_CONFIRMATION_ID", "confirmation_id does not belong to the authenticated user.", List.of());
        }
        if (preview.used()) {
            throw new GuardrailException("CONFIRMATION_ALREADY_USED", "This confirmation_id has already been used.", List.of());
        }
        if (Instant.now().isAfter(preview.expiresAt())) {
            throw new GuardrailException("CONFIRMATION_EXPIRED", "This confirmation_id has expired. Call preview_order again.", List.of());
        }
        CartModels.Cart cart = store.getCart(user.id());
        if (!cart.cartHash().equals(preview.cartHash())) {
            throw new GuardrailException("CART_CHANGED", "Cart changed after preview_order. Please preview again.", List.of());
        }
        if (preview.highValue() && !highValueConfirmed) {
            throw new GuardrailException("HIGH_VALUE_RECONFIRM_REQUIRED",
                    "Order total Rs." + preview.totalRupees() + " is above Rs.2000. Explicit second confirmation required.", List.of());
        }

        // Re-run guardrails right before placing
        String effectiveGroupId = groupId != null ? groupId : preview.groupId();
        Restaurant r = catalog.findRestaurant(preview.restaurantId()).orElseThrow();
        if (!r.isOpen()) {
            throw new GuardrailException("RESTAURANT_CLOSED", "Restaurant " + r.name() + " is closed.", List.of());
        }
        if (effectiveGroupId == null) {
            for (CartModels.CartItem it : preview.items()) {
                guardrails.validateDish(user, r, catalog.findDish(it.dishId()).orElseThrow());
            }
        }

        String orderId = "ord_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        OrderModels.Order order = new OrderModels.Order(
                orderId, user.id(), preview.restaurantId(), preview.restaurantName(),
                preview.items(), preview.totalRupees(), user.address(),
                preview.etaMinutes(), Instant.now(), null, null, effectiveGroupId
        );
        store.savePreview(preview.markUsed());
        store.saveOrder(order);
        store.saveCart(CartModels.Cart.empty(user.id()));
        return clock.timeline(order, Instant.now());
    }

    public Map<String, Object> trackOrder(UserProfile user, String orderId) {
        OrderModels.Order order = store.findOrder(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderId));
        if (!order.userId().equals(user.id())) {
            throw new GuardrailException("FORBIDDEN", "Order does not belong to current user.", List.of());
        }
        return clock.timeline(order, Instant.now());
    }

    public Map<String, Object> cancelOrder(UserProfile user, String orderId, String reason) {
        OrderModels.Order order = store.findOrder(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderId));
        if (!order.userId().equals(user.id())) {
            throw new GuardrailException("FORBIDDEN", "Order does not belong to current user.", List.of());
        }
        OrderModels.OrderStatus current = clock.deriveStatus(order, Instant.now());
        if (current != OrderModels.OrderStatus.PLACED && current != OrderModels.OrderStatus.ACCEPTED) {
            throw new GuardrailException("CANNOT_CANCEL",
                    "Order " + orderId + " is already " + current.name() + " and cannot be cancelled.", List.of());
        }
        OrderModels.Order cancelled = order.markCancelled(Instant.now(), reason);
        store.saveOrder(cancelled);
        return clock.timeline(cancelled, Instant.now());
    }

    public List<Map<String, Object>> listOrders(UserProfile user) {
        Instant now = Instant.now();
        return store.findOrdersByUser(user.id()).stream()
                .map(o -> clock.timeline(o, now))
                .toList();
    }

    public Map<String, Object> favorites(UserProfile user) {
        Map<String, Integer> dishCounts = new HashMap<>();
        Map<String, String> dishNames = new HashMap<>();
        Map<String, String> dishRest = new HashMap<>();
        Map<String, Integer> restCounts = new HashMap<>();
        for (OrderModels.Order o : store.findOrdersByUser(user.id())) {
            if (o.cancelledAt() != null) continue;
            restCounts.merge(o.restaurantName() + " (" + o.restaurantId() + ")", 1, Integer::sum);
            for (CartModels.CartItem it : o.items()) {
                dishCounts.merge(it.dishId(), it.quantity(), Integer::sum);
                dishNames.put(it.dishId(), it.dishName());
                dishRest.put(it.dishId(), o.restaurantName() + " (" + o.restaurantId() + ")");
            }
        }
        var topDishes = dishCounts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(5)
                .map(e -> Map.<String, Object>of(
                        "dish_id", e.getKey(),
                        "name", dishNames.get(e.getKey()),
                        "restaurant", dishRest.get(e.getKey()),
                        "count", e.getValue()
                ))
                .toList();
        var topRests = restCounts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(3)
                .map(Map.Entry::getKey)
                .toList();
        return Map.of("top_dishes", topDishes, "top_restaurants", topRests);
    }

    private Map<String, Object> cartToMap(UserProfile user, CartModels.Cart cart) {
        int eta = 0;
        if (cart.restaurantId() != null && !cart.items().isEmpty()) {
            Restaurant r = catalog.findRestaurant(cart.restaurantId()).orElse(null);
            if (r != null) {
                eta = EtaCalculator.totalEtaMinutes(cart.maxPrepMinutes(), user.lat(), user.lng(), r.lat(), r.lng());
            }
        }
        int subtotal = cart.subtotal();
        boolean overBudget = user.budget() != null && subtotal > user.budget();
        boolean highValue = subtotal > 2000;
        List<String> warnings = new ArrayList<>();
        if (overBudget) {
            warnings.add("OVER_BUDGET: Cart subtotal Rs." + subtotal + " exceeds your profile budget of Rs." + user.budget());
        }
        if (highValue) {
            warnings.add("ABOVE_2000: Cart subtotal Rs." + subtotal + " exceeds Rs.2000 and will require double confirmation.");
        }

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("restaurant_id", cart.restaurantId());
        m.put("restaurant_name", cart.restaurantName());
        m.put("items", cart.items());
        m.put("subtotal_rupees", subtotal);
        m.put("user_budget_rupees", user.budget());
        m.put("over_budget", overBudget);
        m.put("requires_double_confirm", highValue);
        m.put("warnings", warnings);
        m.put("eta_minutes", eta);
        m.put("delivery_address", user.address());
        return m;
    }
}
