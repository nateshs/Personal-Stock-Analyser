package com.stockanalyser.controller;

import com.stockanalyser.model.Alert;
import com.stockanalyser.model.AlertRule;
import com.stockanalyser.model.Stock;
import com.stockanalyser.repository.StockRepository;
import com.stockanalyser.service.AlertService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/alerts")
@RequiredArgsConstructor
@CrossOrigin(origins = "*")
public class AlertController {

    private final AlertService alertService;
    private final StockRepository stockRepository;

    /** GET /api/alerts – all recent alerts */
    @GetMapping
    public List<Alert> getAll() {
        return alertService.getAll();
    }

    /** GET /api/alerts/unread – unread alerts only */
    @GetMapping("/unread")
    public List<Alert> getUnread() {
        return alertService.getUnread();
    }

    /** GET /api/alerts/unread-count */
    @GetMapping("/unread-count")
    public Map<String, Long> unreadCount() {
        return Map.of("count", alertService.unreadCount());
    }

    /** POST /api/alerts/mark-read – mark all as read */
    @PostMapping("/mark-read")
    public ResponseEntity<Void> markAllRead() {
        alertService.markAllRead();
        return ResponseEntity.ok().build();
    }

    // ── Alert Rules ────────────────────────────────────────────────────────

    /** GET /api/alerts/rules/stock/{stockId} */
    @GetMapping("/rules/stock/{stockId}")
    public List<AlertRule> getRulesForStock(@PathVariable Long stockId) {
        return alertService.getRulesForStock(stockId);
    }

    /** POST /api/alerts/rules – create a new rule
     *
     * Body: { "stockId": 1, "type": "RECOMMENDATION_CHANGE", "threshold": null, "targetRecommendation": "BUY" }
     *       { "stockId": 1, "type": "PRICE_ABOVE", "threshold": 200.0 }
     *       { "stockId": 1, "type": "PRICE_BELOW", "threshold": 150.0 }
     *       { "stockId": 1, "type": "PRICE_CHANGE_PCT", "threshold": 3.0 }
     */
    @PostMapping("/rules")
    public ResponseEntity<?> createRule(@RequestBody Map<String, Object> body) {
        Long stockId = Long.valueOf(body.get("stockId").toString());
        Stock stock = stockRepository.findById(stockId)
                .orElseThrow(() -> new IllegalArgumentException("Stock not found"));

        AlertRule rule = AlertRule.builder()
                .stock(stock)
                .type((String) body.get("type"))
                .threshold(body.get("threshold") != null ? ((Number) body.get("threshold")).doubleValue() : null)
                .targetRecommendation((String) body.getOrDefault("targetRecommendation", null))
                .active(true)
                .build();

        return ResponseEntity.ok(alertService.createRule(rule));
    }

    /** DELETE /api/alerts/rules/{id} */
    @DeleteMapping("/rules/{id}")
    public ResponseEntity<Void> deleteRule(@PathVariable Long id) {
        alertService.deleteRule(id);
        return ResponseEntity.noContent().build();
    }
}
