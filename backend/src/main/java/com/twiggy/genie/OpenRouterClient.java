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
 * Primary: Groq (openai/gpt-oss-120b with reasoning_effort=low) ->
 * Fallback 1: Google AI Studio (gemini-3.5-flash) ->
 * Fallback 2: OpenRouter.
 * Preserves Gemini 3 extra_content (thought_signature) on tool_calls for multi-turn reliability,
 * and computes transparent token-based cost estimates when providers omit usage.cost.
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
        addIfConfigured("Groq", groqKey, groqModel, groqUrl);
        addIfConfigured("Gemini", geminiKey, geminiModel, geminiUrl);
        if (geminiKey != null && !geminiKey.isBlank() && !"gemini-3.5-flash-lite".equalsIgnoreCase(geminiModel.trim())) {
            addIfConfigured("Gemini", geminiKey, "gemini-3.5-flash-lite", geminiUrl);
        }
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

    public record LlmResponse(String content, List<ToolCall> toolCalls, int promptTokens, int completionTokens, double cost, String providerModel) {}

    public LlmResponse chat(List<Map<String, Object>> messages, List<Map<String, Object>> tools) {
        if (providers.isEmpty()) {
            return new LlmResponse(
                    "No LLM API key configured. Set GEMINI_API_KEY, GROQ_API_KEY, or OPENROUTER_API_KEY in environment variables.",
                    List.of(), 0, 0, 0.0, "none"
            );
        }

        RuntimeException lastErr = null;
        int[] backoffMs = {0, 7_000, 14_000};
        for (int attempt = 0; attempt < backoffMs.length; attempt++) {
            if (backoffMs[attempt] > 0) {
                log.info("All LLM providers rate-limited; backing off {}ms before retry attempt {}/{}",
                        backoffMs[attempt], attempt + 1, backoffMs.length);
                try {
                    Thread.sleep(backoffMs[attempt]);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            boolean sawRateLimit = false;
            for (Provider p : providers) {
                try {
                    List<Map<String, Object>> cleanMessages = p.name().equals("Gemini")
                            ? ensureGeminiThoughtSignatures(messages)
                            : stripExtraContent(messages);
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("model", p.model());
                    payload.put("messages", cleanMessages);
                    if (tools != null && !tools.isEmpty()) {
                        payload.put("tools", tools);
                        payload.put("tool_choice", "auto");
                    }
                    payload.put("temperature", 0.2);
                    payload.put("max_tokens", 4096);
                    if ((p.name().equals("Groq") && p.model().contains("gpt-oss")) || p.name().equals("Gemini")) {
                        payload.put("reasoning_effort", "low");
                    }

                    var req = p.client().post()
                            .uri("/chat/completions")
                            .header("Authorization", "Bearer " + p.apiKey())
                            .contentType(MediaType.APPLICATION_JSON);
                    if (p.baseUrl().contains("openrouter")) {
                        req = req.header("HTTP-Referer", "https://twiggy-genie-b0d39.web.app")
                                .header("X-Title", "Twiggy Genie");
                    }
                    String raw = req.body(payload).retrieve().body(String.class);
                    return parseResponse(raw, p);
                } catch (Exception e) {
                    String msg = e.getMessage() == null ? "" : e.getMessage();
                    if (msg.contains("429") || msg.toLowerCase(Locale.ROOT).contains("rate limit") || msg.contains("RESOURCE_EXHAUSTED")) {
                        sawRateLimit = true;
                    }
                    log.warn("LLM provider {} ({}) failed: {} — failing over to next provider.", p.name(), p.model(), msg);
                    lastErr = (e instanceof RuntimeException re) ? re : new RuntimeException(e);
                }
            }
            if (!sawRateLimit) {
                break;
            }
        }
        throw lastErr != null ? lastErr : new RuntimeException("All configured LLM providers failed.");
    }

    @SuppressWarnings("unchecked")
    private LlmResponse parseResponse(String raw, Provider p) {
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
            double reportedCost = usage.path("cost").asDouble(-1.0);
            double cost = reportedCost >= 0.0 ? reportedCost : estimateCostUsd(p, pt, ct);
            return new LlmResponse(content, calls, pt, ct, cost, p.name() + ":" + p.model());
        } catch (Exception e) {
            throw new RuntimeException("Failed to parse LLM response: " + e.getMessage(), e);
        }
    }

    /**
     * Published list-price USD estimate per 1M tokens when provider omits usage.cost
     * (Groq openai/gpt-oss-120b: $0.15/1M input, $0.60/1M output; Gemini Flash: $0.15/1M input, $0.60/1M output).
     */
    private double estimateCostUsd(Provider p, int promptTokens, int completionTokens) {
        if (promptTokens <= 0 && completionTokens <= 0) return 0.0;
        double inPerMillion = 0.15;
        double outPerMillion = 0.60;
        if (p.model().contains(":free")) {
            return 0.0;
        }
        return (promptTokens * inPerMillion + completionTokens * outPerMillion) / 1_000_000.0;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> ensureGeminiThoughtSignatures(List<Map<String, Object>> messages) {
        List<Map<String, Object>> out = new ArrayList<>(messages.size());
        for (Map<String, Object> m : messages) {
            if (m.containsKey("tool_calls") && m.get("tool_calls") instanceof List<?> tcs) {
                Map<String, Object> copy = new LinkedHashMap<>(m);
                List<Map<String, Object>> fixedTcs = new ArrayList<>();
                for (Object tcObj : tcs) {
                    if (tcObj instanceof Map<?, ?> tcMap) {
                        Map<String, Object> fixedTc = new LinkedHashMap<>((Map<String, Object>) tcMap);
                        if (!fixedTc.containsKey("extra_content") || fixedTc.get("extra_content") == null) {
                            fixedTc.put("extra_content", Map.of(
                                    "google", Map.of("thought_signature", "skip_thought_signature_validator")
                            ));
                        }
                        fixedTcs.add(fixedTc);
                    }
                }
                copy.put("tool_calls", fixedTcs);
                out.add(copy);
            } else {
                out.add(m);
            }
        }
        return out;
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
