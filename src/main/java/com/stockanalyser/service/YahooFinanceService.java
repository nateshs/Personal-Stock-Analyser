package com.stockanalyser.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Fetches stock price, fundamentals, and earnings from Yahoo Finance unofficial API.
 *
 * Yahoo gates these endpoints behind a session cookie + "crumb" token — without
 * them the API returns 401/429 and the app silently saw empty data. We perform the
 * handshake once (GET fc.yahoo.com for the cookie, then /v1/test/getcrumb), cache
 * the credentials, and refresh on a 401. No API key required.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class YahooFinanceService {

    private static final String BASE_URL = "https://query1.finance.yahoo.com";
    private static final String FALLBACK_URL = "https://query2.finance.yahoo.com";
    private static final String COOKIE_URL = "https://fc.yahoo.com/";
    private static final String CRUMB_URL = BASE_URL + "/v1/test/getcrumb";
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final AnalysisProgressService progressService;

    /** Cached Yahoo session credentials (guarded by this). */
    private volatile String cookie;
    private volatile String crumb;

    /**
     * Randomized gap between any two outgoing Yahoo requests, across all threads.
     * Run-All analyses fire in parallel (virtual threads); without spacing they
     * burst and trip Yahoo's 429 rate limiter. Each call waits a random duration
     * in [min, max] ms — jitter avoids a predictable cadence. Tune via application.yml.
     */
    @org.springframework.beans.factory.annotation.Value("${yahoo.min-request-interval-ms:1000}")
    private long minRequestIntervalMs;
    @org.springframework.beans.factory.annotation.Value("${yahoo.max-request-interval-ms:3000}")
    private long maxRequestIntervalMs;

    /** How many times to retry a rate-limited (429) request before giving up. */
    @org.springframework.beans.factory.annotation.Value("${yahoo.max-fetch-retries:8}")
    private int maxFetchRetries;
    /** Cap on the exponential backoff between retries. */
    private static final long MAX_BACKOFF_MS = 60_000;

    private final Object throttleLock = new Object();
    private long lastRequestMs = 0L;

    /**
     * Returns a map containing price, fundamentals, earnings, and upcoming events.
     * Keys: price, priceChange, priceChangePct, volume, marketCap,
     *        peRatio, eps, weekHigh52, weekLow52, beta, profitMargin,
     *        revenueGrowth, debtToEquity, companyName,
     *        earningsHistory (JSON string), nextEarningsDate
     */
    public Map<String, Object> fetchAll(String ticker) {
        Map<String, Object> result = new HashMap<>();
        String modules = "modules=price,defaultKeyStatistics,financialData,earningsHistory,calendarEvents";
        String path = "/v10/finance/quoteSummary/" + ticker + "?" + modules;

        String body = fetchJson(BASE_URL + path, ticker);
        if (body == null) body = fetchJson(FALLBACK_URL + path, ticker);   // try query2 mirror

        if (body != null) {
            parseQuoteSummary(body, result);
        } else {
            log.error("Yahoo Finance quoteSummary returned no data for {} (rate-limited or auth-gated)", ticker);
        }
        return result;
    }

    // ── Historical prices ─────────────────────────────────────────────────────

    /**
     * Returns up to 252 daily closing prices (1 year) for the given ticker,
     * ordered oldest → newest. Used by QuantitativeSignalService.
     */
    public double[] fetchHistoricalClosingPrices(String ticker) {
        String path = "/v8/finance/chart/" + ticker + "?range=1y&interval=1d&events=div,splits";

        String body = fetchJson(BASE_URL + path, ticker);
        if (body == null) body = fetchJson(FALLBACK_URL + path, ticker);

        if (body != null) return parseClosingPrices(body);
        log.error("[{}] Historical price fetch failed", ticker);
        return new double[0];
    }

    private double[] parseClosingPrices(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode closes = root.path("chart").path("result")
                    .get(0).path("indicators").path("quote").get(0).path("close");
            if (!closes.isArray()) return new double[0];

            // Filter out null entries (market holidays produce nulls)
            List<Double> prices = new ArrayList<>();
            for (JsonNode n : closes) {
                if (!n.isNull()) prices.add(n.asDouble());
            }
            return prices.stream().mapToDouble(Double::doubleValue).toArray();
        } catch (Exception e) {
            log.error("Failed to parse historical prices: {}", e.getMessage());
            return new double[0];
        }
    }

    // ── Parsing ──────────────────────────────────────────────────────────────

    private void parseQuoteSummary(String json, Map<String, Object> out) {
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode resultArr = root.path("quoteSummary").path("result");
            if (!resultArr.isArray() || resultArr.isEmpty()) return;

            JsonNode result = resultArr.get(0);

            // Price block
            JsonNode price = result.path("price");
            out.put("companyName", textOrNull(price, "shortName"));
            out.put("price", rawDouble(price, "regularMarketPrice"));
            out.put("priceChange", rawDouble(price, "regularMarketChange"));
            out.put("priceChangePct", rawDouble(price, "regularMarketChangePercent"));
            out.put("volume", rawLong(price, "regularMarketVolume"));
            out.put("marketCap", rawDouble(price, "marketCap"));

            // Key statistics
            JsonNode stats = result.path("defaultKeyStatistics");
            out.put("eps", rawDouble(stats, "trailingEps"));
            out.put("beta", rawDouble(stats, "beta"));
            out.put("weekHigh52", rawDouble(stats, "52WeekHigh"));
            out.put("weekLow52", rawDouble(stats, "52WeekLow"));

            // Financial data
            JsonNode fin = result.path("financialData");
            out.put("peRatio", rawDouble(fin, "currentRatio")); // fallback
            out.put("profitMargin", rawDouble(fin, "profitMargins"));
            out.put("revenueGrowth", rawDouble(fin, "revenueGrowth"));
            out.put("debtToEquity", rawDouble(fin, "debtToEquity"));
            // forwardPE is in financialData
            JsonNode forwardPE = fin.path("forwardPE");
            if (!forwardPE.isMissingNode()) out.put("peRatio", rawDouble(fin, "forwardPE"));
            // use trailing PE from stats if forward is not available
            JsonNode trailingPE = stats.path("trailingPE");
            if (out.get("peRatio") == null && !trailingPE.isMissingNode()) {
                out.put("peRatio", rawDouble(stats, "trailingPE"));
            }

            // Earnings history – last 4 quarters
            JsonNode historyArr = result.path("earningsHistory").path("history");
            List<Map<String, Object>> earnings = new ArrayList<>();
            if (historyArr.isArray()) {
                for (JsonNode q : historyArr) {
                    Map<String, Object> quarter = new LinkedHashMap<>();
                    quarter.put("period", textOrNull(q, "period"));
                    quarter.put("quarter", q.path("quarter").path("fmt").asText(""));
                    quarter.put("epsActual", rawDouble(q, "epsActual"));
                    quarter.put("epsEstimate", rawDouble(q, "epsEstimate"));
                    quarter.put("surprisePct", rawDouble(q, "surprisePercent"));
                    earnings.add(quarter);
                }
            }
            out.put("earningsHistory", objectMapper.writeValueAsString(earnings));

            // Calendar events – next earnings date
            JsonNode calendar = result.path("calendarEvents");
            JsonNode earningsDates = calendar.path("earnings").path("earningsDate");
            if (earningsDates.isArray() && !earningsDates.isEmpty()) {
                String fmt = earningsDates.get(0).path("fmt").asText("");
                out.put("nextEarningsDate", fmt.isBlank() ? null : fmt);
            }

        } catch (Exception e) {
            log.error("Error parsing Yahoo Finance response: {}", e.getMessage(), e);
        }
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    // ── Authenticated fetch (cookie + crumb) ───────────────────────────────────

    /**
     * GET a Yahoo JSON endpoint with the cached cookie + crumb appended.
     *
     * On 429 (rate limited) we DON'T give up — we back off with exponential delay
     * (capped) and keep retrying up to {@code maxFetchRetries}, because a transient
     * rate-limit clears with patience. 401 triggers a credential refresh. Only a
     * genuine error (e.g. 404 bad ticker) or exhausting all retries returns null.
     */
    private String fetchJson(String urlNoCrumb, String ticker) {
        long backoff = Math.max(5000, maxRequestIntervalMs * 2);
        int credRefreshes = 0;

        for (int attempt = 1; attempt <= maxFetchRetries; attempt++) {
            if (crumb == null || cookie == null) {
                if (!refreshCredentials()) {
                    // Handshake itself was rate-limited — wait and try again.
                    backoffWithProgress(ticker, attempt, backoff, "Yahoo busy");
                    backoff = Math.min(backoff * 2, MAX_BACKOFF_MS);
                    continue;
                }
            }
            String sep = urlNoCrumb.contains("?") ? "&" : "?";
            String url = urlNoCrumb + sep + "crumb=" + URLEncoder.encode(crumb, StandardCharsets.UTF_8);
            try {
                throttle();
                ResponseEntity<String> resp =
                        restTemplate.exchange(url, HttpMethod.GET, authedRequest(), String.class);
                if (resp.getStatusCode() == HttpStatus.OK && resp.getBody() != null) {
                    return resp.getBody();
                }
            } catch (HttpStatusCodeException e) {
                HttpStatusCode sc = e.getStatusCode();
                if (sc == HttpStatus.UNAUTHORIZED && credRefreshes++ < 3) {
                    log.warn("Yahoo 401 (stale crumb) — refreshing credentials and retrying");
                    crumb = null; cookie = null;     // refresh on next loop (cheap, no backoff)
                    continue;
                }
                if (sc == HttpStatus.TOO_MANY_REQUESTS || sc == HttpStatus.UNAUTHORIZED) {
                    crumb = null; cookie = null;     // re-handshake with a fresh session
                    backoffWithProgress(ticker, attempt, backoff, "Yahoo rate-limited");
                    backoff = Math.min(backoff * 2, MAX_BACKOFF_MS);
                    continue;
                }
                log.warn("Yahoo request failed ({}): {}", sc, e.getMessage());
                return null;                          // genuine error — don't spin
            } catch (Exception e) {
                log.warn("Yahoo request error (attempt {}/{}): {} — retrying",
                        attempt, maxFetchRetries, e.getMessage());
                backoffWithProgress(ticker, attempt, backoff, "Yahoo unreachable");
                backoff = Math.min(backoff * 2, MAX_BACKOFF_MS);
            }
        }
        log.error("Yahoo fetch gave up after {} attempts (still rate-limited): {}",
                maxFetchRetries, urlNoCrumb);
        return null;
    }

    /** Sleep through a backoff while surfacing a live "retrying in Ns" step to the UI. */
    private void backoffWithProgress(String ticker, int attempt, long backoffMs, String reason) {
        log.warn("{} for {} (attempt {}/{}) — backing off {}s",
                reason, ticker, attempt, maxFetchRetries, backoffMs / 1000);
        progressService.update(ticker, 1, String.format(
                "%s — retry %d/%d in %ds", reason, attempt, maxFetchRetries, backoffMs / 1000));
        sleepQuietly(backoffMs);
    }

    /** Perform the cookie → crumb handshake and cache both. Returns true on success. */
    private synchronized boolean refreshCredentials() {
        if (crumb != null && cookie != null) return true;   // another thread won the race
        try {
            // 1. Hit fc.yahoo.com to obtain a session cookie (it 404s but sets Set-Cookie).
            String freshCookie = null;
            try {
                throttle();
                ResponseEntity<String> r =
                        restTemplate.exchange(COOKIE_URL, HttpMethod.GET, baseRequest(), String.class);
                freshCookie = extractCookie(r.getHeaders());
            } catch (HttpStatusCodeException e) {
                freshCookie = extractCookie(e.getResponseHeaders());   // 404 still carries Set-Cookie
            }
            if (freshCookie == null || freshCookie.isBlank()) {
                log.error("Could not obtain Yahoo session cookie");
                return false;
            }
            this.cookie = freshCookie;

            // 2. Exchange the cookie for a crumb token.
            throttle();
            ResponseEntity<String> c =
                    restTemplate.exchange(CRUMB_URL, HttpMethod.GET, authedRequest(), String.class);
            String body = c.getBody();
            if (body == null || body.isBlank() || body.contains("{") || body.length() > 64) {
                log.error("Invalid Yahoo crumb response: {}", body);
                this.cookie = null;
                return false;
            }
            this.crumb = body.trim();
            log.info("Obtained Yahoo credentials (crumb acquired)");
            return true;
        } catch (Exception e) {
            log.error("Yahoo credential handshake failed: {}", e.getMessage());
            this.cookie = null; this.crumb = null;
            return false;
        }
    }

    /** Join all Set-Cookie values into a single Cookie header (name=value pairs only). */
    private String extractCookie(HttpHeaders headers) {
        if (headers == null) return null;
        List<String> setCookies = headers.get(HttpHeaders.SET_COOKIE);
        if (setCookies == null || setCookies.isEmpty()) return null;
        StringJoiner sj = new StringJoiner("; ");
        for (String sc : setCookies) {
            int semi = sc.indexOf(';');
            sj.add(semi >= 0 ? sc.substring(0, semi) : sc);
        }
        return sj.toString();
    }

    /** Browser-like headers without the cookie (used for the initial cookie fetch). */
    private HttpEntity<Void> baseRequest() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.USER_AGENT, UA);
        headers.set(HttpHeaders.ACCEPT, "application/json,text/plain,*/*");
        headers.set(HttpHeaders.ACCEPT_LANGUAGE, "en-US,en;q=0.9");
        return new HttpEntity<>(headers);
    }

    /** Browser-like headers plus the cached session cookie. */
    private HttpEntity<Void> authedRequest() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.USER_AGENT, UA);
        headers.set(HttpHeaders.ACCEPT, "application/json,text/plain,*/*");
        headers.set(HttpHeaders.ACCEPT_LANGUAGE, "en-US,en;q=0.9");
        if (cookie != null) headers.set(HttpHeaders.COOKIE, cookie);
        return new HttpEntity<>(headers);
    }

    private void sleepQuietly(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
    }

    /**
     * Block until a random gap (in [min, max] ms) has elapsed since the last Yahoo
     * request. Serializes the spacing across all threads so parallel Run-All
     * analyses don't burst into a 429, with jitter to avoid a fixed cadence.
     */
    private void throttle() {
        synchronized (throttleLock) {
            long hi = Math.max(minRequestIntervalMs, maxRequestIntervalMs);
            long targetGap = ThreadLocalRandom.current().nextLong(minRequestIntervalMs, hi + 1);
            long wait = targetGap - (System.currentTimeMillis() - lastRequestMs);
            if (wait > 0) sleepQuietly(wait);
            lastRequestMs = System.currentTimeMillis();
        }
    }

    private Double rawDouble(JsonNode parent, String field) {
        JsonNode node = parent.path(field).path("raw");
        return node.isNumber() ? node.asDouble() : null;
    }

    private Long rawLong(JsonNode parent, String field) {
        JsonNode node = parent.path(field).path("raw");
        return node.isNumber() ? node.asLong() : null;
    }

    private String textOrNull(JsonNode parent, String field) {
        JsonNode node = parent.path(field);
        return node.isTextual() ? node.asText() : null;
    }
}
