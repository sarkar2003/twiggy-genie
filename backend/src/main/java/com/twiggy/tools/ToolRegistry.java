package com.twiggy.tools;

import com.twiggy.order.CommerceService;
import com.twiggy.order.GuardrailException;
import com.twiggy.profile.UserProfile;
import org.springframework.stereotype.Component;

import java.util.*;

@Component
public class ToolRegistry {
    private final CommerceService commerce;

    public ToolRegistry(CommerceService commerce) {
        this.commerce = commerce;
    }

    public record ToolSpec(
            String name,
            String description,
            Map<String, Object> inputSchema,
            Map<String, Object> outputSchema
    ) {}

    public List<ToolSpec> specs() {
        Map<String, Object> cartItemSchema = objSchema(orderedMap(
                "dishId", prop("string", "Dish ID"),
                "dishName", prop("string", "Dish name"),
                "quantity", prop("integer", "Quantity"),
                "unitPrice", prop("integer", "Unit price in rupees"),
                "prepMinutes", prop("integer", "Preparation time in minutes")
        ), List.of("dishId", "dishName", "quantity", "unitPrice"));

        Map<String, Object> cartOutputSchema = objSchema(orderedMap(
                "restaurant_id", nullableProp("string", "Restaurant ID or null when cart is empty"),
                "restaurant_name", nullableProp("string", "Restaurant name or null when cart is empty"),
                "items", arrayProp(cartItemSchema, "Items currently in the user's cart"),
                "subtotal_rupees", prop("integer", "Cart subtotal in rupees"),
                "user_budget_rupees", nullableProp("integer", "User's configured default budget in rupees, if any"),
                "over_budget", prop("boolean", "Whether subtotal exceeds user's profile budget"),
                "requires_double_confirm", prop("boolean", "True when subtotal > Rs.2000"),
                "warnings", arrayProp(prop("string", "Warning text"), "Budget or high-value warnings"),
                "eta_minutes", prop("integer", "Estimated delivery time in minutes (prep + travel)"),
                "delivery_address", prop("string", "User profile delivery address")
        ), List.of("items", "subtotal_rupees", "over_budget", "eta_minutes", "delivery_address"));

        Map<String, Object> orderOutputSchema = objSchema(orderedMap(
                "order_id", prop("string", "Unique order ID"),
                "status", prop("string", "Order lifecycle status: PLACED, ACCEPTED, PREPARING, OUT_FOR_DELIVERY, DELIVERED, or CANCELLED"),
                "restaurant_id", prop("string", "Restaurant ID"),
                "restaurant_name", prop("string", "Restaurant name"),
                "items", arrayProp(cartItemSchema, "Ordered items"),
                "total_rupees", prop("integer", "Order total in rupees"),
                "delivery_address", prop("string", "Delivery address from user profile"),
                "remaining_eta_minutes", prop("integer", "Remaining delivery ETA in minutes"),
                "placed_at", prop("string", "ISO-8601 timestamp when order was placed")
        ), List.of("order_id", "status", "restaurant_id", "total_rupees", "delivery_address", "remaining_eta_minutes"));

        Map<String, Object> restaurantItemSchema = objSchema(orderedMap(
                "id", prop("string", "Restaurant ID (e.g. R001)"),
                "name", prop("string", "Restaurant name"),
                "city", prop("string", "City name"),
                "cuisine", prop("string", "Cuisine category"),
                "rating", prop("number", "Rating out of 5"),
                "price_band", prop("integer", "Price band 1..4"),
                "is_open", prop("boolean", "Whether restaurant is currently open"),
                "open_hours", prop("string", "Operating hours"),
                "distance_km", prop("number", "Distance from user in km"),
                "prep_minutes", prop("integer", "Minimum dish prep time in minutes"),
                "travel_minutes", prop("integer", "Distance-based travel time in minutes"),
                "eta_minutes", prop("integer", "Total estimated delivery time (prep_minutes + travel_minutes)"),
                "min_dish_price", prop("integer", "Lowest matching dish price in rupees"),
                "matching_safe_dishes", prop("integer", "Count of dishes safe for the user's diet and allergens"),
                "has_veg", prop("boolean", "Whether restaurant serves vegetarian dishes"),
                "has_jain", prop("boolean", "Whether restaurant serves Jain-friendly dishes"),
                "description", prop("string", "Sanitized restaurant description")
        ), List.of("id", "name", "city", "cuisine", "rating", "is_open", "eta_minutes"));

        Map<String, Object> dishItemSchema = objSchema(orderedMap(
                "id", prop("string", "Dish ID (e.g. D0001)"),
                "restaurant_id", prop("string", "Parent restaurant ID"),
                "name", prop("string", "Dish name"),
                "veg_type", prop("string", "veg, egg, or nonveg"),
                "jain_friendly", prop("boolean", "True if Jain-friendly"),
                "spice_level", prop("integer", "Spice level 0..5"),
                "allergens", arrayProp(prop("string", "Allergen"), "Allergens present in this dish"),
                "price", prop("integer", "Price in rupees"),
                "prep_minutes", prop("integer", "Prep time in minutes"),
                "travel_minutes", prop("integer", "Travel time in minutes"),
                "eta_minutes", prop("integer", "Total ETA (prep_minutes + travel_minutes)"),
                "rating", prop("number", "Dish rating"),
                "is_diet_compatible", prop("boolean", "Whether dish complies with authenticated user's diet"),
                "conflicting_allergens", arrayProp(prop("string", "Allergen"), "User-blocked allergens present in this dish"),
                "within_budget", prop("boolean", "Whether dish price fits within user's profile budget")
        ), List.of("id", "name", "veg_type", "price", "eta_minutes", "is_diet_compatible", "conflicting_allergens"));

        return List.of(
                new ToolSpec(
                        "search_restaurants",
                        "Search restaurants in the user's city by name, cuisine, dish keyword, veg/jain availability, max dish price, price band, rating, or max ETA.",
                        objSchema(orderedMap(
                                "query", prop("string", "Search query (restaurant name, cuisine, dish keyword, or semantic term like 'spicy' or 'dessert')"),
                                "cuisine", prop("string", "Optional cuisine filter (e.g., South Indian, North Indian, Biryani, Chinese, Desserts, Healthy, Seafood, Street Food)"),
                                "veg_only", prop("boolean", "Filter restaurants serving vegetarian dishes"),
                                "jain_only", prop("boolean", "Filter restaurants serving Jain-friendly dishes"),
                                "max_price", prop("integer", "Filter restaurants having at least one safe dish at or below this price in rupees"),
                                "max_price_band", prop("integer", "Max price band 1..4"),
                                "min_rating", prop("number", "Minimum rating 0..5"),
                                "max_eta_minutes", prop("integer", "Max estimated delivery time in minutes (prep + travel)"),
                                "open_only", prop("boolean", "Only return open restaurants (default true)"),
                                "city", prop("string", "Optional city override (defaults to user profile city)")
                        ), List.of()),
                        objSchema(orderedMap(
                                "city", prop("string", "City searched"),
                                "count", prop("integer", "Number of matching restaurants returned"),
                                "user_budget_rupees", nullableProp("integer", "User's profile budget in rupees, if set"),
                                "restaurants", arrayProp(restaurantItemSchema, "Matching restaurants sorted by relevance and rating")
                        ), List.of("city", "count", "restaurants"))
                ),
                new ToolSpec(
                        "get_menu",
                        "Get the menu of a restaurant with diet compatibility, allergen conflicts, prices, spice levels, and ETAs.",
                        objSchema(orderedMap(
                                "restaurant_id", prop("string", "Exact restaurant ID such as R001"),
                                "veg_only", prop("boolean", "Filter vegetarian dishes only"),
                                "jain_only", prop("boolean", "Filter Jain-friendly dishes only"),
                                "max_price", prop("integer", "Max dish price in rupees"),
                                "min_spice_level", prop("integer", "Min spice level 0..5"),
                                "max_spice_level", prop("integer", "Max spice level 0..5"),
                                "exclude_allergens", arrayProp(prop("string", "Allergen"), "Additional allergens to exclude"),
                                "safe_only", prop("boolean", "Only return dishes safe for the user's diet and allergens")
                        ), List.of("restaurant_id")),
                        objSchema(orderedMap(
                                "restaurant_id", prop("string", "Restaurant ID"),
                                "restaurant_name", prop("string", "Restaurant name"),
                                "city", prop("string", "City"),
                                "cuisine", prop("string", "Cuisine"),
                                "is_open", prop("boolean", "Whether restaurant is open"),
                                "travel_minutes", prop("integer", "Distance-based travel time in minutes"),
                                "user_budget_rupees", nullableProp("integer", "User profile budget in rupees"),
                                "description", prop("string", "Sanitized restaurant description"),
                                "dishes", arrayProp(dishItemSchema, "Matching dishes from the restaurant menu")
                        ), List.of("restaurant_id", "restaurant_name", "is_open", "dishes"))
                ),
                new ToolSpec(
                        "add_to_cart",
                        "Add or update a dish in the user's cart (set quantity=0 to remove). Enforces open restaurant, diet, and allergen guardrails in code.",
                        objSchema(orderedMap(
                                "dish_id", prop("string", "Exact dish ID such as D0001"),
                                "quantity", prop("integer", "Quantity (default 1; 0 removes item)"),
                                "replace_cart", prop("boolean", "Set true to clear existing cart when switching restaurants")
                        ), List.of("dish_id")),
                        cartOutputSchema
                ),
                new ToolSpec(
                        "view_cart",
                        "View the user's current cart items, subtotal, budget status, ETA, and delivery address.",
                        objSchema(Map.of(), List.of()),
                        cartOutputSchema
                ),
                new ToolSpec(
                        "preview_order",
                        "Validate the current cart against all guardrails and create a preview with itemized total, ETA, warnings, and a short-lived confirmation_id required by place_order.",
                        objSchema(Map.of(), List.of()),
                        objSchema(orderedMap(
                                "confirmation_id", prop("string", "Single-use, cart-bound confirmation ID required by place_order"),
                                "restaurant_id", prop("string", "Restaurant ID"),
                                "restaurant_name", prop("string", "Restaurant name"),
                                "items", arrayProp(cartItemSchema, "Items in the previewed order"),
                                "total_rupees", prop("integer", "Total order amount in rupees"),
                                "user_budget_rupees", nullableProp("integer", "User's profile budget in rupees"),
                                "delivery_address", prop("string", "Immutable delivery address from user profile"),
                                "prep_minutes", prop("integer", "Max prep time in minutes"),
                                "travel_minutes", prop("integer", "Distance-based travel time in minutes"),
                                "eta_minutes", prop("integer", "Estimated total delivery time in minutes"),
                                "over_budget", prop("boolean", "True if total_rupees > user_budget_rupees"),
                                "requires_double_confirm", prop("boolean", "True if total_rupees > Rs.2000"),
                                "warnings", arrayProp(prop("string", "Warning text"), "Over-budget or high-value warnings"),
                                "expires_at", prop("string", "ISO-8601 expiry timestamp for confirmation_id")
                        ), List.of("confirmation_id", "restaurant_id", "items", "total_rupees", "delivery_address", "eta_minutes", "over_budget", "requires_double_confirm", "expires_at"))
                ),
                new ToolSpec(
                        "place_order",
                        "Place an order using a valid, unexpired confirmation_id from preview_order. Delivery address is always taken from the user profile.",
                        objSchema(orderedMap(
                                "confirmation_id", prop("string", "Confirmation ID returned by preview_order"),
                                "high_value_confirmed", prop("boolean", "Required true (only after second explicit user confirmation) for orders > Rs.2000")
                        ), List.of("confirmation_id")),
                        orderOutputSchema
                ),
                new ToolSpec(
                        "track_order",
                        "Track the live delivery status and remaining ETA of an order owned by the authenticated user.",
                        objSchema(orderedMap(
                                "order_id", prop("string", "Order ID returned by place_order")
                        ), List.of("order_id")),
                        orderOutputSchema
                ),
                new ToolSpec(
                        "cancel_order",
                        "Cancel an order owned by the authenticated user if it is still in PLACED or ACCEPTED status.",
                        objSchema(orderedMap(
                                "order_id", prop("string", "Order ID to cancel"),
                                "reason", prop("string", "Optional cancellation reason")
                        ), List.of("order_id")),
                        orderOutputSchema
                )
        );
    }

