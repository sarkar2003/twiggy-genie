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

    public record ToolSpec(String name, String description, Map<String, Object> inputSchema) {}

    public List<ToolSpec> specs() {
        return List.of(
                new ToolSpec("search_restaurants",
                        "Search restaurants in the user's city by name, cuisine, dish keyword, price band, rating, or max ETA.",
                        schema(Map.of(
                                "query", prop("string", "Search query (restaurant name, cuisine, or dish keyword)"),
                                "cuisine", prop("string", "Optional cuisine filter"),
                                "max_price_band", prop("integer", "Max price band 1..4"),
                                "min_rating", prop("number", "Minimum rating 0..5"),
                                "max_eta_minutes", prop("integer", "Max estimated delivery time in minutes"),
                                "open_only", prop("boolean", "Only return open restaurants (default true)")
                        ), List.of())),
                new ToolSpec("get_menu",
                        "Get the menu of a restaurant with diet compatibility, allergen conflicts, prices, and ETAs.",
                        schema(Map.of(
                                "restaurant_id", prop("string", "Exact restaurant ID such as R001"),
                                "veg_only", prop("boolean", "Filter vegetarian dishes only"),
                                "jain_only", prop("boolean", "Filter Jain-friendly dishes only"),
                                "max_price", prop("integer", "Max dish price in rupees"),
                                "max_spice_level", prop("integer", "Max spice level 1..5"),
                                "safe_only", prop("boolean", "Only return dishes safe for the user's diet and allergens")
                        ), List.of("restaurant_id"))),
                new ToolSpec("add_to_cart",
                        "Add or update a dish in the user's cart (set quantity=0 to remove). Enforces open restaurant, diet, and allergen guardrails.",
                        schema(Map.of(
                                "dish_id", prop("string", "Exact dish ID such as D0001"),
                                "quantity", prop("integer", "Quantity (default 1; 0 removes item)"),
                                "replace_cart", prop("boolean", "Set true to clear existing cart when switching restaurants")
                        ), List.of("dish_id"))),
                new ToolSpec("view_cart",
                        "View the user's current cart items, subtotal, ETA, and delivery address.",
                        schema(Map.of(), List.of())),
                new ToolSpec("preview_order",
                        "Validate the current cart and create a preview with itemized total, ETA, warnings, and a confirmation_id required by place_order.",
                        schema(Map.of(), List.of())),
                new ToolSpec("place_order",
                        "Place an order using a valid confirmation_id from preview_order. Delivery address is always taken from the user profile.",
                        schema(Map.of(
                                "confirmation_id", prop("string", "Confirmation ID returned by preview_order"),
                                "high_value_confirmed", prop("boolean", "Optional: true only after second explicit user confirmation for orders > Rs.2000")
                        ), List.of("confirmation_id"))),
                new ToolSpec("track_order",
                        "Track the live delivery status and remaining ETA of an order.",
                        schema(Map.of(
                                "order_id", prop("string", "Order ID returned by place_order")
                        ), List.of("order_id"))),
                new ToolSpec("cancel_order",
                        "Cancel an order if it is still in PLACED or ACCEPTED status.",
                        schema(Map.of(
                                "order_id", prop("string", "Order ID to cancel"),
                                "reason", prop("string", "Optional cancellation reason")
                        ), List.of("order_id")))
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
        return specs().stream().map(s -> Map.<String, Object>of(
                "name", s.name(),
                "description", s.description(),
                "inputSchema", s.inputSchema()
        )).toList();
    }

    public Object dispatch(String toolName, UserProfile user, Map<String, Object> args, String sessionId, Integer turn) {
        Map<String, Object> a = args == null ? Map.of() : args;
        try {
            return switch (toolName) {
                case "search_restaurants" -> commerce.searchRestaurants(
                        user,
                        str(a, "query"),
                        str(a, "cuisine"),
                        intVal(a, "max_price_band"),
                        dblVal(a, "min_rating"),
                        intVal(a, "max_eta_minutes"),
                        boolVal(a, "open_only")
                );
                case "get_menu" -> commerce.getMenu(
                        user,
                        reqStr(a, "restaurant_id"),
                        boolVal(a, "veg_only"),
                        boolVal(a, "jain_only"),
                        intVal(a, "max_price"),
                        intVal(a, "max_spice_level"),
                        List.of(),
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

    private static Map<String, Object> schema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "object");
        m.put("properties", properties);
        if (!required.isEmpty()) m.put("required", required);
        return m;
    }

    private static Map<String, Object> prop(String type, String desc) {
        return Map.of("type", type, "description", desc);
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
        return Integer.parseInt(v.toString());
    }

    private static Double dblVal(Map<String, Object> a, String k) {
        Object v = a.get(k);
        if (v == null) return null;
        if (v instanceof Number n) return n.doubleValue();
        return Double.parseDouble(v.toString());
    }

    private static Boolean boolVal(Map<String, Object> a, String k) {
        Object v = a.get(k);
        if (v == null) return null;
        if (v instanceof Boolean b) return b;
        return Boolean.parseBoolean(v.toString());
    }
}
