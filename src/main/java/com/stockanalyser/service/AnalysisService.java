package com.stockanalyser.service;

import com.stockanalyser.agent.StockAnalysisGraph;
import com.stockanalyser.agent.StockAnalysisState;
import com.stockanalyser.dto.AnalysisDto;
import com.stockanalyser.model.Stock;
import com.stockanalyser.model.StockAnalysis;
import com.stockanalyser.repository.StockAnalysisRepository;
import com.stockanalyser.repository.StockRepository;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class AnalysisService {

    private final StockRepository stockRepository;
    private final StockAnalysisRepository analysisRepository;
    private final StockAnalysisGraph analysisGraph;
    private final StockService stockService;
    private final AnalysisProgressService progressService;

    // Lazy to break circular dependency (AlertService → AnalysisService repo → back)
    @Autowired @Lazy @Setter
    private AlertService alertService;

    /**
     * On startup, any analysis still marked RUNNING was orphaned by a previous
     * shutdown/crash — flip it to FAILED so the UI doesn't show it "Running" forever.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void failOrphanedRuns() {
        int n = analysisRepository.failStuckRuns(
                "Interrupted — application restarted while analysis was running.");
        if (n > 0) log.warn("Marked {} orphaned RUNNING analysis record(s) as FAILED on startup", n);
    }

    /**
     * Runs the LangGraph4j agent for a single stock and persists the result.
     */
    public AnalysisDto analyzeStock(Long stockId) {
        Stock stock = stockRepository.findById(stockId)
                .orElseThrow(() -> new IllegalArgumentException("Stock not found: " + stockId));
        return analyzeStock(stock);
    }

    public AnalysisDto analyzeStock(Stock stock) {
        log.info("Starting analysis for {}", stock.getTicker());
        progressService.update(stock.getTicker(), 0, "Starting analysis");
        StockAnalysis record = StockAnalysis.builder()
                .stock(stock)
                .status("RUNNING")
                .build();
        record = analysisRepository.save(record);

        try {
            Map<String, Object> finalState = analysisGraph.run(stock.getTicker());

            // Hard-fail if market data never arrived — otherwise we'd persist a
            // misleading "COMPLETED" analysis with a recommendation but no price/
            // fundamentals (Yahoo rate-limited or blocked the request).
            if (toDouble(finalState.get("price")) == null) {
                throw new IllegalStateException(
                        "Market data unavailable — Yahoo Finance fetch failed (rate-limited or blocked). Try again shortly.");
            }

            // Update company name on Stock entity if populated by agent
            String companyName = (String) finalState.get("companyName");
            if (companyName != null && !companyName.isBlank() && stock.getCompanyName() == null) {
                stock.setCompanyName(companyName);
                stockRepository.save(stock);
            }

            // Persist analysis result
            record.setStatus("COMPLETED");
            record.setCurrentPrice(toDouble(finalState.get("price")));
            record.setPriceChange(toDouble(finalState.get("priceChange")));
            record.setPriceChangePct(toDouble(finalState.get("priceChangePct")));
            record.setVolume(toLong(finalState.get("volume")));
            record.setMarketCap(toDouble(finalState.get("marketCap")));
            record.setPeRatio(toDouble(finalState.get("peRatio")));
            record.setEps(toDouble(finalState.get("eps")));
            record.setWeekHigh52(toDouble(finalState.get("weekHigh52")));
            record.setWeekLow52(toDouble(finalState.get("weekLow52")));
            record.setBeta(toDouble(finalState.get("beta")));
            record.setProfitMargin(toDouble(finalState.get("profitMargin")));
            record.setRevenueGrowth(toDouble(finalState.get("revenueGrowth")));
            record.setDebtToEquity(toDouble(finalState.get("debtToEquity")));
            record.setRecommendation((String) finalState.get("recommendation"));
            record.setRiskLevel((String) finalState.get("riskLevel"));
            record.setAnalysisText((String) finalState.get("analysisText"));
            record.setOptionStrategies((String) finalState.get("optionStrategies"));
            record.setNextEarningsDate((String) finalState.get("nextEarningsDate"));
            record.setEarningsData((String) finalState.get("earningsHistory"));
            record.setKeyRisks((String) finalState.get("keyRisks"));

            // Persist quant signals DTO as JSON
            Object quantSignals = finalState.get("quantSignals");
            if (quantSignals != null) {
                try {
                    com.fasterxml.jackson.databind.ObjectMapper om = new com.fasterxml.jackson.databind.ObjectMapper();
                    record.setQuantSignalsJson(om.writeValueAsString(quantSignals));
                } catch (Exception e) {
                    log.warn("Failed to serialize quant signals: {}", e.getMessage());
                }
            }

            // News headlines stored as newline-separated string
            @SuppressWarnings("unchecked")
            List<String> headlines = (List<String>) finalState.get("newsHeadlines");
            if (headlines != null) {
                record.setNewsHeadlines(String.join("\n", headlines));
            }

        } catch (Exception e) {
            log.error("Analysis failed for {}: {}", stock.getTicker(), e.getMessage(), e);
            record.setStatus("FAILED");
            record.setErrorMessage(e.getMessage());
        } finally {
            progressService.clear(stock.getTicker());
        }

        record = analysisRepository.save(record);
        log.info("Analysis completed for {} → {}", stock.getTicker(), record.getRecommendation());

        // Evaluate alert rules (only for completed analyses)
        if ("COMPLETED".equals(record.getStatus())) {
            try {
                alertService.evaluate(stock, record);
            } catch (Exception e) {
                log.warn("Alert evaluation failed for {}: {}", stock.getTicker(), e.getMessage());
            }
        }

        return stockService.toAnalysisDto(record);
    }

    // ── Recent analyses ───────────────────────────────────────────────────────

    public List<AnalysisDto> getRecentAnalyses() {
        return analysisRepository.findTop50ByOrderByAnalyzedAtDesc().stream()
                .map(stockService::toAnalysisDto)
                .collect(Collectors.toList());
    }

    public List<AnalysisDto> getAnalysesForStock(Long stockId) {
        return analysisRepository.findByStockIdOrderByAnalyzedAtDesc(stockId).stream()
                .map(stockService::toAnalysisDto)
                .collect(Collectors.toList());
    }

    public Optional<AnalysisDto> getLatestForStock(Long stockId) {
        return analysisRepository.findLatestCompletedByStockId(stockId)
                .map(stockService::toAnalysisDto);
    }

    // ── Type helpers ──────────────────────────────────────────────────────────

    private Double toDouble(Object v) {
        if (v == null) return null;
        if (v instanceof Double d) return d;
        if (v instanceof Number n) return n.doubleValue();
        try { return Double.parseDouble(v.toString()); } catch (Exception e) { return null; }
    }

    private Long toLong(Object v) {
        if (v == null) return null;
        if (v instanceof Long l) return l;
        if (v instanceof Number n) return n.longValue();
        try { return Long.parseLong(v.toString()); } catch (Exception e) { return null; }
    }
}
