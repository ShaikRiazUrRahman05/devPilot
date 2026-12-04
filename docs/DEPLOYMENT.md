# Deploying DevPilot for free

| Part | Service (free tier) |
|---|---|
| Database (Postgres + pgvector) | Neon |
| Backend (Spring Boot, Docker) | Render |
| Frontend (Next.js) | Vercel |
| AI models | Google Gemini API (free tier) |

The browser only talks to the Vercel app. Vercel proxies `/api`, `/oauth2` and `/login/oauth2` to the
backend (see `client/next.config.ts`), so the session cookie stays first-party.

## 1. Gemini API key
1. Go to https://aistudio.google.com/apikey and create a key (no card needed for the free tier).
2. Check the free-tier models in AI Studio. If `gemini-2.5-flash` is not available, set `GEMINI_CHAT_MODEL`
   to a free "flash" model listed there.

## 2. Database (Neon)
1. Create a project at https://neon.tech.
2. In the SQL editor run: `CREATE EXTENSION IF NOT EXISTS vector;`
3. Copy the connection details. The backend needs them as:
   - `DB_URL=jdbc:postgresql://<host>/<database>?sslmode=require`
   - `DB_USERNAME`, `DB_PASSWORD`

## 3. Backend (Render)
1. New > Web Service > connect the GitHub repo.
2. Root directory: `backend`. Runtime: Docker. Instance: Free.
3. Environment variables:

| Name | Value |
|---|---|
| `AI_PROVIDER` | `gemini` |
| `GEMINI_API_KEY` | your key |
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | from Neon |
| `GITHUB_CLIENT_ID`, `GITHUB_CLIENT_SECRET` | from step 5 (add after creating the OAuth app) |
| `APP_PUBLIC_URL` | `https://<your-app>.vercel.app` |
| `FRONTEND_URL` | `https://<your-app>.vercel.app` |
| `CORS_ALLOWED_ORIGINS` | `https://<your-app>.vercel.app` |
| `COOKIE_SECURE` | `true` |
| `TOKEN_ENCRYPTOR_PASSWORD` | a long random string |
| `TOKEN_ENCRYPTOR_SALT` | 16 hex characters, e.g. from `openssl rand -hex 8` |
| `GITHUB_API_DELAY_MS` | `100` |

4. Deploy, then open `https://<backend>.onrender.com/actuator/health`. It should show `{"status":"UP"}`.

Render's free instance sleeps after ~15 minutes idle; the first request after that takes about a minute.

## 4. Frontend (Vercel)
1. New Project > import the repo. Root directory: `client`.
2. Environment variables:
   - `BACKEND_URL=https://<backend>.onrender.com`
   - `NEXT_PUBLIC_API_BASE_URL=/`
3. Deploy and note the URL.

## 5. GitHub OAuth app for production
1. https://github.com/settings/developers > New OAuth App (keep your local one separate).
2. Homepage URL: `https://<your-app>.vercel.app`
3. Authorization callback URL: `https://<your-app>.vercel.app/login/oauth2/code/github`
4. Put the client ID and a new secret into Render, then redeploy the backend.

## 6. Check
Sign in on the Vercel URL, index a small repo, ask a question. If the answer appears only at the end instead of
streaming, the proxy is buffering; the app still works.

## Free-tier limits to know
- Gemini's free tier has per-minute request limits. Indexing retries with backoff (`spring.ai.openai.max-retries`),
  so large repos index slowly rather than failing. Start with repos under ~300 files.
- Free-tier Gemini requests may be used by Google to improve its products. Index only code you are happy to share.
