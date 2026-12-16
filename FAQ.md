# Frequently Asked Questions (FAQ) & Gotchas

This document contains a list of common issues, "gotchas", and lessons learned during the development of the Spring AI Blog Agent. If you are experiencing weird behavior or build failures, check here first!

### 1. Why is my Researcher Agent getting the Blogger Agent's system prompt?
**Symptom:** The logs show that your first AI call (e.g., `factGathererClient`) is using the system instructions meant for the second AI call (e.g., `bloggerClient`).

**Cause:** In Spring AI, the `ChatClient.Builder` is **mutable**. If you use the same builder instance to construct multiple clients and call `.defaultSystem(...)`, it will overwrite the system prompt for all clients built from that builder.

**Solution:** Build a base `ChatClient` first, and then use the `.mutate()` method to branch off separate configurations:
```java
ChatClient baseClient = chatClientBuilder.build();

this.clientOne = baseClient.mutate()
        .defaultSystem("Prompt 1")
        .build();

this.clientTwo = baseClient.mutate()
        .defaultSystem("Prompt 2")
        .build();
```

### 2. Spring AI is throwing a `405 Method Not Allowed` when hitting my local LLM
**Symptom:** You receive an exception like `405: {"detail":"Method Not Allowed"}`.

**Cause:** You are likely pointing Spring AI's `spring.ai.openai.base-url` at an Open-WebUI instance without appending the API path. Spring AI automatically appends `/v1/chat/completions` to your base URL. If your base URL is `http://192.168.100.190:8080`, Spring AI hits `http://192.168.100.190:8080/v1/chat/completions`, which is an Open-WebUI frontend HTML route, not an API route. 

**Solution:** Ensure your Open-WebUI base URL ends with `/api`.
*Correct:* `spring.ai.openai.base-url=http://192.168.100.190:8080/api`

### 3. Application fails to start with `UnsatisfiedDependencyException` involving `ChatModel`
**Symptom:** Spring Boot crashes on startup complaining about `expected single matching bean but found 2: ollamaChatModel, openAiChatModel`.

**Cause:** You have both `spring-ai-starter-model-ollama` and `spring-ai-starter-model-openai` on your classpath. Spring tries to auto-configure both chat models, leaving the `ChatClient.Builder` confused about which one to inject.

**Solution:** Exclude the auto-configuration for the model you aren't using in your `application.properties`. For example, to use OpenAI and disable Ollama Chat auto-configuration:
```properties
spring.autoconfigure.exclude=org.springframework.ai.model.ollama.autoconfigure.OllamaChatAutoConfiguration
```

### 4. Gradle build fails with `Could not find org.springframework.ai:spring-ai-starter-openai:`
**Symptom:** Gradle cannot resolve the OpenAI starter dependency when compiling the project.

**Cause:** In Spring AI version `2.0.0` (and later), the naming convention for starter dependencies was changed to include `-model-`.

**Solution:** Update your `build.gradle`:
*Old:* `implementation 'org.springframework.ai:spring-ai-starter-openai'`
*New:* `implementation 'org.springframework.ai:spring-ai-starter-model-openai'`

### 5. `java.net.UnknownHostException: open-webui` in Docker
**Symptom:** The AI agent throws an `UnknownHostException` when attempting to reach the local LLM.

**Cause:** You set the base URL to use a hostname (like `open-webui`) that is not resolvable within the Docker network where the agent is running.

**Solution:** Use the explicit IP address of the host machine running the LLM (e.g., `http://192.168.100.190:8080/api`).

### 6. Spring AI throws `404: 404` NotFoundException when pointing to Ollama's OpenAI API
**Symptom:** You attempt to use Ollama's OpenAI-compatible endpoint by setting `spring.ai.openai.base-url=http://192.168.100.190:11434` and get a `404 Not Found` error.

**Cause:** Starting with version 2.0.0, Spring AI utilizes the official OpenAI Java Client. By default, the official client expects the base URL to include the `/v1` path segment. If you omit it, the client appends `/chat/completions` directly to port 11434, which is not a valid endpoint on Ollama.

**Solution:** Append `/v1` to the end of your Ollama base URL.
*Correct:* `spring.ai.openai.base-url=http://192.168.100.190:11434/v1`

