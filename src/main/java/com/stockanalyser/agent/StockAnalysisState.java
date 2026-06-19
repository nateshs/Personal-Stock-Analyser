package com.stockanalyser.agent;

import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Shared state flowing through every node in StockAnalysisGraph.
 *
 * Scalar fields use Channels.base((cur, next) -> next) — last-write-wins, no
 * default value (a null-returning default supplier breaks LangGraph4j's
 * initialDataFromSchema, which collects defaults via Collectors.toMap and
 * rejects null values). Absent keys are handled by the .orElse(...) accessors.
 * newsHeadlines uses Channels.appender — each news node appends to the list.
 */
public class StockAnalysisState extends AgentState {

    /** LangGraph4j schema – defines how state updates are merged */
    public static final Map<String, Channel<?>> SCHEMA = Map.ofEntries(
            // Scalar fields: last-write-wins
            Map.entry("ticker",           Channels.base((a, b) -> b)),
            Map.entry("companyName",      Channels.base((a, b) -> b)),
            Map.entry("price",            Channels.base((a, b) -> b)),
            Map.entry("priceChange",      Channels.base((a, b) -> b)),
            Map.entry("priceChangePct",   Channels.base((a, b) -> b)),
            Map.entry("volume",           Channels.base((a, b) -> b)),
            Map.entry("marketCap",        Channels.base((a, b) -> b)),
            Map.entry("peRatio",          Channels.base((a, b) -> b)),
            Map.entry("eps",              Channels.base((a, b) -> b)),
            Map.entry("weekHigh52",       Channels.base((a, b) -> b)),
            Map.entry("weekLow52",        Channels.base((a, b) -> b)),
            Map.entry("beta",             Channels.base((a, b) -> b)),
            Map.entry("profitMargin",     Channels.base((a, b) -> b)),
            Map.entry("revenueGrowth",    Channels.base((a, b) -> b)),
            Map.entry("debtToEquity",     Channels.base((a, b) -> b)),
            Map.entry("earningsHistory",  Channels.base((a, b) -> b)),
            Map.entry("nextEarningsDate", Channels.base((a, b) -> b)),
            Map.entry("recommendation",   Channels.base((a, b) -> b)),
            Map.entry("riskLevel",        Channels.base((a, b) -> b)),
            Map.entry("analysisText",     Channels.base((a, b) -> b)),
            Map.entry("optionStrategies", Channels.base((a, b) -> b)),
            Map.entry("error",              Channels.base((a, b) -> b)),
            Map.entry("keyRisks",          Channels.base((a, b) -> b)),
            Map.entry("sentimentScore",    Channels.base((a, b) -> b)),
            Map.entry("sentimentFromModel",Channels.base((a, b) -> b)),
            // quantSignals: holds the QuantSignalsDto object
            Map.entry("quantSignals",      Channels.base((a, b) -> b)),
            // historicalCloses: double[] — fetched in node 1, consumed in node 3, then dropped
            Map.entry("historicalCloses",  Channels.base((a, b) -> b)),
            // News headlines: appended by the news node (list channel)
            Map.entry("newsHeadlines",     Channels.appender(ArrayList::new))
    );

    public StockAnalysisState(Map<String, Object> initData) {
        super(initData);
    }

    // ── Typed accessors ───────────────────────────────────────────────────────

    public String ticker() {
        return this.<String>value("ticker").orElse("");
    }

    public Optional<Double> price() {
        return this.value("price");
    }

    @SuppressWarnings("unchecked")
    public List<String> newsHeadlines() {
        return this.<List<String>>value("newsHeadlines").orElse(List.of());
    }

    public Optional<String> recommendation() {
        return this.value("recommendation");
    }

    public Optional<String> analysisText() {
        return this.value("analysisText");
    }
}
