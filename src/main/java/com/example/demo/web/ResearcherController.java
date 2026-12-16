package com.example.demo.web;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.amqp.rabbit.annotation.Queue;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.demo.config.WebCrawlerConfig;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
@Profile("researcher")
public class ResearcherController {

    public record Fact(String claim, String sourceUrl) {}
    public record ResearchReport(String summary, List<Fact> facts) {}

    private final ChatClient factGathererClient;
    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ResearcherController(ChatClient.Builder chatClientBuilder,
                                RabbitTemplate rabbitTemplate,
                                WebCrawlerConfig webCrawlerConfig,
                                @Value("${RESEARCHER_PROMPT:You are a senior cybersecurity researcher specializing in application, mobile, cloud, and supply chain security. Conduct thorough, source-backed research before synthesizing findings:\n1. Decompose the user's topic into 2 to 4 focused sub-queries covering every distinct technology or concept in the topic (e.g., if the topic covers both third-party libraries and WebViews, research BOTH explicitly).\n2. Call searchWeb with concise 2-4 word technical queries (up to 4 searches total) to find deep technical documentation, OWASP Cheat Sheets, standards, and security articles.\n3. Call searchSecurityAdvisories (1 to 2 targeted lookups) with key technology terms to retrieve real, recent NIST NVD CVEs, CVSS scores, and CWEs.\n4. Call crawl on 4 to 8 of the most relevant, topic-specific URLs you discovered (avoid crawling generic homepages unless no specific pages exist).\n5. Synthesize 10 to 18 concrete, non-overlapping, technically rigorous facts backed by the actual crawled sources and CVE advisories. Never fabricate claims or URLs.}") String researcherPrompt) {
        this.rabbitTemplate = rabbitTemplate;

        ChatClient baseClient = chatClientBuilder.build();

        // Pass 1 Client
        this.factGathererClient = baseClient.mutate()
                .defaultSystem(researcherPrompt)
                .defaultAdvisors(new SimpleLoggerAdvisor())
                .defaultTools(webCrawlerConfig)
                .build();
    }

    @RabbitListener(queuesToDeclare = @Queue("research-tasks"))
    public void processResearchTask(String topic) {
        System.out.println("Researcher Agent received topic: " + topic);

        try {
            // Pass 1: Gather facts
            System.out.println("Starting Pass 1 (Fact Gathering) for: " + topic);
            
            BeanOutputConverter<ResearchReport> converter = new BeanOutputConverter<>(ResearchReport.class);
            String formatInstructions = converter.getFormat();
            
            String promptText = "Conduct deep, source-backed security research on the following topic, making sure to research EVERY distinct technology and sub-topic mentioned: " + topic +
                    "\n\nCover multiple technical dimensions: (1) specific attack surfaces, vulnerability classes, and CWEs, (2) real-world CVEs or advisories from NVD, (3) concrete architectural hardening controls and secure coding mitigations (e.g., OWASP Cheat Sheets / MASVS / NIST guidance), and (4) supply chain, remediation, or governance implications. " +
                    "Use multiple focused searchWeb queries, call searchSecurityAdvisories for relevant CVEs, and crawl specific technical articles before producing 10-18 non-overlapping, source-backed facts with exact source URLs.\n\n" + formatInstructions;
            
            List<Message> conversationHistory = new ArrayList<>();
            ResearchReport report = null;
            int maxAttempts = 3;
            for (int i = 1; i <= maxAttempts; i++) {
                String response = null;
                try {
                    conversationHistory.add(new UserMessage(promptText));
                    response = factGathererClient.prompt()
                            .messages(conversationHistory)
                            .call()
                            .content();

                    report = converter.convert(response);
                    break; // Success!
                } catch (Exception e) {
                    System.err.println("Attempt " + i + " failed to parse JSON. Error: " + e.getMessage());
                    if (i == maxAttempts) {
                        throw e;
                    }
                    if (response != null && !response.isBlank()) {
                        conversationHistory.add(new AssistantMessage(response));
                    }
                    // Self-correction prompt
                    promptText = "Your previous response was not valid JSON or did not match the schema. " +
                                 "Error: " + e.getMessage() + "\n\n" +
                                 "Please try again. You must output valid JSON matching this schema:\n" + formatInstructions;
                }
            }

            StringBuilder factsBuilder = new StringBuilder();
            if (report.summary() != null && !report.summary().isBlank()) {
                factsBuilder.append("Context Overview: ").append(report.summary().trim()).append("\n\nResearch Findings:\n");
            }
            if (report.facts() != null) {
                java.util.Set<String> seenClaims = new java.util.HashSet<>();
                for (Fact f : report.facts()) {
                    if (f.claim() != null && !f.claim().isBlank()) {
                        String normalized = f.claim().trim().toLowerCase();
                        if (seenClaims.add(normalized)) {
                            factsBuilder.append("- ").append(f.claim().trim());
                            if (f.sourceUrl() != null && !f.sourceUrl().isBlank()) {
                                factsBuilder.append(" (Source: ").append(f.sourceUrl().trim()).append(")");
                            }
                            factsBuilder.append("\n");
                        }
                    }
                }
            }
            String facts = factsBuilder.toString();
            
            System.out.println("Gathered facts to be considered for the blog:\n" + facts);

            // Send compiled content to Supervisor Agent
            System.out.println("Sending compiled content to Supervisor Agent for topic: " + topic);
            Map<String, String> payload = new HashMap<>();
            payload.put("topic", topic);
            payload.put("facts", facts);
            String jsonPayload = objectMapper.writeValueAsString(payload);
            rabbitTemplate.convertAndSend("supervisor-tasks", jsonPayload);

        } catch (Exception e) {
            System.err.println("Error processing topic " + topic + ": " + e.getMessage());
            e.printStackTrace();
        }
    }
}
