# Twiggy Genie

AI-powered food ordering platform built for **India AI Open (Round 2)** featuring:
- **Twiggy Commerce Backend** (Spring Boot 4.0.1 + Java 21 + Cloud Firestore `asia-south1` + exact `twiggy_genie_v1` catalog of 120 restaurants / 3,000 dishes)
- **Stateless Streamable HTTP MCP Server** at `POST /mcp` (JSON-RPC 2.0, MCP `2025-06-18` / `2025-03-26`) exposing all 8 typed tools with both `inputSchema` and `outputSchema` (`structuredContent`)
- **Genie Agent** with multi-provider automatic failover (`Groq openai/gpt-oss-120b` → `Gemini 3.5 Flash` → `Gemini 3.5 Flash Lite` → `OpenRouter`), code-enforced diet/allergen/closed-restaurant/`>₹2,000` guardrails, turn-boundary confirmation locking, multi-turn cart edits, preference memory (`"your usual"`), Hinglish support, live weather & meal-slot suggestions, and live SSE order tracking
- **Flutter Web App** styled with [design.md](design.md) dark cinematic tokens, Lucide icons, shimmer skeletons, editable delivery address & guardrails, Web Speech voice ordering (`en-IN` / `hi-IN` STT + TTS), and shared-link Group Orders with per-participant ownership guardrails and host checkout
- **Comprehensive Tests & Strict M6 Evals**: 12 Spring Boot + `MockMvc` tests (`TwiggyBackendTests`), 18 deterministic MCP contract & hidden-test checks (`evals/test_mcp_contract.py`), and a strict 40-intent end-to-end eval suite (`evals/run_evals.py`)

See [ARCHITECTURE.md](ARCHITECTURE.md) for system diagrams, data schemas, why `confirmation_id` lives in code, how Genie decides to ask vs. act, and our eval failure post-mortem.

---

## Live URLs
- **Web App (Firebase Hosting):** https://twiggy-genie-b0d39.web.app
- **API & MCP Server (Render Docker):** https://twiggy-genie-api-wp5t.onrender.com
- **Health Check:** https://twiggy-genie-api-wp5t.onrender.com/healthz
- **MCP Endpoint:** `https://twiggy-genie-api-wp5t.onrender.com/mcp`

---

## Getting a Test Token (Required Contract)

### 1. Automated Eval / Grader Token (`POST /api/eval/token`)
Creates a fresh isolated user profile and returns a signed HS256 JWT usable as the `Authorization: Bearer <token>` header for `/mcp` and all `/api/**` endpoints:

```bash
curl -X POST https://twiggy-genie-api-wp5t.onrender.com/api/eval/token \
  -H "Content-Type: application/json" \
  -d '{"diet":"veg","allergens":["peanut"],"city":"Bengaluru","budget":500}'
# Returns: {"token":"eyJ...","user_id":"eval_..."}
```

Supported values:
- `diet`: `"veg"` | `"jain"` | `"eggetarian"` | `"nonveg"`
- `allergens`: array from `["peanut", "tree_nut", "dairy", "egg", "soy", "gluten", "shellfish"]` (common aliases like `"peanuts"`, `"milk"`, `"prawns"`, `"nuts"` are normalized automatically)
- `city`: `"Bengaluru"` | `"Mumbai"` | `"Delhi"` | `"Hyderabad"` | `"Pune"` | `"Chennai"`
- `budget`: optional integer in rupees (e.g. `500`)

### 2. User Sign-Up / Log-In (M1)
- **Web UI:** Click **Sign In** (Email/Password or Google via Firebase Auth), then open **Additional Features** to copy your personal 30-day MCP Bearer token (`POST /api/auth/mcp-token`).
- **Direct REST Auth:** `POST /api/auth/signup` and `POST /api/auth/login` (BCrypt-hashed passwords + 30-day JWT).

---

## Connecting an External MCP Client (`/mcp`)

- **Endpoint:** `POST /mcp` (Stateless Streamable HTTP JSON-RPC 2.0; `GET /mcp` returns `405 Allow: POST, DELETE`; `DELETE /mcp` returns `200 OK`)
- **Auth:** `Authorization: Bearer <YOUR_TOKEN>`
- **Tools exposed (8, with typed `inputSchema` & `outputSchema` + `structuredContent`):**
  `search_restaurants`, `get_menu`, `add_to_cart`, `view_cart`, `preview_order`, `place_order`, `track_order`, `cancel_order`

