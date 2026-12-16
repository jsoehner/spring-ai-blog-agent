package com.example.demo.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class WebCrawlerConfig {

    private static final int MAX_CONTENT_LENGTH = 4500;
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final String USER_AGENT = "Mozilla/5.0 Spring AI Security Research Agent";

    private static final Set<String> STOP_WORDS = Set.of(
        "a", "an", "and", "are", "as", "at", "be", "by", "for", "from", "how",
        "in", "into", "is", "it", "of", "on", "or", "that", "the", "their",
        "this", "to", "vs", "why", "with", "your", "about", "best", "practices",
        "security", "importance", "recent", "threats", "risks", "using"
    );

    private static final Pattern SITEMAP_LOC_PATTERN = Pattern.compile("<loc>([^<]+)</loc>");

    private final ObjectMapper objectMapper = new ObjectMapper();
    private volatile List<String> cachedOwaspCheatSheetUrls = null;

    static {
        // Mitigate DNS Rebinding attacks by forcing JVM to cache DNS resolutions for at least 30 seconds
        try {
            java.security.Security.setProperty("networkaddress.cache.ttl", "30");
        } catch (Exception e) {
            System.err.println("Warning: Failed to set networkaddress.cache.ttl: " + e.getMessage());
        }
    }

    @Value("${webcrawler.default.urls:https://thehackernews.com/,https://www.bleepingcomputer.com/,https://www.schneier.com/,https://krebsonsecurity.com/,https://haveibeenpwned.com/,https://www.identitytheft.gov/,https://www.virustotal.com/,https://owasp.org/,https://www.cisa.gov/,https://staysafeonline.org/}")
    private List<String> defaultUrls;

    private final List<String> ALLOWED_DOMAINS = Arrays.asList(
        "thehackernews.com", "bleepingcomputer.com", "schneier.com",
        "krebsonsecurity.com", "haveibeenpwned.com", "identitytheft.gov",
        "virustotal.com", "owasp.org", "cisa.gov", "staysafeonline.org",
        "wikipedia.org",
        "nist.gov", "mitre.org", "github.com", "raw.githubusercontent.com",
        "developer.android.com", "developer.apple.com", "developer.mozilla.org",
        "portswigger.net", "snyk.io", "sans.org", "cisecurity.org",
        "cloudsecurityalliance.org", "security.googleblog.com",
        "msrc.microsoft.com", "arxiv.org", "ietf.org", "rfc-editor.org"
    );

    private final List<String> DENY_LIST = Arrays.asList(
        "127.0.0.1", "localhost", "0.0.0.0", "169.254.169.254", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16"
    );

    @Tool(description = "Returns a curated list of default websites for researching topics when web search fails.")
    public List<String> getDefaultSearchSites() {
        System.out.println("Researcher Agent retrieving default search sites list...");
        return defaultUrls;
    }

    @Tool(description = "Searches authoritative security documentation (OWASP Cheat Sheet Series, Wikipedia, and allowlisted security sources via Hacker News) for a concise query (2-5 keywords work best) and returns topic-specific URLs to crawl.")
    public List<String> searchWeb(String query) {
        System.out.println("Researcher Agent searching security sources for: " + query);
        Set<String> urls = new LinkedHashSet<>();

        // 1. Search OWASP Cheat Sheet Series sitemap for matching technical guides
        urls.addAll(searchOwaspCheatSheets(query, 4));

        // 2. Search Wikipedia API (with automatic keyword fallback for multi-concept queries)
        urls.addAll(searchWikipediaWithFallback(query, 4));

        // 3. Search Hacker News Algolia API filtered to allowlisted authoritative security domains
        urls.addAll(searchHackerNewsAllowlisted(query, 4));

        if (urls.isEmpty()) {
            System.out.println("All searches returned no URLs, falling back to default search sites.");
            return defaultUrls != null ? defaultUrls : Collections.emptyList();
        }
        System.out.println("Researcher Agent found " + urls.size() + " topic-specific URLs for query: " + query);
        return new ArrayList<>(urls);
    }

    @Tool(description = "Queries the NIST National Vulnerability Database (NVD) CVE API v2.0 for recent, real-world CVEs matching a technology or security keyword (e.g., 'WebView', 'npm supply chain', 'Android'). Returns CVE IDs, CVSS scores, CWEs, descriptions, and NVD source URLs.")
    public String searchSecurityAdvisories(String keyword) {
        System.out.println("Researcher Agent querying NIST NVD CVE API for: " + keyword);
        if (keyword == null || keyword.isBlank()) {
            return "No keyword provided for NVD CVE search.";
        }
        try {
            String encoded = URLEncoder.encode(keyword.trim(), StandardCharsets.UTF_8);
            String baseUrl = "https://services.nvd.nist.gov/rest/json/cves/2.0?keywordSearch=" + encoded + "&noRejected&resultsPerPage=5";

            JsonNode root = fetchJson(baseUrl);
            int totalResults = root.path("totalResults").asInt(0);
            if (totalResults == 0) {
                return "No NVD CVEs found for keyword: " + keyword;
            }

            // Fetch the most recent slice if more than 5 CVEs exist
            if (totalResults > 5) {
                int startIndex = Math.max(0, totalResults - 5);
                root = fetchJson(baseUrl + "&startIndex=" + startIndex);
            }

            JsonNode vulns = root.path("vulnerabilities");
            StringBuilder sb = new StringBuilder();
            sb.append("NVD CVE Results for '").append(keyword).append("' (showing latest of ").append(totalResults).append(" total):\n");

            for (JsonNode item : vulns) {
                JsonNode cve = item.path("cve");
                String id = cve.path("id").asText("UNKNOWN");
                String published = cve.path("published").asText("");
                if (published.length() >= 10) {
                    published = published.substring(0, 10);
                }

                String description = "";
                for (JsonNode desc : cve.path("descriptions")) {
                    if ("en".equalsIgnoreCase(desc.path("lang").asText())) {
                        description = desc.path("value").asText("");
                        break;
                    }
                }
                if (description.length() > 350) {
                    description = description.substring(0, 350) + "...";
                }

                String cvssSummary = extractCvssSummary(cve.path("metrics"));
                String cweSummary = extractCweSummary(cve.path("weaknesses"));

                sb.append("- ").append(id);
                if (!published.isEmpty()) {
                    sb.append(" (Published: ").append(published).append(")");
                }
                if (!cvssSummary.isEmpty()) {
                    sb.append(" [").append(cvssSummary).append("]");
                }
                if (!cweSummary.isEmpty()) {
                    sb.append(" [").append(cweSummary).append("]");
                }
                sb.append(": ").append(description)
                  .append(" (Source: https://nvd.nist.gov/vuln/detail/").append(id).append(")\n");
            }
            return sb.toString();
        } catch (Exception e) {
            System.out.println("Researcher Agent NVD CVE lookup failed for '" + keyword + "': " + e.getMessage());
            return "NVD CVE lookup failed for '" + keyword + "': " + e.getMessage();
        }
    }

    List<String> extractKeywords(String query) {
        if (query == null || query.isBlank()) {
            return Collections.emptyList();
        }
        String[] tokens = query.toLowerCase(Locale.ROOT).split("[^a-z0-9]+");
        Set<String> keywords = new LinkedHashSet<>();
        for (String token : tokens) {
            if (token.length() >= 3 && !STOP_WORDS.contains(token)) {
                keywords.add(token);
            }
        }
        return new ArrayList<>(keywords);
    }

    private List<String> searchOwaspCheatSheets(String query, int limit) {
        List<String> keywords = extractKeywords(query);
        if (keywords.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> allCheatSheets = getOwaspCheatSheetUrls();
        if (allCheatSheets.isEmpty()) {
            return Collections.emptyList();
        }

        record ScoredUrl(String url, int score) {}
        List<ScoredUrl> matches = new ArrayList<>();
        for (String url : allCheatSheets) {
            if (!url.contains("/cheatsheets/")) {
                continue;
            }
            String slug = url.substring(url.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
            int score = 0;
            for (String kw : keywords) {
                if (slug.contains(kw)) {
                    score += 2;
                } else if (kw.endsWith("s") && kw.length() > 4 && slug.contains(kw.substring(0, kw.length() - 1))) {
                    score += 1;
                }
            }
            if (score > 0) {
                matches.add(new ScoredUrl(url, score));
            }
        }
        matches.sort(Comparator.comparingInt(ScoredUrl::score).reversed());
        List<String> results = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, matches.size()); i++) {
            results.add(matches.get(i).url());
        }
        return results;
    }

    private List<String> getOwaspCheatSheetUrls() {
        if (cachedOwaspCheatSheetUrls != null) {
            return cachedOwaspCheatSheetUrls;
        }
        try {
            String xml = Jsoup.connect("https://cheatsheetseries.owasp.org/sitemap.xml")
                    .ignoreContentType(true)
                    .userAgent(USER_AGENT)
                    .timeout(CONNECT_TIMEOUT_MS)
                    .execute()
                    .body();
            List<String> urls = new ArrayList<>();
            Matcher m = SITEMAP_LOC_PATTERN.matcher(xml);
            while (m.find()) {
                urls.add(m.group(1).trim());
            }
            cachedOwaspCheatSheetUrls = urls;
            return urls;
        } catch (Exception e) {
            System.out.println("Researcher Agent failed to load OWASP Cheat Sheet sitemap: " + e.getMessage());
            return Collections.emptyList();
        }
    }

    private List<String> searchWikipediaWithFallback(String query, int limit) {
        Set<String> urls = new LinkedHashSet<>(queryWikipedia(query, limit));
        if (urls.isEmpty()) {
            List<String> keywords = extractKeywords(query);
            for (String kw : keywords) {
                if (urls.size() >= limit) {
                    break;
                }
                urls.addAll(queryWikipedia(kw, 2));
            }
        }
        return new ArrayList<>(urls).subList(0, Math.min(limit, urls.size()));
    }

    private List<String> queryWikipedia(String query, int limit) {
        List<String> urls = new ArrayList<>();
        try {
            String url = "https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=" +
                         URLEncoder.encode(query, StandardCharsets.UTF_8) + "&srlimit=" + limit + "&utf8=&format=json";
            JsonNode rootNode = fetchJson(url);
            JsonNode searchResults = rootNode.path("query").path("search");
            for (JsonNode node : searchResults) {
                String title = node.path("title").asText().replace(" ", "_");
                if (!title.isEmpty()) {
                    urls.add("https://en.wikipedia.org/wiki/" + URLEncoder.encode(title, StandardCharsets.UTF_8));
                }
            }
        } catch (Exception e) {
            System.out.println("Researcher Agent Wikipedia search failed for '" + query + "': " + e.getMessage());
        }
        return urls;
    }

    private List<String> searchHackerNewsAllowlisted(String query, int limit) {
        List<String> urls = new ArrayList<>();
        try {
            String url = "https://hn.algolia.com/api/v1/search?query=" +
                         URLEncoder.encode(query, StandardCharsets.UTF_8) + "&tags=story&hitsPerPage=15";
            JsonNode root = fetchJson(url);
            for (JsonNode hit : root.path("hits")) {
                String storyUrl = hit.path("url").asText("");
                if (!storyUrl.isEmpty() && isSafeUrl(storyUrl)) {
                    urls.add(storyUrl);
                    if (urls.size() >= limit) {
                        break;
                    }
                }
            }
        } catch (Exception e) {
            System.out.println("Researcher Agent HN Algolia search failed for '" + query + "': " + e.getMessage());
        }
        return urls;
    }

    private JsonNode fetchJson(String url) throws Exception {
        String body = Jsoup.connect(url)
                .ignoreContentType(true)
                .userAgent(USER_AGENT)
                .timeout(CONNECT_TIMEOUT_MS)
                .execute()
                .body();
        return objectMapper.readTree(body);
    }

    private String extractCvssSummary(JsonNode metrics) {
        for (String key : List.of("cvssMetricV31", "cvssMetricV30", "cvssMetricV2")) {
            JsonNode arr = metrics.path(key);
            if (arr.isArray() && !arr.isEmpty()) {
                JsonNode data = arr.get(0).path("cvssData");
                String score = data.path("baseScore").asText("");
                String severity = data.path("baseSeverity").asText(arr.get(0).path("baseSeverity").asText(""));
                if (!score.isEmpty()) {
                    return "CVSS " + score + (severity.isEmpty() ? "" : " " + severity);
                }
            }
        }
        return "";
    }

    private String extractCweSummary(JsonNode weaknesses) {
        Set<String> cwes = new LinkedHashSet<>();
        for (JsonNode w : weaknesses) {
            for (JsonNode d : w.path("description")) {
                String val = d.path("value").asText("");
                if (val.startsWith("CWE-")) {
                    cwes.add(val);
                }
            }
        }
        return String.join(", ", cwes);
    }

    boolean isSafeUrl(String urlString) {
        try {
            java.net.URI uri = new java.net.URI(urlString);
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return false;
            }
            String host = uri.getHost();
            if (host == null || host.isEmpty()) {
                return false;
            }
            String normalizedHost = host.toLowerCase(Locale.ROOT);
            
            // Check against deny list (IP ranges and hostnames)
            for (String denied : DENY_LIST) {
                if (normalizedHost.equals(denied) || normalizedHost.contains(denied)) {
                    return false;
                }
            }
            
            // Check against allowlist using exact domain or subdomain boundary match
            boolean isAllowed = ALLOWED_DOMAINS.stream().anyMatch(
                    domain -> normalizedHost.equals(domain) || normalizedHost.endsWith("." + domain));
            if (!isAllowed) {
                System.out.println("URL " + host + " is not in the allowlist.");
                return false;
            }
            
            java.net.InetAddress[] addresses = java.net.InetAddress.getAllByName(host);
            for (java.net.InetAddress addr : addresses) {
                if (addr.isLoopbackAddress() || 
                    addr.isAnyLocalAddress() ||
                    addr.isLinkLocalAddress() || 
                    addr.isSiteLocalAddress() || 
                    addr.isMulticastAddress() ||
                    addr.getHostAddress().equals("0.0.0.0")) {
                    return false;
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    String extractMainContent(Document doc) {
        Document clone = doc.clone();
        clone.select("script, style, nav, header, footer, aside, noscript, .mw-jump-link, .navbox, .reflist").remove();
        Element primary = clone.selectFirst("#mw-content-text, main, article, [role=main]");
        String text = (primary != null) ? primary.text() : "";
        if (text.length() < 200 && clone.body() != null) {
            text = clone.body().text();
        }
        return text;
    }

    @Tool(description = "Crawls a list of websites and extracts their main article text content. Use this to read the contents of URLs you decide are relevant.")
    public String crawl(List<String> urls) {
        System.out.println("Researcher Agent starting to crawl " + urls.size() + " URLs...");
        StringBuilder allContent = new StringBuilder();
        for (String url : urls) {
            try {
                String formattedUrl = url;
                if (!formattedUrl.startsWith("http://") && !formattedUrl.startsWith("https://")) {
                    formattedUrl = "https://" + formattedUrl;
                }
                if (!isSafeUrl(formattedUrl)) {
                    System.out.println("Skipping unsafe URL (potential SSRF): " + formattedUrl);
                    allContent.append("Failed to crawl ").append(url).append(": Access denied for local or non-public address.\n\n");
                    continue;
                }
                System.out.println("Researcher Agent crawling: " + formattedUrl);
                Document doc = Jsoup.connect(formattedUrl)
                        .userAgent(USER_AGENT)
                        .followRedirects(false)
                        .timeout(CONNECT_TIMEOUT_MS)
                        .get();
                // Extract main article text, stripping navigation chrome
                String text = extractMainContent(doc);
                String title = doc.title();
                
                System.out.println("Researcher Agent extracted title: " + title);
                System.out.println("Researcher Agent text snippet: " + text.substring(0, Math.min(text.length(), 100)).replace('\n', ' ') + "...");
                
                // Limit the text to avoid context overflow for the LLM
                if (text.length() > MAX_CONTENT_LENGTH) {
                    text = text.substring(0, MAX_CONTENT_LENGTH) + "... (truncated)";
                }
                allContent.append("Content from ").append(url).append(" (").append(title).append("):\n").append(text).append("\n\n");
            } catch (Exception e) {
                System.out.println("Researcher Agent failed to crawl: " + url + " - " + e.getMessage());
                allContent.append("Failed to crawl ").append(url).append(": ").append(e.getMessage()).append("\n\n");
            }
        }
        return allContent.toString();
    }
}
