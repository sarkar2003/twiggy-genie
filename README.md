# Twiggy Genie

AI-powered food ordering platform built for **India AI Open (Round 2)** featuring:
- **Twiggy Commerce Backend** (Spring Boot 4.0.1 + Java 21 + Cloud Firestore `asia-south1` + in-memory `twiggy_genie_v1` catalog)
- **Stateless Streamable HTTP MCP Server** at `/mcp` exposing all 8 typed tools
- **Genie Agent** powered by OpenRouter (`nvidia/nemotron-3.5-super-vl:free`) with code-enforced guardrails, Hinglish support, weather/time-of-day suggestions, and shared-link group orders
- **Flutter Web App** (FVM `stable`) styled with [design.md](design.md) dark cinematic tokens, Lucide icons, shimmer skeletons, and Web Speech voice ordering (`speech_to_text` + `flutter_tts`)
- **M6 Evaluation Suite** (`evals/run_evals.py`) with checkpointing/resume across all 40 intents

---

## Live URLs
- **Web App (Firebase Hosting):** https://twiggy-genie-b0d39.web.app
- **API & MCP Server (Render Free Docker):** https://twiggy-genie-api-wp5t.onrender.com
- **Health Check:** https://twiggy-genie-api-wp5t.onrender.com/healthz
- **MCP Endpoint:** `https://twiggy-genie-api-wp5t.onrender.com/mcp`

---

## Quick Start (Local)

### 1. Run Backend (Spring Boot 4, port `7860`)
```powershell
cp .env.example .env
# Add OPENROUTER_API_KEY and FIREBASE_SERVICE_ACCOUNT_PATH in .env (never commit .env!)
powershell -ExecutionPolicy Bypass -File .\run-local.ps1
```

### 2. Get a Test Token (Required Contract)
```bash
curl -X POST https://twiggy-genie-api-wp5t.onrender.com/api/eval/token \
  -H "Content-Type: application/json" \
  -d '{"diet":"veg","allergens":["peanut"],"city":"Bengaluru","budget":500}'
# Returns: {"token":"eyJ...","user_id":"eval_..."}
```
Use the returned token as `Authorization: Bearer <token>` for `/mcp` and all `/api/**` endpoints.

### 3. Connect an External MCP Client (`/mcp`)
- **Endpoint:** `POST /mcp` (Stateless Streamable HTTP JSON-RPC 2.0)
- **Tools exposed:** `search_restaurants`, `get_menu`, `add_to_cart`, `view_cart`, `preview_order`, `place_order`, `track_order`, `cancel_order`
- **Cursor (`mcp.json`):**
  ```json
  {
    "mcpServers": {
      "twiggy-genie": {
        "url": "https://twiggy-genie-api-wp5t.onrender.com/mcp",
        "headers": { "Authorization": "Bearer <YOUR_TOKEN>" }
      }
    }
  }
  ```
- **Claude Desktop (`mcp-remote`):**
  ```bash
  npx mcp-remote https://twiggy-genie-api-wp5t.onrender.com/mcp --header "Authorization: Bearer <YOUR_TOKEN>"
  ```

### 4. Run Flutter Web (via FVM)
```powershell
cd web_app
fvm flutter pub get
fvm flutter run -d chrome --dart-define=API_BASE=http://localhost:7860
```

### 5. Run M6 Evaluation Suite
```bash
python evals/run_evals.py --api-base https://twiggy-genie-api-wp5t.onrender.com --limit 10 --delay 3.5 --resume
```

---

## Free No-Card Deployment (Render + Firebase Spark)
1. **Backend + MCP + Genie on Render (Free Tier, 512 MB RAM, 750 hrs/mo):**
   - Push this repo to a **public** GitHub repository (ensure `.env` and `*firebase-adminsdk*.json` are NOT committed).
   - In Render → **New + → Blueprint** (uses `render.yaml`) or **Web Service** (Docker, Root Directory: `backend`), select **Free** plan, and set `OPENROUTER_API_KEY` and `FIREBASE_SERVICE_ACCOUNT_JSON`.
   - Point a free monitor (e.g. `cron-job.org` or `UptimeRobot`) at `GET https://twiggy-genie-api-wp5t.onrender.com/healthz` every 10 minutes during grading to avoid cold starts.
2. **Frontend on Firebase Hosting (`twiggy-genie-b0d39`, Spark Free Tier):**
   ```powershell
   cd web_app
   fvm flutter build web --release --dart-define=API_BASE=https://twiggy-genie-api-wp5t.onrender.com
   cd ..
   firebase deploy --only hosting,firestore
   ```
