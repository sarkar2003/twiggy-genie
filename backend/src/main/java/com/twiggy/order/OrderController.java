package com.twiggy.order;

import com.twiggy.context.WeatherContextService;
import com.twiggy.profile.UserProfile;
import com.twiggy.storage.DataStore;
import jakarta.annotation.PreDestroy;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/api")
public class OrderController {
    private final CommerceService commerce;
    private final WeatherContextService weather;
    private final DataStore store;
    private final OrderStatusClock clock;
    private final ScheduledExecutorService sseScheduler = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "twiggy-order-sse");
        t.setDaemon(true);
        return t;
    });

    public OrderController(CommerceService commerce, WeatherContextService weather, DataStore store, OrderStatusClock clock) {
        this.commerce = commerce;
        this.weather = weather;
        this.store = store;
        this.clock = clock;
    }

    @PreDestroy
    public void shutdown() {
        sseScheduler.shutdownNow();
    }

    @ExceptionHandler(GuardrailException.class)
    public ResponseEntity<Map<String, Object>> handleGuardrail(GuardrailException ex) {
        HttpStatus status = ex.code() != null && ex.code().startsWith("FORBIDDEN")
                ? HttpStatus.FORBIDDEN
                : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status).body(ex.toPayload());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleBadArg(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", true, "message", ex.getMessage()));
    }

    @GetMapping("/context")
    public WeatherContextService.ContextSuggestion getContext(Authentication auth) {
        UserProfile user = (UserProfile) auth.getPrincipal();
        return weather.forCity(user.city());
    }

    @GetMapping("/restaurants")
    public List<Map<String, Object>> searchRestaurants(
            Authentication auth,
            @RequestParam(required = false) String query,
            @RequestParam(required = false) String cuisine,
            @RequestParam(required = false) Boolean vegOnly,
            @RequestParam(required = false) Boolean veg,
            @RequestParam(required = false) Boolean jainOnly,
            @RequestParam(required = false) Integer maxPrice,
            @RequestParam(required = false) Integer maxPriceBand,
            @RequestParam(required = false) Double minRating,
            @RequestParam(required = false) Integer maxEtaMinutes,
            @RequestParam(defaultValue = "true") boolean openOnly,
            @RequestParam(required = false) String city
    ) {
        Boolean effectiveVeg = vegOnly != null ? vegOnly : veg;
        return commerce.searchRestaurants(
                (UserProfile) auth.getPrincipal(), query, cuisine, effectiveVeg, jainOnly,
                maxPrice, maxPriceBand, minRating, maxEtaMinutes, openOnly, city
        );
    }

    @GetMapping("/restaurants/{restaurantId}/menu")
    public Map<String, Object> getMenu(
            Authentication auth,
            @PathVariable String restaurantId,
            @RequestParam(required = false) Boolean vegOnly,
            @RequestParam(required = false) Boolean jainOnly,
            @RequestParam(required = false) Integer maxPrice,
            @RequestParam(required = false) Integer minSpiceLevel,
            @RequestParam(required = false) Integer maxSpiceLevel,
            @RequestParam(required = false) List<String> excludeAllergens,
            @RequestParam(defaultValue = "false") boolean safeOnly
    ) {
        return commerce.getMenu(
                (UserProfile) auth.getPrincipal(), restaurantId, vegOnly, jainOnly,
                maxPrice, minSpiceLevel, maxSpiceLevel, excludeAllergens, safeOnly
        );
    }

    public record CartItemRequest(String dish_id, Integer quantity, Boolean replace_cart) {}

    @GetMapping("/cart")
    public Map<String, Object> getCart(Authentication auth) {
        return commerce.viewCart((UserProfile) auth.getPrincipal());
    }

    @PostMapping("/cart/items")
    public Map<String, Object> addCartItem(Authentication auth, @RequestBody CartItemRequest req) {
        return commerce.addToCart(
                (UserProfile) auth.getPrincipal(),
                req.dish_id(),
                req.quantity() == null ? 1 : req.quantity(),
                Boolean.TRUE.equals(req.replace_cart())
        );
    }

    @PostMapping("/orders/preview")
    public Map<String, Object> previewOrder(Authentication auth) {
        return commerce.previewOrder((UserProfile) auth.getPrincipal(), null, null);
    }

    public record PlaceOrderRequest(String confirmation_id, Boolean high_value_confirmed) {}

    @PostMapping("/orders/place")
    public Map<String, Object> placeOrder(Authentication auth, @RequestBody PlaceOrderRequest req) {
        return commerce.placeOrder(
                (UserProfile) auth.getPrincipal(),
                req.confirmation_id(),
                Boolean.TRUE.equals(req.high_value_confirmed()),
                null
        );
    }

    @GetMapping("/orders")
    public List<Map<String, Object>> listOrders(Authentication auth) {
        return commerce.listOrders((UserProfile) auth.getPrincipal());
    }

    @GetMapping("/orders/{orderId}")
    public Map<String, Object> trackOrder(Authentication auth, @PathVariable String orderId) {
        return commerce.trackOrder((UserProfile) auth.getPrincipal(), orderId);
    }

    @PostMapping("/orders/{orderId}/cancel")
    public Map<String, Object> cancelOrder(Authentication auth, @PathVariable String orderId, @RequestBody(required = false) Map<String, String> body) {
        return commerce.cancelOrder((UserProfile) auth.getPrincipal(), orderId, body != null ? body.get("reason") : null);
    }

    @GetMapping("/orders/favorites")
    public Map<String, Object> favorites(Authentication auth) {
        return commerce.favorites((UserProfile) auth.getPrincipal());
    }

    @GetMapping(value = "/orders/events", produces = "text/event-stream;charset=UTF-8")
    public SseEmitter orderEvents(Authentication auth) {
        UserProfile user = (UserProfile) auth.getPrincipal();
        SseEmitter emitter = new SseEmitter(300_000L);
        Map<String, String> lastSeen = new HashMap<>();

        ScheduledFuture<?> task = sseScheduler.scheduleAtFixedRate(() -> {
            try {
                Instant now = Instant.now();
                for (OrderModels.Order o : store.findOrdersByUser(user.id())) {
                    OrderModels.OrderStatus st = clock.deriveStatus(o, now);
                    String prev = lastSeen.put(o.orderId(), st.name());
                    if (prev == null || !prev.equals(st.name())) {
                        emitter.send(SseEmitter.event().name("order_update").data(clock.timeline(o, now)));
                    }
                }
            } catch (Exception e) {
                emitter.complete();
            }
        }, 0, 2, TimeUnit.SECONDS);

        Runnable cleanup = () -> task.cancel(true);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());
        return emitter;
    }
}
