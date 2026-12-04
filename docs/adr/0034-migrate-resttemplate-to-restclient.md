# 0034. Migrate RestTemplate to Spring RestClient

* Status: Accepted
* Deciders: Development Team
* Date: 2026-12-04

## Technical Story
* Issue: After upgrading to Spring Boot `4.2.0` (Spring Framework 7), compilation emitted `[removal]` warnings across `RestTemplateConfig`, `OpaClient`, `AgentOrchestrator`, `BlogAgentService`, and `AgentOrchestratorTest` because `org.springframework.web.client.RestTemplate` is deprecated and marked for removal.

## Context and Problem Statement
`RestTemplate` has been in maintenance mode and is now formally marked for removal in Spring Framework 7 / Spring Boot 4.2+. Leaving `RestTemplate` in the codebase risks future upgrade breakage and generates noisy compiler warnings during Docker and CI builds. Additionally, `BlogAgentService` held an unused, unconfigured `new RestTemplate()` field without timeouts.

## Decision Drivers
* **Forward Compatibility:** Eliminate `[removal]` compiler warnings ahead of Spring Framework removing `RestTemplate`.
* **Consistent Timeout Enforcement:** Route synchronous HTTP calls through a single configured `RestClient` bean with explicit connect (5s) and read (120s) timeouts.
* **Minimal Behavioral Risk:** Preserve existing OPA fail-closed semantics and Image Agent error handling without introducing reactive WebClient overhead.

## Considered Options
1. **Suppress deprecation warnings (`@SuppressWarnings("removal")`)** — Hides technical debt and still breaks on future Spring Framework upgrades.
2. **Migrate to synchronous `RestClient` (Chosen)** — Official Spring replacement with fluent API, direct `SimpleClientHttpRequestFactory` timeout support, and zero new dependencies.
3. **Migrate to reactive `WebClient`** — Adds reactive complexity for simple synchronous HTTP calls (OPA policy check and Image Agent request).

## Decision Outcome
Chosen option: **Option 2 — Migrate all synchronous HTTP calls to `RestClient`**.

1. **Replaced `RestTemplateConfig` with `RestClientConfig` (`src/main/java/com/example/demo/config/RestClientConfig.java`):**
   - Exposes a `RestClient` bean backed by `SimpleClientHttpRequestFactory` with 5s connect and 120s read timeouts.
2. **Updated `OpaClient` and `AgentOrchestrator`:**
   - Replaced `RestTemplate` injection and `postForEntity`/`postForObject` calls with `RestClient.post().uri(...).contentType(MediaType.APPLICATION_JSON).body(...).retrieve().body(...)`.
   - Preserved fail-closed (`return false`) behavior in `OpaClient` and non-critical error logging in `AgentOrchestrator`.
3. **Removed Unused `RestTemplate` Field in `BlogAgentService`:**
   - Deleted the unused `new RestTemplate()` field and import.
4. **Updated Unit Tests (`AgentOrchestratorTest`):**
   - Replaced the `RestTemplate` mock with a deep-stubbed `RestClient` mock; verified with `./gradlew clean test`.

## Consequences

### Positive
* Zero `RestTemplate` deprecation/removal warnings during Gradle and Docker builds.
* Cleaner fluent HTTP calls without boilerplate `HttpHeaders` / `HttpEntity` wrappers.
* Ready for future Spring Framework major upgrades.

### Negative
* Mocking `RestClient`'s fluent builder chain in unit tests requires deep stubs (`Answers.RETURNS_DEEP_STUBS`) or `MockRestServiceServer` when adding new HTTP unit tests.