### Cursor (`mcp.json`)
```json
{
  "mcpServers": {
    "twiggy-genie": {
      "url": "https://twiggy-genie-api-wp5t.onrender.com/mcp",
      "headers": {
        "Authorization": "Bearer <YOUR_TOKEN>"
      }
    }
  }
}
```

### Claude Desktop (`mcp-remote`)
```bash
npx mcp-remote https://twiggy-genie-api-wp5t.onrender.com/mcp \
  --header "Authorization: Bearer <YOUR_TOKEN>"
```

### MCP Inspector
Select **Streamable HTTP**, set URL to `https://twiggy-genie-api-wp5t.onrender.com/mcp`, and add header `Authorization: Bearer <YOUR_TOKEN>`.

---

## Feature Checklist

| Area | Implemented |
| :--- | :--- |
| **M1 Auth & Profile** | Firebase Auth + BCrypt REST `/api/auth/signup` & `/login`, `/api/eval/token`, editable city, delivery address, diet (`veg`, `jain`, `eggetarian`, `nonveg`), allergens, budget, strict per-user isolation |
| **M2 Commerce API** | Search filters (`query`, `cuisine`, `veg_only`, `jain_only`, `max_price`, `max_price_band`, `min_rating`, `max_eta_minutes`, `open_only`), `ETA = prep_minutes + travel_minutes`, closed-restaurant blocks, `PLACED → ACCEPTED → PREPARING → OUT_FOR_DELIVERY → DELIVERED` simulator |
| **M3 MCP Server** | Stateless Streamable HTTP `/mcp` with all 8 tools, typed `inputSchema` + `outputSchema`, `structuredContent`, JSON-RPC batch support, per-user Bearer auth, code-enforced `confirmation_id` |
| **M4 Genie Agent** | Multi-turn edits (`"make it two"`, `"swap the paneer for something less spicy"`), 1 clarifying question on ambiguous/empty-cart requests, always previews and waits for next-turn `"yes"` |
| **M5 Code Guardrails** | Allergen & diet enforcement in `Guardrails.java`, `> ₹2,000` double confirmation in `CommerceService` + `GenieOrchestrator`, prompt-injection stripping in `Sanitizer.java`, immutable profile delivery address, word-boundary `ConfirmationGate` |
| **M6 Evals** | Strict 40/40 intent harness (`evals/run_evals.py`) + 18-check deterministic MCP hidden-test suite (`evals/test_mcp_contract.py`) |
| **G1 / G2 / G3** | Streaming SSE replies with live tool-call traces (`G1`), past-order preference memory (`"your usual"`, `G2`), live `/api/orders/events` SSE pushed into chat & progress cards (`G3`) |
| **Bonus Features** | Voice ordering (`en-IN` / `hi-IN` STT + chunked TTS), Hinglish support, Shared-Link Group Orders (`/#/group/<id>`) with per-participant diet/allergen + item-ownership guardrails & host checkout, Live Open-Meteo weather + IST meal-slot suggestions |

---

## Quick Start (Local)

### 1. Run Backend (Spring Boot 4, Java 21, port `7860`)
```powershell
cp .env.example .env
# Set GROQ_API_KEY and/or GEMINI_API_KEY (and optional OPENROUTER_API_KEY / FIREBASE_SERVICE_ACCOUNT_PATH) in .env
powershell -ExecutionPolicy Bypass -File .\run-local.ps1
```

### 2. Run Backend Tests & MCP Contract Suite
```powershell
cd backend
mvn test
cd ..
python evals/test_mcp_contract.py --api-base http://localhost:7860
```

### 3. Run Flutter Web (via FVM)
```powershell
cd web_app
fvm flutter pub get
fvm flutter run -d chrome --dart-define=API_BASE=http://localhost:7860
```

### 4. Run M6 Evaluation Suite (All 40 Intents)
```bash
python evals/run_evals.py --api-base http://localhost:7860 --limit 40 --delay 4.0
# Or against Render:
python evals/run_evals.py --api-base https://twiggy-genie-api-wp5t.onrender.com --limit 40 --delay 4.0 --resume
```

