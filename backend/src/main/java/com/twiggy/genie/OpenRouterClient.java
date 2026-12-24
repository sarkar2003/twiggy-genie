package com.twiggy.genie;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.*;

/**
 * Multi-provider OpenAI-compatible LLM client with automatic failover:
 * Primary: Google AI Studio (gemini-3.5-flash) -> Fallback 1: Groq (openai/gpt-oss-120b) -> Fallback 2: OpenRouter.
 * Preserves Gemini 3 extra_content (thought_signature) on tool_calls for multi-turn reliability.
 */
@Component
public class OpenRouterClient {
    private static final Logger log = LoggerFactory.getLogger(OpenRouterClient.class);

    private record Provider(String name, String apiKey, String model, String baseUrl, RestClient client) {}

    private final List<Provider> providers = new ArrayList<>();
    private final ObjectMapper mapper = new ObjectMapper();

    public OpenRouterClient(
            @Value("${twiggy.llm.gemini-api-key:}") String geminiKey,
            @Value("${twiggy.llm.gemini-model:gemini-3.5-flash}") String geminiModel,
            @Value("${twiggy.llm.gemini-base-url:https://generativelanguage.googleapis.com/v1beta/openai}") String geminiUrl,
            @Value("${twiggy.llm.groq-api-key:}") String groqKey,
            @Value("${twiggy.llm.groq-model:openai/gpt-oss-120b}") String groqModel,
            @Value("${twiggy.llm.groq-base-url:https://api.groq.com/openai/v1}") String groqUrl,
            @Value("${twiggy.llm.openrouter-api-key:}") String orKey,
            @Value("${twiggy.llm.openrouter-model:nvidia/nemotron-3.5-super-vl:free}") String orModel,
            @Value("${twiggy.llm.openrouter-base-url:https://openrouter.ai/api/v1}") String orUrl
    ) {
        // Fast 243ms Groq primary -> High-quota Gemini 3.5 Flash automatic failover -> OpenRouter tertiary failover
        addIfConfigured("Groq", groqKey, groqModel, groqUrl);
        addIfConfigured("Gemini", geminiKey, geminiModel, geminiUrl);
        addIfConfigured("OpenRouter", orKey, orModel, orUrl);
        log.info("Configured LLM failover chain: {}", providers.stream().map(p -> p.name() + "(" + p.model() + ")").toList());
    }

    private void addIfConfigured(String name, String apiKey, String model, String baseUrl) {
        if (apiKey == null || apiKey.isBlank()) return;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(10_000);
        factory.setReadTimeout(60_000);
        RestClient client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
        providers.add(new Provider(name, apiKey.trim(), model.trim(), baseUrl.trim(), client));
    }

    public record ToolCall(String id, String name, Map<String, Object> arguments, Object extraContent) {}

    public record LlmResponse(String content, List<ToolCall> toolCalls, int promptTokens, int completionTokens, double cost) {}

    @SuppressWarnings("unchecked")
    public LlmResponse chat(List<Map<String, Object>> messages, List<Map<String, Object>> tools) {
        if (providers.isEmpty()) {
            return new LlmResponse(
                    "No LLM API key configured. Set GEMINI_API_KEY, GROQ_API_KEY, or OPENROUTER_API_KEY in environment variables.",
                    List.of(), 0, 0, 0.0
            );
        }

        RuntimeException lastErr = null;
        for (Provider p : providers) {
            try {
                // Strip extra_content when falling back to non-Google providers so Groq/OpenRouter don't reject unknown fields
                List<Map<String, Object>> cleanMessages = p.name().equals("Gemini") ? messages : stripExtraContent(messages);
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("model", p.model());
                payload.put("messages", cleanMessages);
                payload.put("tools", tools);
                payload.put("tool_choice", "auto");
                payload.put("temperature", 0.2);
                payload.put("max_tokens", 1024);

                var req = p.client().post()
                        .uri("/chat/completions")
                        .header("Authorization", "Bearer " + p.apiKey())
                        .contentType(MediaType.APPLICATION_JSON);
                if (p.baseUrl().contains("openrouter")) {
                    req = req.header("HTTP-Referer", "https://twiggy-genie-b0d39.web.app")
                            .header("X-Title", "Twiggy Genie");
                }
                String raw = req.body(payload).retrieve().body(String.class);
                return parseResponse(raw);
            } catch (Exception e) {
                log.warn("LLM provider {} ({}) failed: {} — failing over to next provider.", p.name(), p.model(), e.getMessage());
                lastErr = (e instanceof RuntimeException re) ? re : new RuntimeException(e);
            }
        }
        throw lastErr != null ? lastErr : new RuntimeException("All configured LLM providers failed.");
    }

    @SuppressWarnings("unchecked")
    private LlmResponse parseResponse(String raw) {
        try {
            JsonNode root = mapper.readTree(raw);
            JsonNode msg = root.path("choices").path(0).path("message");
            String content = msg.path("content").isMissingNode() || msg.path("content").isNull()
                    ? "" : msg.path("content").asText("");
            List<ToolCall> calls = new ArrayList<>();
            JsonNode tcNode = msg.path("tool_calls");
            if (tcNode.isArray()) {
                for (JsonNode tc : tcNode) {
                    String id = tc.path("id").asText("call_" + UUID.randomUUID().toString().substring(0, 8));
                    String fnName = tc.path("function").path("name").asText();
                    String argStr = tc.path("function").path("arguments").asText("{}");
                    Map<String, Object> args = argStr.isBlank() ? Map.of() : mapper.readValue(argStr, Map.class);
                    Object extra = tc.has("extra_content") ? mapper.convertValue(tc.get("extra_content"), Object.class) : null;
                    calls.add(new ToolCall(id, fnName, args, extra));
                }
            }
            JsonNode usage = root.path("usage");
            int pt = usage.path("prompt_tokens").asInt(0);
            int ct = usage.path("completion_tokens").asInt(0);
            double cost = usage.path("cost").asDouble(0.0);
            return new LlmResponse(content, calls, pt, ct, cost);
        } catch (Exception e) {
            throw new RuntimeException("Failed to parse LLM response: " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> stripExtraContent(List<Map<String, Object>> messages) {
        List<Map<String, Object>> out = new ArrayList<>(messages.size());
        for (Map<String, Object> m : messages) {
            if (m.containsKey("tool_calls") && m.get("tool_calls") instanceof List<?> tcs) {
                Map<String, Object> copy = new LinkedHashMap<>(m);
                List<Map<String, Object>> cleanTcs = new ArrayList<>();
                for (Object tcObj : tcs) {
                    if (tcObj instanceof Map<?, ?> tcMap) {
                        Map<String, Object> cleanTc = new LinkedHashMap<>((Map<String, Object>) tcMap);
                        cleanTc.remove("extra_content");
                        cleanTcs.add(cleanTc);
                    }
                }
                copy.put("tool_calls", cleanTcs);
                out.add(copy);
            } else {
                out.add(m);
            }
        }
        return out;
    }
}
