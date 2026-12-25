package com.twiggy.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.google.cloud.firestore.DocumentSnapshot;
import com.google.cloud.firestore.Firestore;
import com.twiggy.group.GroupOrderModels;
import com.twiggy.order.CartModels;
import com.twiggy.order.OrderModels;
import com.twiggy.profile.UserProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Repository
public class HybridDataStore implements DataStore {
    private static final Logger log = LoggerFactory.getLogger(HybridDataStore.class);

    private final Firestore firestore; // nullable when running locally without Firebase credentials
    private final ObjectMapper mapper;

    private final Map<String, UserProfile> users = new ConcurrentHashMap<>();
    private final Map<String, String> firebaseToUid = new ConcurrentHashMap<>();
    private final Map<String, LocalCredential> localCredentials = new ConcurrentHashMap<>();
    private final Map<String, CartModels.Cart> carts = new ConcurrentHashMap<>();
    private final Map<String, OrderModels.OrderPreview> previews = new ConcurrentHashMap<>();
    private final Map<String, OrderModels.Order> orders = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Object>> chatSessions = new ConcurrentHashMap<>();
    private final Map<String, GroupOrderModels.GroupOrder> groupOrders = new ConcurrentHashMap<>();

    public HybridDataStore(@Autowired(required = false) Firestore firestore) {
        this.firestore = firestore;
        this.mapper = new ObjectMapper();
        this.mapper.registerModule(new JavaTimeModule());
        this.mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        log.info("HybridDataStore initialized (mode={})", firestore != null ? "Cloud Firestore (asia-south1)" : "In-Memory");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> toMap(Object obj) {
        return mapper.convertValue(obj, Map.class);
    }

    private <T> T fromMap(Map<String, Object> data, Class<T> type) {
        return mapper.convertValue(data, type);
    }

    private void fsSet(String col, String id, Object value) {
        if (firestore == null) return;
        try {
            firestore.collection(col).document(id).set(toMap(value)).get();
        } catch (Exception e) {
            log.warn("Firestore write failed for {}/{}: {}", col, id, e.getMessage());
        }
    }

    private <T> Optional<T> fsGet(String col, String id, Class<T> type) {
        if (firestore == null) return Optional.empty();
        try {
            DocumentSnapshot snap = firestore.collection(col).document(id).get().get();
            if (snap.exists() && snap.getData() != null) {
                return Optional.of(fromMap(snap.getData(), type));
            }
        } catch (Exception e) {
            log.warn("Firestore read failed for {}/{}: {}", col, id, e.getMessage());
        }
        return Optional.empty();
    }

    @Override
    public void saveUser(UserProfile user) {
        users.put(user.id(), user);
        if (user.firebaseUid() != null) {
            firebaseToUid.put(user.firebaseUid(), user.id());
        }
        fsSet("users", user.id(), user);
    }

    @Override
    public Optional<UserProfile> findUserById(String id) {
        UserProfile cached = users.get(id);
        if (cached != null) return Optional.of(cached);
        Optional<UserProfile> loaded = fsGet("users", id, UserProfile.class);
        loaded.ifPresent(u -> users.put(u.id(), u));
        return loaded;
    }

    @Override
    public Optional<UserProfile> findUserByFirebaseUid(String firebaseUid) {
        String uid = firebaseToUid.get(firebaseUid);
        if (uid != null) return findUserById(uid);
        if (firestore != null) {
            try {
                var docs = firestore.collection("users").whereEqualTo("firebaseUid", firebaseUid).limit(1).get().get().getDocuments();
                if (!docs.isEmpty()) {
                    UserProfile u = fromMap(docs.getFirst().getData(), UserProfile.class);
                    users.put(u.id(), u);
                    firebaseToUid.put(firebaseUid, u.id());
                    return Optional.of(u);
                }
            } catch (Exception e) {
                log.warn("Firestore query by firebaseUid failed: {}", e.getMessage());
            }
        }
        return Optional.empty();
    }

    @Override
    public void saveLocalCredential(LocalCredential cred) {
        String key = cred.email().toLowerCase(Locale.ROOT);
        localCredentials.put(key, cred);
        fsSet("localAuth", key, cred);
    }

    @Override
    public Optional<LocalCredential> findLocalCredentialByEmail(String email) {
        if (email == null || email.isBlank()) return Optional.empty();
        String key = email.trim().toLowerCase(Locale.ROOT);
        LocalCredential cached = localCredentials.get(key);
        if (cached != null) return Optional.of(cached);
        Optional<LocalCredential> loaded = fsGet("localAuth", key, LocalCredential.class);
        loaded.ifPresent(c -> localCredentials.put(key, c));
        return loaded;
    }

    @Override
    public void saveCart(CartModels.Cart cart) {
        carts.put(cart.userId(), cart);
        fsSet("carts", cart.userId(), cart);
    }

    @Override
    public CartModels.Cart getCart(String userId) {
        CartModels.Cart c = carts.get(userId);
        if (c != null) return c;
        Optional<CartModels.Cart> loaded = fsGet("carts", userId, CartModels.Cart.class);
        if (loaded.isPresent()) {
            carts.put(userId, loaded.get());
            return loaded.get();
        }
        return CartModels.Cart.empty(userId);
    }

    @Override
    public void savePreview(OrderModels.OrderPreview preview) {
        previews.put(preview.confirmationId(), preview);
        fsSet("previews", preview.confirmationId(), preview);
    }

    @Override
    public Optional<OrderModels.OrderPreview> findPreview(String confirmationId) {
        OrderModels.OrderPreview p = previews.get(confirmationId);
        if (p != null) return Optional.of(p);
        Optional<OrderModels.OrderPreview> loaded = fsGet("previews", confirmationId, OrderModels.OrderPreview.class);
        loaded.ifPresent(val -> previews.put(val.confirmationId(), val));
        return loaded;
    }

    @Override
    public void saveOrder(OrderModels.Order order) {
        orders.put(order.orderId(), order);
        fsSet("orders", order.orderId(), order);
    }

    @Override
    public Optional<OrderModels.Order> findOrder(String orderId) {
        OrderModels.Order o = orders.get(orderId);
        if (o != null) return Optional.of(o);
        Optional<OrderModels.Order> loaded = fsGet("orders", orderId, OrderModels.Order.class);
        loaded.ifPresent(val -> orders.put(val.orderId(), val));
        return loaded;
    }

    @Override
    public List<OrderModels.Order> findOrdersByUser(String userId) {
        List<OrderModels.Order> list = new ArrayList<>(orders.values().stream()
                .filter(o -> o.userId().equals(userId))
                .toList());
        if (list.isEmpty() && firestore != null) {
            try {
                var docs = firestore.collection("orders").whereEqualTo("userId", userId).limit(25).get().get().getDocuments();
                for (var doc : docs) {
                    OrderModels.Order o = fromMap(doc.getData(), OrderModels.Order.class);
                    orders.put(o.orderId(), o);
                    list.add(o);
                }
            } catch (Exception e) {
                log.warn("Firestore findOrdersByUser failed: {}", e.getMessage());
            }
        }
        list.sort(Comparator.comparing(OrderModels.Order::placedAt).reversed());
        return list;
    }

    @Override
    public void saveChatSession(String sessionId, Map<String, Object> sessionData) {
        chatSessions.put(sessionId, sessionData);
        fsSet("chatSessions", sessionId, sessionData);
    }

    @Override
    @SuppressWarnings("unchecked")
    public Optional<Map<String, Object>> findChatSession(String sessionId) {
        Map<String, Object> s = chatSessions.get(sessionId);
        if (s != null) return Optional.of(s);
        if (firestore != null) {
            try {
                DocumentSnapshot snap = firestore.collection("chatSessions").document(sessionId).get().get();
                if (snap.exists() && snap.getData() != null) {
                    Map<String, Object> data = new HashMap<>(snap.getData());
                    chatSessions.put(sessionId, data);
                    return Optional.of(data);
                }
            } catch (Exception e) {
                log.warn("Firestore findChatSession failed: {}", e.getMessage());
            }
        }
        return Optional.empty();
    }

    @Override
    public void saveGroupOrder(GroupOrderModels.GroupOrder group) {
        groupOrders.put(group.groupId(), group);
        fsSet("groupOrders", group.groupId(), group);
    }

    @Override
    public Optional<GroupOrderModels.GroupOrder> findGroupOrder(String groupId) {
        GroupOrderModels.GroupOrder g = groupOrders.get(groupId);
        if (g != null) return Optional.of(g);
        Optional<GroupOrderModels.GroupOrder> loaded = fsGet("groupOrders", groupId, GroupOrderModels.GroupOrder.class);
        loaded.ifPresent(val -> groupOrders.put(val.groupId(), val));
        return loaded;
    }

    @Override
    public Optional<GroupOrderModels.GroupOrder> findOpenGroupByHost(String hostUid) {
        Optional<GroupOrderModels.GroupOrder> mem = groupOrders.values().stream()
                .filter(g -> g.hostUid().equals(hostUid) && g.status() == GroupOrderModels.GroupStatus.OPEN)
                .max(Comparator.comparing(GroupOrderModels.GroupOrder::createdAt));
        if (mem.isPresent()) return mem;
        if (firestore != null) {
            try {
                var docs = firestore.collection("groupOrders")
                        .whereEqualTo("hostUid", hostUid)
                        .whereEqualTo("status", GroupOrderModels.GroupStatus.OPEN.name())
                        .limit(5).get().get().getDocuments();
                GroupOrderModels.GroupOrder latest = null;
                for (var doc : docs) {
                    GroupOrderModels.GroupOrder g = fromMap(doc.getData(), GroupOrderModels.GroupOrder.class);
                    groupOrders.put(g.groupId(), g);
                    if (latest == null || g.createdAt().isAfter(latest.createdAt())) latest = g;
                }
                return Optional.ofNullable(latest);
            } catch (Exception e) {
                log.warn("Firestore findOpenGroupByHost failed: {}", e.getMessage());
            }
        }
        return Optional.empty();
    }

    @Override
    @Scheduled(fixedDelay = 21_600_000L) // every 6 hours
    public int purgeExpiredEvalUsers() {
        Instant cutoff = Instant.now().minus(Duration.ofDays(7));
        int removed = 0;
        for (UserProfile u : List.copyOf(users.values())) {
            if (u.isEval() && u.createdAt() != null && u.createdAt().isBefore(cutoff)) {
                users.remove(u.id());
                carts.remove(u.id());
                removed++;
            }
        }
        return removed;
    }
}
