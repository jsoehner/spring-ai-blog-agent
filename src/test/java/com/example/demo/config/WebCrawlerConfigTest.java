package com.example.demo.config;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebCrawlerConfigTest {

    private final WebCrawlerConfig config = new WebCrawlerConfig();

    @Test
    void testAllowsExactAndSubdomainAllowlistedUrls() {
        assertTrue(config.isSafeUrl("https://owasp.org/www-project-top-ten/"));
        assertTrue(config.isSafeUrl("https://cheatsheetseries.owasp.org/cheatsheets/Third_Party_Javascript_Management_Cheat_Sheet.html"));
        assertTrue(config.isSafeUrl("https://en.wikipedia.org/wiki/Cryptography"));
        assertTrue(config.isSafeUrl("https://nvd.nist.gov/vuln/detail/CVE-2024-0001"));
        assertTrue(config.isSafeUrl("https://cwe.mitre.org/data/definitions/79.html"));
        assertTrue(config.isSafeUrl("https://developer.android.com/privacy-and-security/risks/unsafe-webview"));
    }

    @Test
    void testBlocksDomainSuffixBypass() {
        assertFalse(config.isSafeUrl("https://evilowasp.org/payload"));
        assertFalse(config.isSafeUrl("https://notwikipedia.org/test"));
        assertFalse(config.isSafeUrl("https://fakenist.gov/vuln"));
    }

    @Test
    void testBlocksLocalhostPrivateIpsAndNonHttpSchemes() {
        assertFalse(config.isSafeUrl("http://127.0.0.1:8080/admin"));
        assertFalse(config.isSafeUrl("http://localhost:8181/v1/data"));
        assertFalse(config.isSafeUrl("http://169.254.169.254/latest/meta-data/"));
        assertFalse(config.isSafeUrl("file:///etc/passwd"));
    }

    @Test
    void testExtractKeywordsStripsStopWords() {
        List<String> keywords = config.extractKeywords("Security of 3rd party libraries and Webviews");
        assertEquals(List.of("3rd", "party", "libraries", "webviews"), keywords);
    }

    @Test
    void testExtractMainContentStripsNavigationChrome() {
        String html = "<html><body>"
                + "<header><nav>Skip to main content Home About Donate Sign In</nav></header>"
                + "<main><p>" + "WebView JavaScript bridge hardening prevents arbitrary code execution when untrusted content is loaded inside mobile hybrid applications. ".repeat(3) + "</p></main>"
                + "<footer>Copyright 2026</footer>"
                + "</body></html>";
        Document doc = Jsoup.parse(html);
        String extracted = config.extractMainContent(doc);
        assertTrue(extracted.contains("WebView JavaScript bridge hardening"));
        assertFalse(extracted.contains("Skip to main content"));
        assertFalse(extracted.contains("Copyright 2026"));
    }
}
