# 0035. Replace Deprecated ChatMemory Advisor with Scoped Per-Task Retry History

* Status: Accepted
* Deciders: Development Team
* Date: 2026-12-04

## Technical Story
* Issue: After upgrading to Spring AI `2.1.0`, compiling `ResearcherController.java` emitted four `[removal]` warnings for `ChatMemory`, `InMemoryChatMemoryRepository`, `MessageWindowChatMemory`, and `MessageChatMemoryAdvisor` (`@Deprecated(since = "2.1.0", forRemoval = true)`).

## Context and Problem Statement
`ResearcherController` is a stateless RabbitMQ consumer (`@RabbitListener(queuesToDeclare = @Queue("research-tasks"))`) that processes one research topic per message. It previously wired an `InMemoryChatMemoryRepository`-backed `MessageChatMemoryAdvisor` solely to retain context across its 3-attempt JSON self-correction loop. Beyond triggering `[removal]` compiler warnings in Spring AI `2.1.0`, storing `"pass1-" + topic` entries in a long-lived `InMemoryChatMemoryRepository` leaked conversation history in heap memory across every processed topic.

## Decision Drivers
* **Zero Removal Warnings:** Eliminate all Spring AI `2.1.0` deprecated-for-removal API usages ahead of removal.
* **Bounded Memory Footprint:** Avoid unbounded heap growth from accumulating per-topic histories in an in-memory repository.
* **Preserve Self-Correction Context:** Retain the LLM's previous invalid JSON output and validation error across the 3 retry attempts for a given topic.

## Considered Options
1. **Keep `MessageChatMemoryAdvisor` and suppress warnings** — Retains an unbounded memory leak and breaks when Spring AI removes the deprecated APIs.
2. **Scoped per-task `List<Message>` history passed via `ChatClient.prompt().messages(...)` (Chosen)** — Zero deprecated APIs, exact multi-turn self-correction context within the retry loop, and automatic garbage collection when each task finishes.
3. **Introduce an external persistent chat memory store (Redis/JDBC)** — Unnecessary infrastructure complexity for a single-task retry loop that does not span across separate topics.

## Decision Outcome
Chosen option: **Option 2 — Scoped per-task `List<Message>` conversation history**.

1. **Updated `ResearcherController` (`src/main/java/com/example/demo/web/ResearcherController.java`):**
   - Removed `ChatMemory`, `InMemoryChatMemoryRepository`, `MessageWindowChatMemory`, and `MessageChatMemoryAdvisor` (plus a duplicate `ObjectMapper` import).
   - Maintained a local `List<Message> conversationHistory` per `processResearchTask(String topic)` invocation, appending `UserMessage` and (on parse failure) `AssistantMessage` across the 3-attempt JSON self-correction loop and passing it via `.messages(conversationHistory)`.
2. **Verification:**
   - Executed `./gradlew clean test --no-daemon`, confirming all tests pass with **zero compiler warnings** across main and test sources.

## Consequences

### Positive
* Eliminates all remaining `[removal]` compiler warnings across the entire Java codebase.
* Removes an unbounded heap memory leak from long-running `researcher-agent` / `blog-agent` containers.
* Keeps retry logic explicit, self-contained, and easier to trace.

### Negative
* If future requirements call for cross-message conversational state across separate RabbitMQ tasks, a dedicated persistent memory mechanism will need to be introduced explicitly.