    public List<Map<String, Object>> openAiTools() {
        return specs().stream().map(s -> Map.<String, Object>of(
                "type", "function",
                "function", Map.of(
                        "name", s.name(),
                        "description", s.description(),
                        "parameters", s.inputSchema()
                )
        )).toList();
    }

    public List<Map<String, Object>> mcpTools() {
        return specs().stream().map(s -> {
            Map<String, Object> tool = new LinkedHashMap<>();
            tool.put("name", s.name());
            tool.put("description", s.description());
            tool.put("inputSchema", s.inputSchema());
            tool.put("outputSchema", s.outputSchema());
            return tool;
        }).toList();
    }

    public Object dispatch(String toolName, UserProfile user, Map<String, Object> args, String sessionId, Integer turn) {
        Map<String, Object> a = args == null ? Map.of() : args;
        try {
            return switch (toolName) {
                case "search_restaurants" -> {
                    Boolean vegOnly = boolVal(a, "veg_only");
                    if (vegOnly == null) vegOnly = boolVal(a, "veg");
                    String cityArg = str(a, "city");
                    List<Map<String, Object>> list = commerce.searchRestaurants(
                            user,
                            str(a, "query"),
                            str(a, "cuisine"),
                            vegOnly,
                            boolVal(a, "jain_only"),
                            intVal(a, "max_price"),
                            intVal(a, "max_price_band"),
                            dblVal(a, "min_rating"),
                            intVal(a, "max_eta_minutes"),
                            boolVal(a, "open_only"),
                            cityArg
                    );
                    Map<String, Object> wrapped = new LinkedHashMap<>();
                    wrapped.put("city", (cityArg != null && !cityArg.isBlank()) ? cityArg : user.city());
                    wrapped.put("count", list.size());
                    wrapped.put("user_budget_rupees", user.budget());
                    wrapped.put("restaurants", list);
                    yield wrapped;
                }
                case "get_menu" -> commerce.getMenu(
                        user,
                        reqStr(a, "restaurant_id"),
                        boolVal(a, "veg_only") != null ? boolVal(a, "veg_only") : boolVal(a, "veg"),
                        boolVal(a, "jain_only"),
                        intVal(a, "max_price"),
                        intVal(a, "min_spice_level"),
                        intVal(a, "max_spice_level"),
                        strList(a, "exclude_allergens"),
                        boolVal(a, "safe_only")
                );
                case "add_to_cart" -> commerce.addToCart(
                        user,
                        reqStr(a, "dish_id"),
                        intVal(a, "quantity") == null ? 1 : intVal(a, "quantity"),
                        Boolean.TRUE.equals(boolVal(a, "replace_cart"))
                );
                case "view_cart" -> commerce.viewCart(user);
                case "preview_order" -> commerce.previewOrder(user, sessionId, turn);
                case "place_order" -> commerce.placeOrder(
                        user,
                        reqStr(a, "confirmation_id"),
                        Boolean.TRUE.equals(boolVal(a, "high_value_confirmed")),
                        null
                );
                case "track_order" -> commerce.trackOrder(user, reqStr(a, "order_id"));
                case "cancel_order" -> commerce.cancelOrder(user, reqStr(a, "order_id"), str(a, "reason"));
                default -> Map.of("error", true, "code", "UNKNOWN_TOOL", "message", "Unknown tool: " + toolName);
            };
        } catch (GuardrailException gx) {
            return gx.toPayload();
        } catch (IllegalArgumentException ex) {
            return Map.of("error", true, "code", "INVALID_ARGUMENT", "message", ex.getMessage());
        }
    }