### 7. Files saved by the agent in Docker aren't appearing locally
**Symptom:** The agent successfully generates a file (like a blog draft) and saves it to `/app/blog.html`, but you don't see it on your local machine.

**Cause:** The root `/app/` directory inside the Docker container is not mounted to your local host. Only specific subdirectories (like `/app/config/` and `/app/output/`) are mapped via volumes in `docker-compose.yml`.

**Solution:** Instruct the agent or update your code to save output files to `/app/output/` instead of `/app/`. They will immediately appear in the `./output/` directory on your local machine.

### 8. `run-and-submit.sh` times out waiting for the Supervisor API (404 Not Found)
**Symptom:** When running `./run-and-submit.sh "<topic>"`, the script hangs on `⏳ Waiting for Supervisor Agent API to become available...` and eventually fails. Checking the logs reveals a `404 Not Found` for the `/actuator/health` endpoint.

**Cause:** By default, the script pulls a pre-built Docker image from `ghcr.io` which may be outdated and missing the proper Actuator endpoint configurations. However, your local codebase might have these correctly configured in `build.gradle` and `application.properties`.

**Solution:** Force the script to build the image from your local source code instead of pulling the remote image by appending the `--build` flag:
```bash
./run-and-submit.sh --build "Your topic here"
```

### 9. Application crashes on startup with `java.io.FileNotFoundException: request-activity.log (Is a directory)`
**Symptom:** When running `docker-compose up`, the Supervisor Agent immediately exits. The logs show Logback failing to open `request-activity.log` because it "Is a directory".

**Cause:** You mapped `request-activity.log` as a file volume in `docker-compose.yml`, but the file did not exist on your host machine before running Docker Compose. Docker assumes missing host paths are directories and automatically creates an empty folder in its place.

**Solution:** Remove the directory and create an empty file:
```bash
rm -rf request-activity.log
touch request-activity.log
```

### 10. Spring AI ChatModel beans ambiguity in test context
**Symptom:** Running local tests (e.g. `./gradlew test`) fails with `NoUniqueBeanDefinitionException` during Spring application context loading.

**Cause:** The project includes both `spring-ai-starter-model-ollama` and `spring-ai-starter-model-openai` starters. When tests run, Spring tries to auto-configure both chat models, leaving the container unable to uniquely resolve a single `ChatModel` bean.

**Solution:** Provide a dedicated test configuration file `src/test/resources/application.properties` that disables the unused chat model auto-configuration (e.g., `spring.autoconfigure.exclude=org.springframework.ai.model.ollama.autoconfigure.OllamaChatAutoConfiguration`) and sets dummy API keys.

### 11. OPA path authorization failing on tool objects (e.g., WriteRequest)
**Symptom:** OPA policies fail to authorize file writes, throwing a `SecurityException`, even when writing to an allowed path (like `/tmp`).

**Cause:** In `OpaGuardrailAspect.java`, path extraction for `writeFile` was using `args[0].toString()`. Since the first parameter is a `WriteRequest` record, this evaluated to `"WriteRequest[absolutePath=/tmp/..., content=...]"` which failed simple prefix checks in `agent_files.rego`.

**Solution:** Safely typecast the argument to `WriteRequest` inside the aspect and extract the raw path field (`writeRequest.absolutePath()`).

### 12. AutoDraftService Git PR creation failing with untracked files
**Symptom:** The automated PR creation process in `AutoDraftService.java` fails with a git error during branch staging.

**Cause:** The service was adding files to git from the root directory, while `WordPressTool.java` actually saved them under `output/`. Furthermore, `output/` is ignored by `.gitignore`, causing git to ignore these files by default.

**Solution:** Correct the path mapping in the git command to use the `output/` directory, and add the force flag (`git add -f`) to ensure the ignored files are staged correctly.

### 13. OPA container exiting on startup due to parser error (topic rejections)
**Symptom:** The OPA container exits immediately on startup with a parser error pointing to the `some ... in ...` syntax in `policy.rego`. When attempting to process blog topics, the supervisor-agent prints:
`Topic rejected by OPA policy: <topic>`
`Error calling OPA server: I/O error on POST request for "http://opa:8181/v1/data/blog": opa`

