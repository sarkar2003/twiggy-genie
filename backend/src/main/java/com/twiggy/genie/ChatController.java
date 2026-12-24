package com.twiggy.genie;

import com.twiggy.profile.UserProfile;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

@RestController
@RequestMapping("/api/chat")
public class ChatController {
    private final GenieOrchestrator orchestrator;

    public ChatController(GenieOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    public record ChatRequest(String message, String session_id) {}

    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamChat(Authentication auth, @RequestBody ChatRequest req) {
        UserProfile user = (UserProfile) auth.getPrincipal();
        String sessionId = (req.session_id() == null || req.session_id().isBlank())
                ? "sess_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10)
                : req.session_id();
        SseEmitter emitter = new SseEmitter(180_000L);
        CompletableFuture.runAsync(() -> orchestrator.handleTurn(user, sessionId, req.message(), emitter));
        return emitter;
    }
}
