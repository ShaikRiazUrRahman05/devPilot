# DevPilot

Ask questions about any GitHub repository and get answers that cite the exact files and lines they come from.

DevPilot indexes a repository's code into PostgreSQL (pgvector), finds the relevant chunks for each question with
hybrid search, and streams an answer from an LLM grounded in that code.

## Features
- **GitHub sign-in (OAuth2)**: access tokens are encrypted at rest.
- **Asynchronous, incremental indexing**: files are tracked by Git blob SHA, so re-indexing only fetches and
  embeds files that changed and cleans up deleted ones. GitHub API calls are rate-limited, embeddings are batched,
  and a storage failure marks the index FAILED instead of silently reporting it ready.
- **Hybrid retrieval**: semantic vector search plus Postgres full-text keyword search, merged with Reciprocal
  Rank Fusion. Embeddings match meaning; keywords match exact identifiers.
- **Line-level citations**: line-aligned, overlapping chunks, so every answer cites `path:start-end`.
- **Streaming answers** over Server-Sent Events.
- **Model-agnostic**: one setting switches between a local model (Ollama) and a hosted free tier (Gemini).
- **Built-in retrieval benchmark**: `POST /api/repos/{id}/retrieval-eval` reports Hit@1, Hit@k, MRR and latency
  for vector-only vs hybrid search on a labelled question set (`eval/devpilot-questions.json`).

## Architecture
```
Next.js (React, TypeScript) ──/api──▶ Spring Boot (Java 21)
                                       ├─ Spring Security + GitHub OAuth2
                                       ├─ Indexing: GitHub API → filter → line chunker → embeddings (batched, async)
                                       ├─ Retrieval: pgvector similarity + Postgres full-text → RRF
                                       └─ Chat: prompt + retrieved code → LLM → SSE stream
                                     PostgreSQL + pgvector
                                     LLM via Spring AI: Ollama (local) or Gemini (hosted)
```

## Run locally
Requirements: Java 21+, Node 22+, Docker, [Ollama](https://ollama.com).

```bash
docker compose up -d                                  # Postgres + pgvector on port 5433
ollama pull llama3.2 && ollama pull nomic-embed-text

cp .env.example .env                                  # add your GitHub OAuth app credentials
set -a; source .env; set +a
cd backend && ./mvnw spring-boot:run                  # http://localhost:8080

cd client && npm install && npm run dev               # http://localhost:3000
```

Use Gemini instead of Ollama: set `AI_PROVIDER=gemini` and `GEMINI_API_KEY` (free key from Google AI Studio).
Both providers use 768-dimension embeddings, so the same database works with either.

## Tests
```bash
cd backend && ./mvnw verify    # unit + controller tests, coverage report in target/site/jacoco/index.html
```
JUnit 5, Mockito and MockMvc cover the file filter, chunker, incremental indexing, hybrid retrieval, rank fusion,
the benchmark, controllers and error handling. CI (GitHub Actions) runs the backend tests against a real
pgvector database, lints and builds the frontend, and builds the Docker image.

## Benchmarks
```bash
python3 eval/run_benchmark.py --repo <owner>/<repo> --indexing
```
Reports full vs incremental indexing time and retrieval accuracy for vector vs hybrid search.

## Deploy
Free deployment on Neon + Render + Vercel + Gemini: see [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md).