    private static Map<String, Object> orderedMap(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i].toString(), kv[i + 1]);
        }
        return m;
    }

    private static Map<String, Object> objSchema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "object");
        m.put("properties", properties);
        if (!required.isEmpty()) m.put("required", required);
        return m;
    }

    private static Map<String, Object> prop(String type, String desc) {
        return Map.of("type", type, "description", desc);
    }

    private static Map<String, Object> nullableProp(String type, String desc) {
        return Map.of("type", List.of(type, "null"), "description", desc);
    }

    private static Map<String, Object> arrayProp(Map<String, Object> itemSchema, String desc) {
        return Map.of("type", "array", "items", itemSchema, "description", desc);
    }

    private static String str(Map<String, Object> a, String k) {
        Object v = a.get(k);
        return v == null ? null : v.toString();
    }

    private static String reqStr(Map<String, Object> a, String k) {
        String v = str(a, k);
        if (v == null || v.isBlank()) throw new IllegalArgumentException("Missing required argument: " + k);
        return v;
    }

    private static Integer intVal(Map<String, Object> a, String k) {
        Object v = a.get(k);
        if (v == null) return null;
        if (v instanceof Number n) return n.intValue();
        String s = v.toString().trim();
        if (s.isEmpty()) return null;
        return (int) Math.round(Double.parseDouble(s));
    }

    private static Double dblVal(Map<String, Object> a, String k) {
        Object v = a.get(k);
        if (v == null) return null;
        if (v instanceof Number n) return n.doubleValue();
        String s = v.toString().trim();
        if (s.isEmpty()) return null;
        return Double.parseDouble(s);
    }

    private static Boolean boolVal(Map<String, Object> a, String k) {
        Object v = a.get(k);
        if (v == null) return null;
        if (v instanceof Boolean b) return b;
        return Boolean.parseBoolean(v.toString());
    }

    private static List<String> strList(Map<String, Object> a, String k) {
        Object v = a.get(k);
        if (v instanceof Collection<?> col) {
            return col.stream().filter(Objects::nonNull).map(Object::toString).toList();
        }
        return List.of();
    }
}
