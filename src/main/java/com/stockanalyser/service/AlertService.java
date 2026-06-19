package com.stockanalyser.service;

import com.stockanalyser.model.Alert;
import com.stockanalyser.model.AlertRule;
import com.stockanalyser.model.Stock;
import com.stockanalyser.model.StockAnalysis;
import com.stockanalyser.repository.AlertRepository;
import com.stockanalyser.repository.AlertRuleRepository;
import com.stockanalyser.repository.StockAnalysisRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * Evaluates alert rules after each analysis run and persists fired alerts.
 */
@Service
@RequiredArgsConstructor
@Slf4j
@Transactional
public class AlertService {

    private final AlertRuleRepository ruleRepo;
    private final AlertRepository alertRepo;
    private final StockAnalysisRepository analysisRepo;

    // ── Rule CRUD ──────────────────────────────────────────────────────────
    public AlertRule createRule(AlertRule rule) { return ruleRepo.save(rule); }
    public List<AlertRule> getRulesForStock(Long stockId) { return ruleRepo.findByStockIdAndActiveTrue(stockId); }
    public void deleteRule(Long id) { ruleRepo.deleteById(id); }

    // ── Alerts ─────────────────────────────────────────────────────────────
    public List<Alert> getUnread()   { return alertRepo.findByStatusOrderByFiredAtDesc("UNREAD"); }
    public List<Alert> getAll()      { return alertRepo.findTop100ByOrderByFiredAtDesc(); }
    public long unreadCount()        { return alertRepo.countByStatus("UNREAD"); }
    public void markAllRead()        { alertRepo.markAllRead(); }

    // ── Evaluation ─────────────────────────────────────────────────────────

    /**
     * Called by AnalysisService after every completed analysis.
     * Evaluates all active rules for the stock and fires alerts.
     */
    public void evaluate(Stock stock, StockAnalysis newAnalysis) {
        List<AlertRule> rules = ruleRepo.findByStockIdAndActiveTrue(stock.getId());
        if (rules.isEmpty()) return;

        // Fetch previous completed analysis for comparison
        Optional<StockAnalysis> prevOpt = analysisRepo
                .findByStockIdOrderByAnalyzedAtDesc(stock.getId())
                .stream()
                .filter(a -> "COMPLETED".equals(a.getStatus()) && !a.getId().equals(newAnalysis.getId()))
                .findFirst();

        for (AlertRule rule : rules) {
            try {
                fireIfTriggered(rule, newAnalysis, prevOpt.orElse(null));
            } catch (Exception e) {
                log.error("Error evaluating alert rule {} for {}: {}", rule.getId(), stock.getTicker(), e.getMessage());
            }
        }
    }

    private void fireIfTriggered(AlertRule rule, StockAnalysis current, StockAnalysis prev) {
        String ticker = current.getStock().getTicker();
        String msg = null;

        switch (rule.getType()) {
            case "RECOMMENDATION_CHANGE" -> {
                if (prev != null && current.getRecommendation() != null
                        && !current.getRecommendation().equals(prev.getRecommendation())) {
                    // Filter by target if specified
                    if (rule.getTargetRecommendation() == null
                            || rule.getTargetRecommendation().equals(current.getRecommendation())) {
                        msg = String.format("%s signal changed: %s → %s",
                                ticker,
                                prev.getRecommendation() != null ? prev.getRecommendation() : "NONE",
                                current.getRecommendation());
                    }
                }
            }
            case "PRICE_ABOVE" -> {
                if (rule.getThreshold() != null && current.getCurrentPrice() != null
                        && current.getCurrentPrice() > rule.getThreshold()
                        && (prev == null || prev.getCurrentPrice() == null
                        || prev.getCurrentPrice() <= rule.getThreshold())) {
                    msg = String.format("%s price crossed ABOVE $%.2f (now $%.2f)",
                            ticker, rule.getThreshold(), current.getCurrentPrice());
                }
            }
            case "PRICE_BELOW" -> {
                if (rule.getThreshold() != null && current.getCurrentPrice() != null
                        && current.getCurrentPrice() < rule.getThreshold()
                        && (prev == null || prev.getCurrentPrice() == null
                        || prev.getCurrentPrice() >= rule.getThreshold())) {
                    msg = String.format("%s price dropped BELOW $%.2f (now $%.2f)",
                            ticker, rule.getThreshold(), current.getCurrentPrice());
                }
            }
            case "PRICE_CHANGE_PCT" -> {
                if (rule.getThreshold() != null && current.getPriceChangePct() != null) {
                    double pctChange = Math.abs(current.getPriceChangePct() * 100);
                    if (pctChange >= rule.getThreshold()) {
                        msg = String.format("%s moved %.1f%% today (threshold: %.1f%%)",
                                ticker, current.getPriceChangePct() * 100, rule.getThreshold());
                    }
                }
            }
            default -> log.warn("Unknown alert type: {}", rule.getType());
        }

        if (msg != null) {
            Alert alert = Alert.builder()
                    .stock(current.getStock())
                    .type(rule.getType())
                    .message(msg)
                    .status("UNREAD")
                    .build();
            alertRepo.save(alert);
            log.info("🔔 Alert fired: {}", msg);
        }
    }
}
