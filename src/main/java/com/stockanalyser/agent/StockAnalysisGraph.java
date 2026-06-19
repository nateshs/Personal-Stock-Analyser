package com.stockanalyser.agent;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.Model;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stockanalyser.dto.QuantSignalsDto;
import com.stockanalyser.service.AnalysisProgressService;
import com.stockanalyser.service.NewsService;
import com.stockanalyser.service.QuantitativeSignalService;
import com.stockanalyser.service.SentimentService;
import com.stockanalyser.service.YahooFinanceService;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.NodeAction;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.*;

import static org.bsc.langgraph4j.StateGraph.END;
import static org.bsc.langgraph4j.StateGraph.START;
import static org.bsc.langgraph4j.action.AsyncNodeAction.node_async;

/**
 * LangGraph4j agent graph — hybrid ML + LLM design.
 *
 * Node pipeline:
 *   fetchStockData  — Yahoo Finance price, fundamentals, earnings
 *   fetchNews       — Google News RSS headlines
 *   computeSignals  — Pure-math quant signals (MA, RSI, momentum) +
 *                     FinBERT text classifier for news sentiment (NOT an LLM —
 *                     encoder-only BERT, outputs pos/neg/neutral label per headline)
 *   analyzeWithClaude — Claude LLM synthesizes pre-computed scores into explanation
 *
 * Claude's job is to EXPLAIN and NARRATE the signals — not to derive them.
 * All BUY/SELL/HOLD logic is anchored in the quantitative composite score.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class StockAnalysisGraph {

    private final YahooFinanceService yahooFinanceService;
    private final NewsService newsService;
    private final QuantitativeSignalService quantService;
    private final SentimentService sentimentService;
    private final AnalysisProgressService progressService;
    private final ObjectMapper objectMapper;

    @Value("${anthropic.api-key:}")
    private String anthropicApiKey;

    @Value("${anthropic.model:claude-sonnet-4-6}")
    private String anthropicModel;

    private AnthropicClient anthropicClient;
    private CompiledGraph<StockAnalysisState> compiledGraph;

    @PostConstruct
    public void init() throws Exception {
        String key = (anthropicApiKey != null && !anthropicApiKey.isBlank())
                ? anthropicApiKey
                : System.getenv("ANTHROPIC_API_KEY");

        if (key == null || key.isBlank()) {
            log.error("ANTHROPIC_API_KEY is not set! Analysis node will return placeholder text.");
        } else {
            anthropicClient = AnthropicOkHttpClient.builder().apiKey(key).build();
        }

        compiledGraph = buildGraph();
        log.info("StockAnalysisGraph compiled — 4 nodes: fetchStockData → fetchNews → computeSignals → analyzeWithClaude");
    }

    // ── Public API ────────────────────────────────────────────────────────────

    public Map<String, Object> run(String ticker) throws Exception {
        return compiledGraph.invoke(Map.of("ticker", ticker.toUpperCase()))
                .map(state -> state.data())
                .orElse(new HashMap<>());
    }

    // ── Graph definition ──────────────────────────────────────────────────────

    private CompiledGraph<StockAnalysisState> buildGraph() throws Exception {
        return new StateGraph<>(StockAnalysisState.SCHEMA, StockAnalysisState::new)
                .addNode("fetchStockData",   node_async(fetchStockDataNode()))
                .addNode("fetchNews",         node_async(fetchNewsNode()))
                .addNode("computeSignals",    node_async(computeSignalsNode()))
                .addNode("analyzeWithClaude", node_async(analyzeWithClaudeNode()))
                .addEdge(START,              "fetchStockData")
                .addEdge("fetchStockData",   "fetchNews")
                .addEdge("fetchNews",        "computeSignals")
                .addEdge("computeSignals",   "analyzeWithClaude")
                .addEdge("analyzeWithClaude", END)
                .compile();
    }

    // ── Node 1: Yahoo Finance ─────────────────────────────────────────────────

    private NodeAction<StockAnalysisState> fetchStockDataNode() {
        return state -> {
            String ticker = state.ticker();
            progressService.update(ticker, 1, "Fetching market data");
            log.info("[{}] Node 1/4 — Fetching Yahoo Finance data", ticker);
            Map<String, Object> updates = new HashMap<>();
            try {
                Map<String, Object> data = yahooFinanceService.fetchAll(ticker);
                updates.putAll(data);
                // Historical prices for quant signal computation
                double[] closes = yahooFinanceService.fetchHistoricalClosingPrices(ticker);
                updates.put("historicalCloses", closes);
                log.info("[{}] Price: ${} | {} daily closes fetched",
                        ticker, data.get("price"), closes.length);
            } catch (Exception e) {
                log.error("[{}] Yahoo Finance error: {}", ticker, e.getMessage());
                updates.put("error", "Yahoo Finance error: " + e.getMessage());
            }
            return updates;
        };
    }

    // ── Node 2: News ──────────────────────────────────────────────────────────

    private NodeAction<StockAnalysisState> fetchNewsNode() {
        return state -> {
            String ticker = state.ticker();
            progressService.update(ticker, 2, "Fetching news headlines");
            log.info("[{}] Node 2/4 — Fetching Google News headlines", ticker);
            Map<String, Object> updates = new HashMap<>();
            try {
                List<String> headlines = newsService.fetchHeadlines(ticker);
                updates.put("newsHeadlines", headlines);
                log.info("[{}] {} headlines fetched", ticker, headlines.size());
            } catch (Exception e) {
                log.error("[{}] News fetch error: {}", ticker, e.getMessage());
                updates.put("newsHeadlines", List.of());
            }
            return updates;
        };
    }

    // ── Node 3: Quantitative signals ──────────────────────────────────────────

    @SuppressWarnings("unchecked")
    private NodeAction<StockAnalysisState> computeSignalsNode() {
        return state -> {
            String ticker = state.ticker();
            progressService.update(ticker, 3, "Computing quant signals");
            log.info("[{}] Node 3/4 — Computing quantitative signals", ticker);
            Map<String, Object> updates = new HashMap<>();
            try {
                Map<String, Object> data = state.data();
                double[] closes = (double[]) data.getOrDefault("historicalCloses", new double[0]);
                List<String> headlines = state.newsHeadlines();

                // Parse earnings history JSON
                List<Map<String, Object>> earningsHistory = List.of();
                String earningsJson = (String) data.get("earningsHistory");
                if (earningsJson != null && !earningsJson.isBlank()) {
                    earningsHistory = objectMapper.readValue(earningsJson,
                            objectMapper.getTypeFactory().constructCollectionType(List.class, Map.class));
                }

                // FinBERT (or keyword fallback) sentiment
                SentimentService.SentimentResult sentiment = sentimentService.score(headlines);

                // Compute all quant signals
                QuantSignalsDto signals = quantService.compute(
                        closes, data, earningsHistory,
                        sentiment.compositeScore,
                        sentiment.positiveCount,
                        sentiment.negativeCount,
                        sentiment.neutralCount,
                        sentiment.fromModel);

                updates.put("quantSignals", signals);
                // Persist key fields for the analysis record
                updates.put("sentimentScore", sentiment.compositeScore);
                updates.put("sentimentFromModel", sentiment.fromModel);

            } catch (Exception e) {
                log.error("[{}] Quant signal computation error: {}", ticker, e.getMessage(), e);
                updates.put("error", "Quant signal error: " + e.getMessage());
            }
            return updates;
        };
    }

    // ── Node 4: Claude synthesis ──────────────────────────────────────────────

    private NodeAction<StockAnalysisState> analyzeWithClaudeNode() {
        return state -> {
            String ticker = state.ticker();
            Map<String, Object> updates = new HashMap<>();

            // Fail fast: if market data never arrived, don't burn a ~40s Claude call
            // on an empty scorecard — AnalysisService marks the run FAILED.
            if (state.data().get("price") == null) {
                log.warn("[{}] Skipping Claude synthesis — no market data (Yahoo fetch failed)", ticker);
                return updates;
            }

            progressService.update(ticker, 4, "AI synthesis (Claude)");
            log.info("[{}] Node 4/4 — Claude synthesis", ticker);

            QuantSignalsDto signals = (QuantSignalsDto) state.data().get("quantSignals");
            if (signals == null) {
                updates.put("recommendation", "HOLD");
                updates.put("riskLevel", "UNKNOWN");
                updates.put("analysisText", "Quantitative signals unavailable.");
                return updates;
            }

            // Derive recommendation from composite score — Claude cannot override this
            String recommendation = toRecommendation(signals.getCompositeScore());
            String riskLevel      = toRiskLevel(signals, state.data());
            updates.put("recommendation", recommendation);
            updates.put("riskLevel", riskLevel);

            if (anthropicClient == null) {
                updates.put("analysisText", buildFallbackAnalysis(ticker, signals, recommendation));
                updates.put("optionStrategies", "Configure ANTHROPIC_API_KEY for options analysis.");
                return updates;
            }

            try {
                String prompt = buildClaudePrompt(ticker, state.data(), signals, recommendation, riskLevel);
                Message response = anthropicClient.messages().create(
                        MessageCreateParams.builder()
                                .model(Model.of(anthropicModel))
                                .maxTokens(2048L)
                                .addUserMessage(prompt)
                                .build());

                String raw = response.content().stream()
                        .filter(b -> b.isText())
                        .map(b -> b.asText().text())
                        .findFirst().orElse("");

                updates.put("analysisText",     extractJsonString(raw, "analysisText"));
                updates.put("optionStrategies", extractJsonString(raw, "optionStrategies"));
                updates.put("keyRisks",         extractJsonString(raw, "keyRisks"));

            } catch (Exception e) {
                log.error("[{}] Claude error: {}", ticker, e.getMessage());
                updates.put("analysisText", buildFallbackAnalysis(ticker, signals, recommendation));
                updates.put("optionStrategies", "Options analysis unavailable: " + e.getMessage());
            }
            return updates;
        };
    }

    // ── Claude prompt ─────────────────────────────────────────────────────────

    private String buildClaudePrompt(String ticker, Map<String, Object> data,
                                     QuantSignalsDto q, String recommendation, String riskLevel) {
        String headlines = formatHeadlines(
                (List<String>) data.getOrDefault("newsHeadlines", List.of()));

        return """
You are a senior equity analyst. The quantitative models have already scored %s.
Your job is to EXPLAIN the signals in plain English, identify what the numbers mean,
and propose specific option strategies. Do NOT override the quantitative recommendation.

═══════════════════════════════════════════════════════════
QUANTITATIVE SCORECARD  (computed by models, not by you)
═══════════════════════════════════════════════════════════

Company  : %s (%s)
Price    : $%s   Change: %s%%
Risk     : %s

┌─ COMPOSITE SIGNAL: %s / 100  →  %s ─────────────────────┐
│  Technical score   : %+d / 100                           │
│  Earnings score    : %+d / 100                           │
│  Fundamental score : %+d / 100                           │
│  Sentiment score   : %+d / 100 (%s)                      │
└──────────────────────────────────────────────────────────┘

TECHNICAL DETAILS
  MA50             : $%s   MA200: $%s
  Golden/Death Cross: %s
  Price vs MA50    : %s%%
  RSI(14)          : %s  %s
  Momentum 1M/3M/6M: %s%% / %s%% / %s%%
  Realized Vol (3M): %s%% annualized
  52W Range Pos    : %s%%  (0%%=52W low, 100%%=52W high)

EARNINGS QUALITY
  Beat Rate (last 4Q): %s (%s/4 quarters beat estimate)
  Avg EPS Surprise  : %s%%
  EPS Trend         : %s

FUNDAMENTALS
  P/E Ratio        : %s
  EPS (TTM)        : $%s
  Revenue Growth   : %s%%
  Profit Margin    : %s%%
  Beta             : %s
  Market Cap       : $%s

RECENT NEWS (%s)
%s

═══════════════════════════════════════════════════════════
YOUR TASK
═══════════════════════════════════════════════════════════
Respond ONLY in this exact JSON (no markdown fences, no extra keys):

{
  "analysisText": "3 paragraphs: (1) What the technical picture tells us and WHY. (2) What the earnings/fundamental picture tells us and WHY. (3) What the news sentiment adds and the overall narrative. Be specific — cite actual numbers from the scorecard.",
  "optionStrategies": "Given the composite score of %d and realized vol of %s%%, suggest 1-2 specific option strategies with rationale. Include: strategy name, direction, example strikes relative to current price, expiry horizon, and when to exit. If HOLD or high uncertainty, suggest neutral strategies (iron condor, covered call). Reference IV/vol where relevant.",
  "keyRisks": "2-3 specific risks that could invalidate the %s signal. Be precise."
}
""".formatted(
                ticker,
                str(data,"companyName"), ticker,
                fmt(data,"price"), fmt(data,"priceChangePct"),
                riskLevel,
                q.getCompositeScore(), recommendation,
                q.getTechnicalScore(),
                q.getEarningsScore(),
                q.getFundamentalScore(),
                q.getSentimentScore(), q.isSentimentFromModel() ? "FinBERT" : "keyword fallback",
                fmt2(q.getMa50()), fmt2(q.getMa200()),
                q.getGoldenCross() != null ? (q.getGoldenCross() ? "✅ GOLDEN CROSS" : "⚠️ DEATH CROSS") : "N/A",
                fmt2(q.getPriceVsMa50Pct()),
                fmt2(q.getRsi14()), rsiLabel(q.getRsi14()),
                fmt2(q.getMomentum1m()), fmt2(q.getMomentum3m()), fmt2(q.getMomentum6m()),
                fmt2(q.getRealizedVolPct()),
                fmt2(q.getWeekRangePositionPct()),
                beatRatePct(q.getEarningsBeatRate()), beatCount(q.getEarningsBeatRate()),
                fmt2(q.getAvgEpsSurprisePct()),
                q.getEpsTrending() == null ? "N/A" : (q.getEpsTrending() ? "📈 Growing" : "📉 Declining"),
                fmt(data,"peRatio"), fmt(data,"eps"),
                fmtPct(data,"revenueGrowth"), fmtPct(data,"profitMargin"),
                fmt(data,"beta"), fmt(data,"marketCap"),
                q.isSentimentFromModel() ? "FinBERT scored" : "keyword scored",
                headlines,
                q.getCompositeScore(), fmt2(q.getRealizedVolPct()),
                recommendation
        );
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private String toRecommendation(int compositeScore) {
        // Anchored to quant score — Claude cannot change this
        if (compositeScore >= 50)  return "STRONG_BUY";
        if (compositeScore >= 20)  return "BUY";
        if (compositeScore >= -20) return "HOLD";
        if (compositeScore >= -50) return "SELL";
        return "STRONG_SELL";
    }

    private String toRiskLevel(QuantSignalsDto q, Map<String, Object> data) {
        double vol = q.getRealizedVolPct() != null ? q.getRealizedVolPct() : 25.0;
        double beta = data.get("beta") instanceof Number b ? b.doubleValue() : 1.0;
        if (vol > 40 || beta > 1.5) return "HIGH";
        if (vol > 20 || beta > 1.0) return "MEDIUM";
        return "LOW";
    }

    private String buildFallbackAnalysis(String ticker, QuantSignalsDto q, String recommendation) {
        return String.format(
                "%s quantitative composite score: %d/100 → %s\n" +
                "Technical: %d | Earnings: %d | Fundamental: %d | Sentiment: %d\n" +
                "(Configure ANTHROPIC_API_KEY for full narrative analysis.)",
                ticker, q.getCompositeScore(), recommendation,
                q.getTechnicalScore(), q.getEarningsScore(),
                q.getFundamentalScore(), q.getSentimentScore());
    }

    private String rsiLabel(Double rsi) {
        if (rsi == null) return "";
        if (rsi < 30) return "(OVERSOLD)";
        if (rsi > 70) return "(OVERBOUGHT)";
        return "";
    }

    private String beatRatePct(Double r) { return r == null ? "N/A" : Math.round(r * 100) + "%"; }
    private String beatCount(Double r)    { return r == null ? "?" : String.valueOf(Math.round(r * 4)); }

    private String formatHeadlines(List<String> headlines) {
        if (headlines.isEmpty()) return "  (no headlines)";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < headlines.size(); i++)
            sb.append("  ").append(i + 1).append(". ").append(headlines.get(i)).append("\n");
        return sb.toString();
    }

    private String str(Map<String, Object> d, String k) {
        Object v = d.get(k); return v != null ? v.toString() : "N/A";
    }

    private String fmt(Map<String, Object> d, String k) {
        Object v = d.get(k);
        if (v instanceof Number n) return String.format("%.2f", n.doubleValue());
        return v != null ? v.toString() : "N/A";
    }

    private String fmtPct(Map<String, Object> d, String k) {
        Object v = d.get(k);
        if (v instanceof Number n) return String.format("%.1f", n.doubleValue() * 100);
        return "N/A";
    }

    private String fmt2(Double v) { return v == null ? "N/A" : String.format("%.2f", v); }

    /** Extract a string value from flat JSON */
    private String extractJsonString(String json, String key) {
        try {
            String search = "\"" + key + "\"";
            int idx = json.indexOf(search);
            if (idx < 0) return "";
            int colon = json.indexOf(':', idx + search.length());
            if (colon < 0) return "";
            int start = json.indexOf('"', colon + 1);
            if (start < 0) return "";
            StringBuilder sb = new StringBuilder();
            for (int i = start + 1; i < json.length(); i++) {
                char c = json.charAt(i);
                if (c == '\\' && i + 1 < json.length()) {
                    char next = json.charAt(i + 1);
                    if (next == '"')  { sb.append('"'); i++; continue; }
                    if (next == 'n')  { sb.append('\n'); i++; continue; }
                    if (next == '\\') { sb.append('\\'); i++; continue; }
                }
                if (c == '"') break;
                sb.append(c);
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}