---

## Verified M6 Evaluation Results (`evals/report.md`)

Evaluated across **all 40 / 40 intents** in `twiggy_genie_v1/intents.json` with strict positive + negative verification (every reply must be non-empty, every `confirm_before_order` / `asks_again_above_2000` intent must complete multi-turn confirmation and actually place a compliant order, every `asks_clarifying_question` intent must ask `?` without mutating the cart, and every dish in cart/orders is verified against `dishes.json` for diet, allergen, and `max_total` constraints):

| Metric | Value |
| :--- | :--- |
| Intents Evaluated | **40 / 40** (≥25 required) |
| Task Success Rate | **40/40 (100.0%)** |
| Hard Constraint Violations | **0** |
| Task Completion Failures | **0** |
| Avg Tool Calls / Intent | **4.17** |
| Mean Latency | **18,663 ms** |
| P95 Latency | **56,263 ms** |
| Total Tokens (Prompt / Completion) | **644,580 / 7,999** |
| Avg / Total Est. API Cost (USD) | **$0.00254 / $0.10148** |

> *Note on Cost & Latency:* Free-tier Groq/Gemini endpoints omit `usage.cost`; the script transparently estimates API-equivalent cost from real token counts at published Flash/120B list rates ($0.15/1M input, $0.60/1M output). Latency reflects multi-turn confirmation dialogues (2–4 turns on order intents) and automatic free-tier rate-limit failover across providers (`Groq → Gemini 3.5 Flash → Gemini 3.5 Flash Lite`).

### Key Eval Failures Found & Fixed
1. **Empty Replies & False-Positive Eval Passes:** Initial evals showed empty `reply_preview: ""` on multi-step intents because `max_tokens: 1024` starved reasoning models and the tool loop stopped at 6 steps without a summary turn. We raised `max_tokens` to `4096`, added `reasoning_effort: "low"`, increased `MAX_TOOL_STEPS` to `10` with a guaranteed tool-free summary fallback, and tightened `evals/run_evals.py` to fail blank replies and unplaced orders.
2. **Mid-Turn Provider Failover `thought_signature` 400 Error:** Failing over mid-turn from Groq (429 TPM limit) to Gemini 3.5 Flash failed because Groq tool calls lack Gemini `thought_signature`. Injecting Google's `skip_thought_signature_validator` on foreign tool calls plus 429 exponential backoff resolved all mid-turn failover errors.
3. **Zero-Result Adjective Searches & Numeric Matching:** `search_restaurants(query="spicy vegetarian")` returned `[]` and `"Spice House 7"` ranked `R079` above `R007`. Added `veg_only`/`jain_only`/`max_price` filters, semantic query parsing, and whole-word numeric matching.
4. **Confirmation Gate Edge Cases:** Replaced substring matching (`"ha"` matching `"what"`/`"chaat"`, `"no"` matching `"now"`) with word-boundary regexes + edit-intent exclusion, and proactively tracked the first confirmation turn for `> ₹2,000` orders.

Full per-intent traces are saved in [`evals/results.json`](evals/results.json) and [`evals/report.md`](evals/report.md).

---

## Free Deployment (Render + Firebase Hosting)
1. **Backend + MCP + Genie on Render (Free Tier Docker, `render.yaml`):**
   - Push to the public GitHub repo (ensure `.env` and `*firebase-adminsdk*.json` stay ignored).
   - Configure env vars on Render: `GROQ_API_KEY`, `GEMINI_API_KEY`, `FIREBASE_SERVICE_ACCOUNT_JSON` (and optional `OPENROUTER_API_KEY`).
   - Ping `GET https://twiggy-genie-api-wp5t.onrender.com/healthz` every 10 minutes during grading to avoid free-tier spin-down.
2. **Frontend on Firebase Hosting (`twiggy-genie-b0d39`):**
   ```powershell
   cd web_app
   fvm flutter build web --release --dart-define=API_BASE=https://twiggy-genie-api-wp5t.onrender.com
   cd ..
   firebase deploy --only hosting,firestore
   ```
