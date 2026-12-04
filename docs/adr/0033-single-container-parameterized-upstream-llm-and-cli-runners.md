# 0033. Single-Container Deployment, Parameterized Upstream LLM Targeting, and Runtime CLI Flags

* Status: Accepted
* Deciders: Development Team
* Date: 2026-12-04

## Technical Story
* Issue: Running `docker-compose.yml` always launched three separate Spring Boot containers (`supervisor-agent`, `researcher-agent`, `image-agent`) with `SPRING_AI_OLLAMA_BASE_URL=http://192.168.100.190:11434`. When targeting a local OpenAI-compatible LLM (such as `llama.cpp` at `http://127.0.0.1:9931/v1`) or another upstream endpoint, `researcher-agent` failed with `Connection refused: /192.168.100.190:11434` because only `OllamaChatAutoConfiguration` was excluded while `OllamaApiAutoConfiguration` and `OllamaEmbeddingAutoConfiguration` remained active in Spring AI 2.x.

## Context and Problem Statement
Local development and flexible upstream LLM evaluation require:
1. A lightweight deployment topology that avoids running three separate JVM containers (~3 GB RAM combined) on developer workstations.
2. Complete suppression of Ollama auto-configuration when switching to the Spring AI OpenAI-compatible client, since `spring-ai-starter-model-ollama` 2.1 registers four auto-configuration classes (`OllamaApiAutoConfiguration`, `OllamaChatAutoConfiguration`, `OllamaEmbeddingAutoConfiguration`, and `OllamaDecisionAutoConfiguration`).
3. Runtime parameterization so a single container can point to any OpenAI-compatible upstream LLM (`llama.cpp`, remote Ollama `/v1`, Open-WebUI `/api`, vLLM, or OpenAI) directly from Bash or PowerShell CLI invocations without editing compose files.

## Decision Drivers
* **Developer Ergonomics & Resource Efficiency:** Run all three agent profiles (`supervisor`, `researcher`, `image-agent`) inside one container when horizontal scaling is unnecessary.
* **Provider Portability:** Target any OpenAI-compatible upstream LLM via standard parameters (`LLM_BASE_URL`, `LLM_MODEL`, `LLM_API_KEY`, `LLM_TIMEOUT`).
* **Zero-Conflict Auto-Configuration:** Prevent Spring AI `ChatModel` bean ambiguity and stray connections to hardcoded Ollama IPs.
* **Cross-Platform CLI Parity:** Provide defensive, consistent runtime flags in both `run-and-submit.sh` (Bash) and `run-and-submit.ps1` (PowerShell).
* **Backward Compatibility:** Preserve the existing multi-container `docker-compose.yml` workflow unchanged.

## Considered Options
1. **Maintain only `docker-compose.yml` with override files** — Requires layering compose files, still spawns 3 JVM containers, and inherits `SPRING_AI_OLLAMA_BASE_URL` from the base file.
2. **Add standalone `docker-compose.single.yml` + `local-llm` profile + CLI flags (Chosen)** — Clean single-container topology parameterized via env vars and exposed through both shell scripts, while keeping `docker-compose.yml` intact.
3. **Remove multi-container mode entirely** — Breaks independent scaling and per-agent model specialization (e.g., separate vision model for `image-agent`).

## Decision Outcome
Chosen option: **Option 2 — Standalone `docker-compose.single.yml`, `local-llm` Spring profile, and runtime CLI parameters**.

1. **Full Ollama Auto-Configuration Exclusion (`src/main/resources/application-local-llm.properties`):**
   - Excludes all four Spring AI 2.1 Ollama auto-configurations (`OllamaApiAutoConfiguration`, `OllamaChatAutoConfiguration`, `OllamaEmbeddingAutoConfiguration`, `OllamaDecisionAutoConfiguration`).
   - Binds `spring.ai.openai.base-url`, `api-key`, and `chat.options.model` to `LLM_BASE_URL` (default `http://127.0.0.1:9931/v1`), `LLM_API_KEY` (`dummy`), and `LLM_MODEL` (`local-model`).
2. **Single-Container Compose Topology (`docker-compose.single.yml`):**
   - Consolidates `supervisor`, `researcher`, and `image-agent` into one hardened `blog-agent` container (`SPRING_PROFILES_ACTIVE=supervisor,researcher,image-agent,local-llm`) alongside `rabbitmq` and `opa`.
   - Routes inter-agent HTTP calls to `localhost:8080` and forwards host LLM traffic via `host.docker.internal:host-gateway` (defaulting `LLM_BASE_URL` to `http://host.docker.internal:9931/v1`).
3. **Runtime CLI Flags (`run-and-submit.sh` & `run-and-submit.ps1`):**
   - Added `--single`/`-Single`, `--llm-url`/`-LlmUrl`, `--llm-model`/`-LlmModel`, `--llm-api-key`/`-LlmApiKey`, `--llm-timeout`/`-LlmTimeout`, `--trusted-oss-url`/`-TrustedOssUrl`, and `--recreate`/`-Recreate`.
   - Passing any LLM parameter automatically selects `docker-compose.single.yml`, tears down any conflicting compose stack to avoid port collisions, and recreates the container so new runtime settings take effect.
   - Uses explicit `127.0.0.1:8081` (rather than `localhost:8081`) for health checks and topic submission to avoid Windows Docker Desktop IPv6 (`::1`) resolution timeouts in PowerShell `Invoke-WebRequest`.
4. **End-to-End Verification (2026-12-04):**
   - Verified full pipeline execution (`run-and-submit.ps1 -LlmUrl "http://host.docker.internal:9931/v1" -LlmModel "local-model"`) from Pass 1 Researcher → RabbitMQ → TextHumanizer → Pass 2 Blogger → in-container Image Agent (`http://localhost:8080/image`) → local standalone & WordPress Gutenberg HTML output.

## Consequences

### Positive
* Eliminates `Connection refused: /192.168.100.190:11434` when running against local or custom OpenAI-compatible LLMs.
* Cuts local container memory footprint by consolidating three JVM containers into one.
* Enables switching upstream LLM endpoints and models on the command line without modifying tracked files.

### Negative
* In single-container mode, `supervisor`, `researcher`, and `image-agent` share a single `LLM_MODEL` and JVM process (losing per-agent model specialization and independent horizontal scaling available in `docker-compose.yml`).
* On native Linux Docker (outside Docker Desktop), host-bound `127.0.0.1` LLMs must listen on `0.0.0.0` (or the Docker bridge IP) for `host.docker.internal` to reach them.
