package com.example.demo.infrastructure;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClient;

import java.util.HashMap;
import java.util.Map;

@Service
public class OpaClient {
    private static final Logger log = LoggerFactory.getLogger(OpaClient.class);

    private final RestClient restClient;
    private final String opaUrl;

    public OpaClient(RestClient restClient, 
                     @Value("${opa.url}") String opaUrl) {
        if (opaUrl == null || !opaUrl.startsWith("http")) {
            throw new IllegalArgumentException("Invalid OPA URL provided. Must be a valid http(s) URL.");
        }
        this.restClient = restClient;
        this.opaUrl = opaUrl;
    }

    public static class OpaResponse {
        private OpaResult result;

        public OpaResult getResult() {
            return result;
        }

        public void setResult(OpaResult result) {
            this.result = result;
        }
    }

    public static class OpaResult {
        private boolean allow;

        public boolean isAllow() {
            return allow;
        }

        public void setAllow(boolean allow) {
            this.allow = allow;
        }
    }

    public String getOpaUrl() {
        return opaUrl;
    }

    public boolean evaluatePolicy(Map<String, Object> requestInput) {
        return evaluatePolicy(this.opaUrl, requestInput);
    }

    public boolean evaluatePolicy(String url, Map<String, Object> requestInput) {
        Map<String, Object> body = new HashMap<>();
        body.put("input", requestInput);

        try {
            OpaResponse resultBody = restClient.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(OpaResponse.class);
            if (resultBody != null && resultBody.getResult() != null) {
                return resultBody.getResult().isAllow();
            }
        } catch (Exception e) {
            log.error("Error calling OPA server at {}: {}", url, e.getMessage());
            return false; // Fail-safe (Deny on error)
        }
        return false;
    }
}