**Cause:** OPA was started with the `--v0-compatible` flag. Under this configuration, the `in` keyword (e.g. `some word in banned_words` in `policy.rego`) is not enabled by default, causing compilation failure and container crash. When the supervisor-agent tries to connect to OPA, it receives a connection failure and defaults to a fail-safe deny, rejecting all topics.

**Solution:** Add the explicit import statement `import future.keywords.in` at the top of [policy.rego](file:///Users/jsoehner/spring-ai-blog-agent/policy.rego) (or any other affected `.rego` files) to enable the modern keyword syntax.

### 14. Prometheus container crashing on startup in read-only environment
**Symptom:** The Prometheus container logs show `panic: Unable to create mmap-ed active query log` and the container exits with code `2`.

**Cause:** The docker-compose setup configures the Prometheus container with `read_only: true` and mounts `/prometheus` as a `tmpfs` volume. Since the container runs as user `nobody` (UID `65534`), it does not have write access to the root-owned `tmpfs` mounted at `/prometheus`, causing it to crash when attempting to create directories/files.

**Solution:** Configure the Prometheus service in [docker-compose.yml](file:///Users/jsoehner/spring-ai-blog-agent/docker-compose.yml) to write its runtime TSDB data to `/tmp/prometheus` using the `--storage.tsdb.path=/tmp/prometheus` option. Since `/tmp` is a world-writable tmpfs, this succeeds.

### 15. Docker Hub Pull Failures / Rate Limit Errors (`toomanyrequests`)
**Symptom:** When running `docker-compose up` or `docker compose pull`, Docker fails to pull `rabbitmq:3-management`, `openpolicyagent/opa:latest-debug`, or `prom/prometheus:latest` with a rate limit or network error.

**Cause:** Docker Hub imposes pull rate limits for anonymous requests, and corporate/constrained environments may block direct access to Docker Hub (`docker.io`).

**Solution:** Use the `DOCKER_REGISTRY_PREFIX` environment variable or add it to a `.env` file to prefix the Docker Hub images with a mirror or local registry cache. For example:
```bash
export DOCKER_REGISTRY_PREFIX=mirror.gcr.io/
docker compose up -d
```
Or define it in a `.env` file in the root of the project:
```properties
DOCKER_REGISTRY_PREFIX=mirror.gcr.io/
```

### 16. How to make Prometheus or other non-essential containers optional?
**Symptom:** You want to run the core application (agents, rabbitmq, and OPA) without starting monitoring tools like Prometheus to save system resources or avoid pulling their images.

**Solution:** Non-essential services like `prometheus` are configured with a Docker Compose profile (`monitoring`). This keeps them disabled by default. If you want to enable them, set the `COMPOSE_PROFILES` environment variable:
```bash
# Enable monitoring profile
export COMPOSE_PROFILES=monitoring
docker compose up -d
```
Or define it in your `.env` file:
```properties
COMPOSE_PROFILES=monitoring
```

### 17. Why did the Researcher Agent finish too quickly with shallow or generic security facts?
**Symptom:** A blog post completes in under two minutes, and the generated draft only discusses generic security portals (like OWASP/CISA homepages) while missing key sub-topics from the prompt (e.g., WebView hardening).

**Cause:** Previously, `ResearcherController` enforced a strict *"ONLY perform exactly ONE search"* prompt rule, and `WebCrawlerConfig.searchWeb()` only ran a literal Wikipedia query that fell back to generic homepages whenever a compound topic returned zero hits. Crawling those homepages captured navigation menus truncated at 2,000 characters.

**Solution:** As of [ADR-0037](docs/adr/0037-multi-source-security-research-and-nvd-cve-integration.md), the Researcher Agent now decomposes topics into 2–4 focused queries across **OWASP Cheat Sheets**, **Wikipedia (with keyword fallback)**, **allowlisted Hacker News security articles**, and **NIST NVD CVE API v2.0** (`searchSecurityAdvisories`), and extracts main article bodies up to 4,500 characters per URL. Remember to rebuild your local Docker image with `--build` / `-Build` when running local code changes:
```powershell
.\run-and-submit.ps1 -Single -Build "Security of 3rd party libraries and Webviews"
```



