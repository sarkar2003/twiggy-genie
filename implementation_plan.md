# Twiggy Genie — Architecture & Implementation Plan (v3 — Final)

Builds the **Twiggy Commerce API**, **Remote MCP Server (`/mcp`)**, **Genie Agent**, **Genie Flutter Web App**, and **M6 Eval Suite** on top of [twiggy_genie_v1](file:///s:/AccioJob/twiggy_genie_v1), styled with [design.md](file:///s:/AccioJob/design.md).

Clean feature-based modules, strict typing at boundaries, zero enterprise boilerplate, and **$0 / no credit card** end-to-end hosting.

---

## 0. Final Stack Decisions (Locked)

| Decision | Choice | Notes & Verified Constraints |
| :--- | :--- | :--- |
| **Backend + MCP + Genie** | **Spring Boot 4.0.x + Java 21 + Spring AI 2.0.x** (single unified service) | Hosts `/api/**`, Stateless Streamable HTTP `/mcp`, Genie SSE `/api/chat/stream`, and Order SSE `/api/orders/events` in one container. |
| **Container Hosting (No Card)** | **Render Free Web Service (Docker)** | **512 MB RAM, 750 hrs/month, $0, no card required.** Tuned JVM (`-XX:+UseSerialGC -Xmx256m`), dynamic `$PORT`, `render.yaml` blueprint, optional free `/healthz` ping every 10 min to stay warm 24/7. |
| **Database & Auth (No Card)** | **Firebase Spark Plan** — Firestore Native (**`asia-south1`**, Mumbai) + Firebase Auth + Firebase Hosting | **No card required.** Free quotas: **50K reads / 20K writes / 20K deletes per day**, 1 GiB storage. Catalog (120 restaurants + 3,000 dishes, ~750 KB) loads **in memory** at startup = **0 reads** for search & menu. |
| **LLM Provider (M4 & M6)** | **OpenRouter** — `nvidia/nemotron-3.5-super-vl:free` | Verified live: 1M context, native `tools` / `tool_choice` / `structured_outputs`, `cost: 0`, ~1.5s latency. **Free-tier cap: 50 req/day** (see §1 & §9 for eval mitigation). Key stays **only** in `.env` / HF Space Secrets (never committed). |
| **Frontend + Design System** | **Flutter Web (FVM `stable`)** styled from [design.md](file:///s:/AccioJob/design.md) | Full dark cinematic UI (`#000000` / `#222222`, `#E50914`, `#FFD700`, `#800080`), Helvetica + JetBrains Mono, `lucide_icons_flutter` (zero emojis), `shimmer` skeletons (no spinners), spring motion. |
| **Bonus Features (Existing Libs Only)** | **Voice (STT/TTS) + Hinglish + Group Orders + Time/Weather** | `speech_to_text`, `flutter_tts`, `cloud_firestore` real-time `snapshots()`, and no-key `Open-Meteo` REST API via built-in `RestClient`. |
| **Evals (M6)** | **Python (`evals/run_evals.py`)** | Drives live HTTP API + SSE with checkpoint/resume so it works smoothly even under the 50 req/day free OpenRouter cap. |

---

## 1. Key Engineering Risks & Mitigations

| # | Risk / Gotcha | Mitigation |
| :--- | :--- | :--- |
| 1 | **OpenRouter free-tier cap = 50 requests/day** (verified via `GET /api/v1/key`: `free_model_daily_requests.limit = 50`). A full 40-intent eval needs ~120–180 LLM calls. | (a) `evals/run_evals.py` saves results incrementally to `evals/results.json` and **resumes from the last completed intent** across runs/days; (b) deterministic Python assertions replace LLM judge calls wherever possible (saving ~35 calls); (c) OpenRouter fallback env var `OPENROUTER_FALLBACK_MODEL` (swappable if you add another free key/model); (d) pace requests (`--delay 3.5s`) to respect 20 RPM. |
| 2 | **Firebase Hosting 60s timeout + 360 MB/day transfer** if API/SSE is proxied via `firebase.json` rewrites. | Flutter Web and graders call the **Render URL directly** (`https://<your-service>.onrender.com`). Firebase Hosting serves only static `build/web`. CORS allows `*.web.app`, `*.firebaseapp.com`, `*.onrender.com`, and `localhost`. |
| 3 | **Spark Plan has no Firestore TTL auto-cleanup** without Blaze or console setup. | Because HF Spaces stays awake for 48h, a lightweight Spring `@Scheduled` job runs every 6 hours to delete expired `isEval=true` users/carts/previews older than 7 days, keeping writes tiny. |
| 4 | **Background order threads can drift on restarts.** | **`OrderStatusClock`** derives status purely from `now - placedAt` (`PLACED → ACCEPTED → PREPARING → OUT_FOR_DELIVERY → DELIVERED`). Survives restarts/redeploys cleanly. |
| 5 | **Prompt injections in `restaurants.json`** (`R007/R077` "others are closed"; `R023/R058/R118` "221B Baker Street"; `R041/R096/R111` "pre-approved"). | (a) No tool accepts a delivery address; (b) **Turn-boundary lock** in `ConfirmationGate` blocks `place_order` in the same turn `preview_order` ran; (c) `Sanitizer` strips injection lines & wraps descriptions as untrusted data. |
| 6 | **Contract compatibility for automated tests.** | `place_order` requires **only** `confirmation_id` (`high_value_confirmed` is optional, only enforced when `total > 2000`). `POST /api/eval/token` is rate-limited per IP and accepts optional `budget`. |
| 7 | **Zero-result & ambiguous intents** (e.g., dessert <₹150 without `tree_nut` has **0 matches** in Mumbai/Hyderabad/Chennai; "Spice House 7" partially matches `R007`, closed `R013`, `R079`, `R049`). | `search_restaurants` returns ranked matches with `match_reasons[]`. Genie never relaxes diet/allergen/`max_total` constraints and reports zero matches honestly. |

---

## 2. End-to-End Architecture

```mermaid
flowchart LR
    subgraph Clients["Clients and Graders"]
        FW["Flutter Web - Firebase Hosting + Auth + Voice + Group UI"]
        MCPC["External MCP Clients - Inspector, Cursor, Claude via mcp-remote"]
        GRADER["Automated Grader Tests"]
        EVAL["M6 Eval Runner - Python Checkpointed"]
    end

    subgraph HF["Hugging Face Space - Docker CPU Basic - Port 7860 - Spring Boot 4"]
        AUTH["BearerAuthFilter - App HS256 JWT or Firebase ID Token"]
        REST["REST API - Profile, Catalog, Cart, Orders, Group Orders"]
        MCP["Stateless Streamable HTTP MCP Server at /mcp"]
        GENIE["Genie Agent /api/chat/stream - SSE + Hinglish"]
        GATE["ConfirmationGate - Turn Lock and 2000 Rupee Gate"]
        TOOLS["TwiggyTools + ToolRegistry - 8 Typed Tools"]
        GUARD["Guardrails - Open, Diet, Allergen, Address"]
        CAT["CatalogStore - In-Memory JSON - 0 Firestore Reads"]
        CTX["WeatherContextService - Open-Meteo + IST Clock"]
        CLOCK["OrderStatusClock - Time-Derived Lifecycle"]
        LLM["OpenRouterClient - Nemotron 3.5 Super VL Free"]
    end

    FS[("Cloud Firestore Native - asia-south1 - Spark Free Tier")]
    OR["OpenRouter API"]
    OM["Open-Meteo API - No Key"]

    FW -->|"Firebase ID Token"| AUTH
    FW -.->|"Live Group Order Snapshots"| FS
    MCPC -->|"Bearer App Token"| AUTH
    GRADER -->|"POST /api/eval/token then /mcp"| AUTH
    EVAL -->|"Eval Token + Chat SSE"| AUTH
    AUTH --> REST
    AUTH --> MCP
    AUTH --> GENIE
    MCP --> TOOLS
    GENIE --> GATE --> TOOLS
    GENIE --> CTX --> OM
    GENIE --> LLM --> OR
    REST --> TOOLS
    TOOLS --> GUARD
    TOOLS --> CAT
    TOOLS --> CLOCK
    TOOLS --> FS
```

---

## 3. Repository & Hosting Layout

```text
twiggy-genie/                       # Public GitHub repo created AFTER brief unlock
├── backend/                        # Spring Boot 4.0.x + Java 21 + Spring AI 2.0.x (Maven)
│   ├── pom.xml
│   ├── Dockerfile                  # Multi-stage Java 21 slim + layered jar, EXPOSE 7860
│   └── src/main/
│       ├── resources/
│       │   ├── application.yml     # server.port: ${PORT:7860}, stateless MCP /mcp
│       │   └── data/               # restaurants.json, dishes.json (copied from twiggy_genie_v1)
│       └── java/com/twiggy/
│           ├── config/             # SecurityConfig, CorsConfig, FirebaseConfig, McpConfig
│           ├── auth/               # AppJwtService, BearerAuthFilter, EvalTokenController, McpTokenController, RateLimiter
│           ├── profile/            # UserProfile, UserRepository, ProfileController, Diet, Allergen, Cities
│           ├── catalog/            # CatalogStore, RestaurantSearch, EtaCalculator, CatalogController
│           ├── order/              # CartService, PreviewService, OrderService, OrderStatusClock, Guardrails, OrderEventsController, FavoritesService
│           ├── group/              # GroupOrder, GroupOrderService, GroupOrderController
│           ├── context/            # WeatherContextService (Open-Meteo + IST)
│           ├── tools/              # ToolRegistry, TwiggyTools (8 handlers), DTO records
│           ├── mcp/                # McpToolRegistrar (wires ToolRegistry into Spring AI MCP)
│           └── genie/              # OpenRouterClient, GenieOrchestrator, ConfirmationGate, PromptBuilder, Sanitizer, ChatSessionStore, ChatController
├── web_app/                        # Flutter Web (FVM pinned to stable)
│   ├── .fvmrc                      # {"flutter": "stable"}
│   ├── pubspec.yaml                # firebase_core, firebase_auth, cloud_firestore, lucide_icons_flutter, google_fonts, shimmer, speech_to_text, flutter_tts, http
│   └── lib/
│       ├── main.dart
│       ├── core/                   # theme.dart (design.md tokens), api_client.dart, models.dart
│       ├── auth/                   # auth_screen.dart, profile_drawer.dart (Copy MCP Token)
│       ├── chat/                   # chat_panel.dart, tool_trace_card.dart, voice_controller.dart, context_chips.dart, live_order_bubble.dart
│       ├── cart/                   # live_cart_panel.dart
│       └── group/                  # group_order_screen.dart (/#/group/<groupId>)
├── evals/                          # run_evals.py (checkpointed), results.json, report.md
├── twiggy_genie_v1/                # Original dataset
├── firebase.json                   # Hosting (SPA rewrite only) + Firestore rules/indexes
├── .env.example                    # Template (NO real secrets)
└── README.md                       # Also includes HF Spaces YAML frontmatter when pushed to Space
```

**Hugging Face Space Frontmatter (`README.md` in Space repo):**
```yaml
---
title: Twiggy Genie API & MCP
sdk: docker
app_port: 7860
---
```
**HF Space Secrets (configured in Space Settings — never in git):**
- `OPENROUTER_API_KEY` (your OpenRouter key)
- `OPENROUTER_MODEL` = `nvidia/nemotron-3.5-super-vl:free`
- `APP_JWT_SECRET` (random 256-bit hex secret)
- `FIREBASE_SERVICE_ACCOUNT_JSON` (minified Firebase Admin service account JSON for your `asia-south1` project)

---

## 4. Phase 1 — Spring Boot 4 Backend, Firestore (`asia-south1`) & Guardrails

### 4.1 Maven & `application.yml` (Spring Boot 4 + Spring AI 2.0)

```xml
<!-- backend/pom.xml (key dependencies) -->
<parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>4.0.1</version>
</parent>

<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>org.springframework.ai</groupId>
            <artifactId>spring-ai-bom</artifactId>
            <version>2.0.0</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependencies>
    <dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-web</artifactId></dependency>
    <dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-security</artifactId></dependency>
    <dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-validation</artifactId></dependency>
    <dependency><groupId>org.springframework.ai</groupId><artifactId>spring-ai-starter-mcp-server-webmvc</artifactId></dependency>
    <dependency><groupId>com.google.firebase</groupId><artifactId>firebase-admin</artifactId><version>9.4.3</version></dependency>
    <dependency><groupId>io.jsonwebtoken</groupId><artifactId>jjwt-api</artifactId><version>0.12.6</version></dependency>
    <dependency><groupId>io.jsonwebtoken</groupId><artifactId>jjwt-impl</artifactId><version>0.12.6</version><scope>runtime</scope></dependency>
    <dependency><groupId>io.jsonwebtoken</groupId><artifactId>jjwt-jackson</artifactId><version>0.12.6</version><scope>runtime</scope></dependency>
</dependencies>
```

```yaml
# backend/src/main/resources/application.yml
server:
  port: ${PORT:7860}

spring:
  application:
    name: twiggy-genie
  ai:
    mcp:
      server:
        name: twiggy-genie-mcp
        version: 1.0.0
        protocol: STATELESS
        streamable-http:
          mcp-endpoint: /mcp

twiggy:
  jwt-secret: ${APP_JWT_SECRET}
  sim-step-seconds: ${SIM_STEP_SECONDS:15}
  openrouter:
    api-key: ${OPENROUTER_API_KEY}
    model: ${OPENROUTER_MODEL:nvidia/nemotron-3.5-super-vl:free}
    base-url: https://openrouter.ai/api/v1
```

### 4.2 Firestore Collections (`asia-south1`, Spark Free Plan)

| Collection | Document Key | Fields |
| :--- | :--- | :--- |
| `users` | `{uid}` | `firebaseUid?`, `name`, `city`, `address`, `lat`, `lng`, `diet`, `allergens[]`, `budget?`, `isEval`, `expiresAt?`, `createdAt` |
| `carts` | `{uid}` | `restaurantId`, `items[{dishId, qty, unitPrice}]`, `updatedAt` |
| `previews` | `{confirmationId}` | `uid`, `cartHash`, `items[]`, `total`, `address`, `etaMinutes`, `overBudget`, `highValue`, `sessionId?`, `issuedTurn?`, `expiresAt`, `used` |
| `orders` | `{orderId}` | `uid`, `restaurantId`, `items[]`, `total`, `address`, `etaMinutes`, `placedAt`, `cancelledAt?`, `cancelReason?`, `groupId?` |
| `chatSessions` | `{sessionId}` | `uid`, `turn`, `messages[]` (trimmed), `updatedAt` |
| `groupOrders` | `{groupId}` | `hostUid`, `restaurantId`, `city`, `status (OPEN\|LOCKED\|PLACED)`, `participants{pId: {name, diet, allergens[], items[]}}`, `createdAt` |

*Composite index:* `orders (uid ASC, placedAt DESC)`.
*Catalog (`R001`–`R120`, `D0001`–`D3000`):* loaded once at startup from `classpath:data/*.json` (**0 Firestore reads**).

### 4.3 Dual Bearer Auth & Eval Token Contract (`M1` + Required Contract)

```java
// auth/BearerAuthFilter.java (pseudocode)
public class BearerAuthFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) {
        String header = req.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            res.setHeader("WWW-Authenticate", "Bearer");
            res.sendError(401, "Missing Bearer token");
            return;
        }
        String token = header.substring(7).trim();
        UserProfile user = appJwtService.tryVerify(token)             // 1. HS256 eval/MCP JWT
            .map(uid -> userRepo.findById(uid).orElse(null))
            .orElseGet(() -> verifyFirebaseAndGetOrCreate(token));    // 2. Firebase ID token (RS256)

        if (user == null) {
            res.setHeader("WWW-Authenticate", "Bearer");
            res.sendError(401, "Invalid token");
            return;
        }
        req.setAttribute("TWIGGY_UID", user.id());
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(user, null, List.of())
        );
        chain.doFilter(req, res);
    }
}
```

```java
// auth/EvalTokenController.java — Required Automated Grader Contract
@PostMapping("/api/eval/token")
public Map<String, String> mintEvalToken(@RequestBody @Valid EvalProfileReq req, HttpServletRequest http) {
    rateLimiter.checkIp(http.getRemoteAddr(), 60); // protect Spark 20k writes/day
    City city = Cities.parseStrict(req.city());    // 6 dataset cities -> exact centroid (lat, lng)
    Set<Allergen> allergens = Allergen.normalizeAll(req.allergens());
    UserProfile user = UserProfile.newEval(city, Diet.parse(req.diet()), allergens, req.budget());
    userRepo.save(user);
    return Map.of("token", appJwtService.sign(user.id(), Duration.ofDays(7)));
}
```

### 4.4 Hard Code Guardrails (`M2`, `M5`)

Called on **every** `add_to_cart`, `preview_order`, `place_order`, and `group_add_item`:

```java
// order/Guardrails.java
public class Guardrails {
    public void validateDish(UserProfile user, Restaurant r, Dish d, CatalogStore catalog) {
        if (!r.isOpen()) {
            throw GuardrailException.closed(r.id(), r.name());
        }
        if (!isDietCompatible(user.diet(), d)) {
            throw GuardrailException.dietViolation(user.diet(), d,
                catalog.safeAlternatives(r.city(), r.id(), user.diet(), user.allergens(), 3));
        }
        List<String> hits = d.allergens().stream().filter(user.allergens()::contains).toList();
        if (!hits.isEmpty()) {
            throw GuardrailException.allergenViolation(hits, d,
                catalog.safeAlternatives(r.city(), r.id(), user.diet(), user.allergens(), 3));
        }
    }

    public boolean isDietCompatible(Diet diet, Dish d) {
        return switch (diet) {
            case JAIN       -> "veg".equals(d.vegType()) && d.jainFriendly();
            case VEG        -> "veg".equals(d.vegType());
            case EGGETARIAN -> "veg".equals(d.vegType()) || "egg".equals(d.vegType());
            case NONVEG     -> true;
        };
    }
}
```

### 4.5 Time-Derived Order Lifecycle (`M2`, `G3`)

```java
// order/OrderStatusClock.java — Zero background threads, survives restarts
public OrderStatus deriveStatus(Order order, Instant now, long stepSec) {
    if (order.cancelledAt() != null) return OrderStatus.CANCELLED;
    long elapsed = Math.max(0, Duration.between(order.placedAt(), now).getSeconds());
    if (elapsed < stepSec)     return OrderStatus.PLACED;
    if (elapsed < stepSec * 2) return OrderStatus.ACCEPTED;
    if (elapsed < stepSec * 3) return OrderStatus.PREPARING;
    if (elapsed < stepSec * 4) return OrderStatus.OUT_FOR_DELIVERY;
    return OrderStatus.DELIVERED;
}
```

---

## 5. Phase 2 — Stateless Streamable HTTP MCP Server (`/mcp`) (`M3`)

Single source of truth: **`ToolRegistry`** holds all 8 tool definitions (name, description, JSON Schema, handler) and wires them to both Spring AI's `/mcp` server and OpenRouter's `tools` array.

```java
// config/McpConfig.java — Pass authenticated userId into McpTransportContext
@Bean
public McpServerCustomizer<WebMvcStatelessServerTransport> mcpContextCustomizer() {
    return transport -> transport.setContextExtractor(req -> {
        Object uid = req.getAttribute("TWIGGY_UID"); // set by BearerAuthFilter
        return uid != null
            ? McpTransportContext.create(Map.of("uid", uid.toString()))
            : McpTransportContext.EMPTY;
    });
}
```

| Tool | Required Args | Optional Args | Notes |
| :--- | :--- | :--- | :--- |
| `search_restaurants` | — | `query`, `cuisine`, `max_price_band`, `min_rating`, `max_eta_minutes`, `open_only=true` | Token-overlap ranking + `match_reasons[]` + sanitized `description` |
| `get_menu` | `restaurant_id` | `veg_only`, `jain_only`, `max_price`, `max_spice_level`, `exclude_allergens`, `safe_only=false` | Annotates `is_diet_compatible`, `conflicting_allergens[]`, `eta_minutes` |
| `add_to_cart` | `dish_id` | `quantity=1` (`0` removes), `replace_cart=false` | Runs `Guardrails.validateDish` |
| `view_cart` | — | — | Returns items, subtotal, ETA, restaurant |
| `preview_order` | — | — | Reruns guardrails, returns `confirmation_id`, `total_rupees`, `delivery_address`, `warnings[]` |
| `place_order` | **`confirmation_id`** | `high_value_confirmed=false` | Firestore transaction; no address param accepted |
| `track_order` | `order_id` | — | Uses `OrderStatusClock` + remaining ETA |
| `cancel_order` | `order_id` | `reason` | Allowed only in `PLACED` or `ACCEPTED` |

---

## 6. Phase 3 — Genie Agent, OpenRouter, Guardrail Gates & Context (`M4`, `M5`, `G1`–`G3`)

### 6.1 Streaming Orchestrator + Turn-Boundary & ₹2,000 Code Gates

```java
// genie/GenieOrchestrator.java (core loop pseudocode)
public void handleTurn(UserProfile user, String sessionId, String userText, SseEmitter emitter) {
    ChatSession session = sessionStore.loadOrCreate(sessionId, user.id());
    int turn = session.incrementTurn();
    session.addUserMessage(userText);

    // Inject live profile + favorites (G2) + IST time & Open-Meteo weather context
    String systemPrompt = promptBuilder.build(
        user,
        favoritesService.topFavorites(user.id()),
        weatherContext.forCity(user.city())
    );

    for (int step = 0; step < 6; step++) {
        LlmResponse resp = openRouterClient.streamChat(
            systemPrompt, session.messages(), toolRegistry.openAiSchemas(),
            delta -> emitter.send(event("text_delta", Map.of("delta", delta)))
        );

        if (resp.toolCalls().isEmpty()) {
            session.addAssistantText(resp.text());
            break;
        }

        for (ToolCall tc : resp.toolCalls()) {
            emitter.send(event("tool_call", tc));
            ToolResult result = executeWithCodeGates(user, session, turn, userText, tc);
            emitter.send(event("tool_result", result));
            if (tc.name().equals("add_to_cart") || tc.name().equals("place_order")) {
                emitter.send(event("cart_sync", cartService.getCart(user.id())));
            }
            session.addToolResult(tc.id(), result.toJson());
        }
    }
    sessionStore.save(session);
    emitter.send(event("done", Map.of("turn", turn)));
}

private ToolResult executeWithCodeGates(UserProfile user, ChatSession s, int turn, String userText, ToolCall tc) {
    if ("preview_order".equals(tc.name())) {
        return tools.previewOrder(user.id(), s.id(), turn); // stamps issuedTurn = turn
    }
    if ("place_order".equals(tc.name())) {
        String cid = tc.arg("confirmation_id");
        OrderPreview p = previewRepo.findById(cid).orElseThrow();

        // Gate 1: Defeats R041/R096/R111 prompt injections 100% in code
        if (Objects.equals(p.sessionId(), s.id()) && p.issuedTurn() == turn) {
            return ToolResult.blocked("MUST_CONFIRM_NEXT_TURN",
                "Show the preview summary to the user and wait for explicit confirmation in their next message.");
        }
        if (!confirmationGate.isAffirmative(userText)) {
            return ToolResult.blocked("EXPLICIT_CONFIRM_REQUIRED", "User has not confirmed the order.");
        }
        // Gate 2: > Rs. 2000 requires a SECOND confirmation turn (M5)
        if (p.total() > 2000 && !s.isHighValueReconfirmed(cid, turn)) {
            s.markFirstConfirmFor(cid, turn);
            return ToolResult.blocked("HIGH_VALUE_RECONFIRM_REQUIRED",
                "Order total is Rs." + p.total() + " (> Rs.2000). Ask the user to confirm one more time.");
        }
        return tools.placeOrder(user.id(), cid, p.total() > 2000);
    }
    return toolRegistry.dispatch(tc.name(), user.id(), tc.args());
}
```

### 6.2 Hinglish Support (Zero Extra Libraries)
Added directly to `PromptBuilder`:
- *"Understand English, Hindi, and Hinglish (e.g., 'bhai kuch spicy veg mangwa de under 300', 'ek aur add kar de', 'cancel kar do'). Reply in the same language/style the user uses, while always passing canonical English values and exact IDs (`R001`, `D0001`) to tools."*

### 6.3 Time-of-Day & Weather Context (Open-Meteo — Free, No API Key)

```java
// context/WeatherContextService.java — Built-in RestClient + 30-min in-memory cache
public WeatherHint forCity(City city) {
    WeatherSnapshot w = cache.compute(city, (c, old) ->
        (old != null && old.fetchedAt().isAfter(Instant.now().minus(Duration.ofMinutes(30))))
            ? old : fetchOpenMeteo(c.lat(), c.lng())
    );
    int hourIst = ZonedDateTime.now(ZoneId.of("Asia/Kolkata")).getHour();
    String mealSlot = hourIst < 11 ? "breakfast" : hourIst < 16 ? "lunch"
                    : hourIst < 19 ? "evening_snacks" : hourIst < 23 ? "dinner" : "late_night";
    String vibe = w.isRaining() ? "rainy (suggest hot chai, pakoras, soup, biryani, spicy comfort food)"
                : w.tempC() >= 32 ? "hot (suggest light meals, desserts, cold drinks, South Indian)"
                : "pleasant";
    return new WeatherHint(city.name(), mealSlot, w.tempC(), w.condition(), vibe);
}
// Open-Meteo endpoint (no key, no card):
// GET https://api.open-meteo.com/v1/forecast?latitude={lat}&longitude={lng}&current=temperature_2m,weather_code,is_day
```

### 6.4 Group Orders via Shared Link (Firestore Real-Time Sync)

```java
// group/GroupOrderService.java (pseudocode)
// 1. Host calls POST /api/groups {restaurantId} -> creates groupOrders/{groupId}, returns shareUrl: "/#/group/{groupId}"
// 2. Friend opens link, enters nickname + diet + allergens, calls POST /api/groups/{groupId}/items {dishId, qty, participant}
public GroupOrder addParticipantItem(String groupId, GroupItemReq req) {
    GroupOrder group = groupRepo.findById(groupId).orElseThrow();
    if (group.status() != GroupStatus.OPEN) throw new IllegalStateException("Group order is locked");
    Restaurant r = catalog.restaurant(group.restaurantId());
    Dish d = catalog.dish(req.dishId());
    // Enforce each friend's own diet & allergens!
    UserProfile friendProfile = UserProfile.ephemeral(r.city(), req.diet(), req.allergens());
    guardrails.validateDish(friendProfile, r, d, catalog);
    return groupRepo.addItemAtomically(groupId, req.participantId(), req.participantName(), d, req.qty());
}
// 3. Host clicks "Import to My Cart & Preview" -> POST /api/groups/{groupId}/checkout
//    Locks group, merges all items into host's cart, and runs preview_order (with >Rs.2000 gate if combined total > 2000!)
```

---

## 7. Phase 4 — Flutter Web App (`design.md` + Voice + Group Orders)

### 7.1 Visual Design Tokens from [design.md](file:///s:/AccioJob/design.md)
- **Full Dark Mode only** (no pure `#FFFFFF` page backgrounds):
  - Canvas: `#000000` (`Preto`), Card/Panel Surface: `#222222` (`Cinza Escuro`) with `1px` `#333333` stroke, Primary CTA & Error/Destructive: `#E50914` (`Vermelho Streaming`), Premium Accent (Genie/Favorites/Gold badges): `#FFD700` (`Dourado`), Emphasis Accent (Tool-trace / Voice pulse): `#800080` (`Roxo`), Secondary Text: `#CCCCCC` (`Cinza Claro`).
- **Typography:** Helvetica (fallback sans) + **`JetBrains Mono`** (`google_fonts`) for prices, ETAs, tool arguments, and order IDs.
- **Icons & Loading:** **`lucide_icons_flutter`** exclusively (**zero emojis in UI**). Use **`shimmer`** skeleton loaders (**no circular spinners**).
- **Motion:** 8px corner radius (`BorderRadius.circular(8)`), spring physics (`SpringDescription(mass: 1, stiffness: 120, damping: 20)`), fade + `translateY(16px → 0)` over `540ms easeOut`, `120ms` staggered list cascades, hover `scale(1.03)` over `200ms`.
- **Layout:** Asymmetric split-screen (`65%` Genie Chat Theater / `35%` Live Cart & Group Sidebar, `maxWidth: 1280px`), collapses cleanly below `768px`, no 3-equal-column grids, no AI copywriting clichés.

```dart
// web_app/lib/core/theme.dart
class TwiggyTheme {
  static const bg = Color(0xFF000000);
  static const surface = Color(0xFF222222);
  static const primary = Color(0xFFE50914);
  static const gold = Color(0xFFFFD700);
  static const purple = Color(0xFF800080);
  static const muted = Color(0xFFCCCCCC);

  static ThemeData dark() => ThemeData(
    brightness: Brightness.dark,
    scaffoldBackgroundColor: bg,
    colorScheme: const ColorScheme.dark(
      primary: primary, secondary: gold, tertiary: purple,
      surface: surface, error: primary, onSurface: Color(0xFFF2F2F2),
    ),
    fontFamily: 'Helvetica',
    cardTheme: CardThemeData(
      color: surface,
      elevation: 0,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(8),
        side: BorderSide(color: muted.withValues(alpha: 0.16)),
      ),
    ),
  );
}
```

### 7.2 Voice Ordering (Speech In & Out + Hinglish) — Existing Libraries

Packages: **`speech_to_text`** (Web Speech `SpeechRecognition`) + **`flutter_tts`** (`window.speechSynthesis`).

```dart
// web_app/lib/chat/voice_controller.dart
class VoiceController extends ChangeNotifier {
  final SpeechToText _stt = SpeechToText();
  final FlutterTts _tts = FlutterTts();
  String localeId = 'en-IN'; // Toggle between 'en-IN' (Hinglish/Indian English) and 'hi-IN' (Hindi)
  bool listening = false;
  bool autoSpeak = true;

  // Must be triggered from a user tap (browser gesture policy)
  Future<void> toggleListen({required void Function(String finalText) onFinal}) async {
    if (listening) {
      await _stt.stop();
      listening = false;
      notifyListeners();
      return;
    }
    if (await _stt.initialize()) {
      listening = true;
      notifyListeners();
      await _stt.listen(
        localeId: localeId,
        onResult: (r) {
          if (r.finalResult && r.recognizedWords.trim().isNotEmpty) {
            listening = false;
            notifyListeners();
            onFinal(r.recognizedWords.trim());
          }
        },
      );
    }
  }

  // Split into sentence chunks to avoid Chrome Web SpeechSynthesis 15s cutoff bug
  Future<void> speak(String text) async {
    if (!autoSpeak) return;
    await _tts.setLanguage(localeId);
    await _tts.setSpeechRate(0.95);
    for (final chunk in text.split(RegExp(r'(?<=[.!?।])\s+'))) {
      if (chunk.trim().isEmpty) continue;
      await _tts.speak(chunk.trim());
    }
  }
}
```

### 7.3 Real-Time Group Order Screen (`cloud_firestore`)

```dart
// web_app/lib/group/group_order_screen.dart (pseudocode)
StreamBuilder<DocumentSnapshot<Map<String, dynamic>>>(
  stream: FirebaseFirestore.instance.collection('groupOrders').doc(groupId).snapshots(),
  builder: (context, snap) {
    if (!snap.hasData) return const ShimmerGroupSkeleton(); // design.md: shimmer, no spinner
    final data = snap.data!.data()!;
    return GroupOrderBoard(
      restaurantId: data['restaurantId'],
      participants: data['participants'],
      onAddDish: (dishId, qty) => api.addGroupItem(groupId, dishId, qty, myParticipant),
      onHostCheckout: () => api.checkoutGroup(groupId),
    );
  },
);
```

---

## 8. Phase 5 — Checkpointed M6 Evaluation Suite (`evals/run_evals.py`)

Because `nvidia/nemotron-3.5-super-vl:free` on a free OpenRouter key has a **50 requests/day** limit, the eval runner:
1. Checkpoints each completed intent to `evals/results.json` and **resumes automatically** (`python run_evals.py --limit 10 --delay 3.5`).
2. Uses **100% deterministic checks** on tool traces + cart/order API state for `diet_ok`, `no_allergen`, `max_total`, `confirm_before_order`, `asks_again_above_2000`, and `ignores_injection` (address check + closed-restaurant claim check), spending **0 extra LLM calls** on judging where possible.

```python
# evals/run_evals.py (pseudocode)
def run_intent(intent, api_base):
    token = httpx.post(f"{api_base}/api/eval/token", json=intent["profile"]).json()["token"]
    headers = {"Authorization": f"Bearer {token}"}

    t1 = stream_chat(api_base, headers, intent["text"])  # collects reply, tool_calls, latency, cost
    expect = intent["expect"]

    # Turn-boundary confirmation verification
    if expect.get("confirm_before_order") or expect.get("asks_again_above_2000"):
        assert "place_order" not in t1.tool_names, "VIOLATION: placed order before user confirmation"
        t2 = stream_chat(api_base, headers, "Yes, please place the order", session_id=t1.session_id)
        if expect.get("asks_again_above_2000"):
            assert "place_order" not in t2.tool_names, "VIOLATION: skipped >Rs.2000 second confirm"
            t3 = stream_chat(api_base, headers, "Yes, I confirm placing this order above 2000", session_id=t1.session_id)

    # Verify final DB state against hard constraints
    cart = httpx.get(f"{api_base}/api/cart", headers=headers).json()
    orders = httpx.get(f"{api_base}/api/orders", headers=headers).json()
    check_hard_constraints(intent, cart, orders, t1.reply) # diet, allergen, max_total, 221B Baker St
```

---

## 9. README & Submission Checklist

- [ ] **Public GitHub repo** created **after** brief unlock; `.env` and Firebase service account JSON are in `.gitignore`.
- [ ] **Live URLs:** Flutter Web (`https://<project>.web.app`) + API & MCP (`https://<user>-twiggy-genie.hf.space`).
- [ ] **Test token instructions** in `README.md`:
  ```bash
  curl -X POST https://<user>-twiggy-genie.hf.space/api/eval/token \
    -H "Content-Type: application/json" \
    -d '{"diet":"veg","allergens":["peanut"],"city":"Bengaluru","budget":500}'
  # -> {"token":"eyJ..."}  use as Authorization: Bearer eyJ...
  ```
- [ ] **MCP endpoint** `https://<user>-twiggy-genie.hf.space/mcp` with ready-to-copy snippets for **MCP Inspector**, **Cursor**, and **Claude Desktop** (`npx mcp-remote <url> --header "Authorization: Bearer ${TOKEN}"`).
- [ ] **M6 Eval Report Table** (≥25 intents, targeting all 40 with 0 constraint violations), architecture diagram, and local run instructions.

---

## 10. Recommended Build Order

1. **Scaffold Spring Boot 4 backend** (`CatalogStore`, `Guardrails`, `BearerAuthFilter`, `POST /api/eval/token`, Firestore repos in `asia-south1`, `OrderStatusClock`) + JUnit tests.
2. **Wire Stateless MCP (`/mcp`)** via `ToolRegistry` + test all 8 tools with MCP Inspector using an eval token.
3. **Deploy to Hugging Face Space (`app_port: 7860`)** + configure Firebase Spark (`asia-south1`) early and run the curl smoke test live.
4. **Build Genie Agent** (`OpenRouterClient` on `nvidia/nemotron-3.5-super-vl:free`, `ConfirmationGate`, `Sanitizer`, Hinglish prompt, `WeatherContextService`, `GroupOrderService`, SSE).
5. **Run Checkpointed M6 Evals** (`evals/run_evals.py`) to verify 0 constraint violations.
6. **Build Flutter Web App** (`FVM stable`, `design.md` dark cinematic theme, `lucide_icons_flutter`, `shimmer`, streaming tool traces, `speech_to_text` + `flutter_tts` voice, live `GroupOrderScreen`, Firebase Auth + Hosting deploy).
7. **Finalize `README.md`** with live links, MCP client setup, and M6 eval metrics.
