package com.twiggy.storage;

import com.twiggy.group.GroupOrderModels;
import com.twiggy.order.CartModels;
import com.twiggy.order.OrderModels;
import com.twiggy.profile.UserProfile;

import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface DataStore {
    record LocalCredential(String email, String passwordHash, String userId) {}

    void saveUser(UserProfile user);
    Optional<UserProfile> findUserById(String id);
    Optional<UserProfile> findUserByFirebaseUid(String firebaseUid);

    void saveLocalCredential(LocalCredential cred);
    Optional<LocalCredential> findLocalCredentialByEmail(String email);

    void saveCart(CartModels.Cart cart);
    CartModels.Cart getCart(String userId);

    void savePreview(OrderModels.OrderPreview preview);
    Optional<OrderModels.OrderPreview> findPreview(String confirmationId);

    void saveOrder(OrderModels.Order order);
    Optional<OrderModels.Order> findOrder(String orderId);
    List<OrderModels.Order> findOrdersByUser(String userId);

    void saveChatSession(String sessionId, Map<String, Object> sessionData);
    Optional<Map<String, Object>> findChatSession(String sessionId);

    void saveGroupOrder(GroupOrderModels.GroupOrder group);
    Optional<GroupOrderModels.GroupOrder> findGroupOrder(String groupId);
    Optional<GroupOrderModels.GroupOrder> findOpenGroupByHost(String hostUid);

    int purgeExpiredEvalUsers();
}
