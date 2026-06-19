package com.stockanalyser.controller;

import com.stockanalyser.dto.AnalysisDto;
import com.stockanalyser.service.AnalysisService;
import com.stockanalyser.service.SchedulerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/analysis")
@RequiredArgsConstructor
@CrossOrigin(origins = "*")
@Slf4j
public class AnalysisController {

    private final AnalysisService analysisService;
    private final SchedulerService schedulerService;

    /** GET /api/analysis – 50 most recent analyses across all stocks */
    @GetMapping
    public List<AnalysisDto> getRecent() {
        return analysisService.getRecentAnalyses();
    }

    /** GET /api/analysis/stock/{stockId} – all analyses for one stock */
    @GetMapping("/stock/{stockId}")
    public List<AnalysisDto> getForStock(@PathVariable Long stockId) {
        return analysisService.getAnalysesForStock(stockId);
    }

    /** GET /api/analysis/stock/{stockId}/latest – most recent completed analysis */
    @GetMapping("/stock/{stockId}/latest")
    public ResponseEntity<AnalysisDto> getLatest(@PathVariable Long stockId) {
        return analysisService.getLatestForStock(stockId)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    /** POST /api/analysis/stock/{stockId}/run – manually trigger analysis for one stock */
    @PostMapping("/stock/{stockId}/run")
    public ResponseEntity<AnalysisDto> runForStock(@PathVariable Long stockId) {
        try {
            AnalysisDto result = analysisService.analyzeStock(stockId);
            return ResponseEntity.ok(result);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        } catch (Exception e) {
            log.error("Analysis failed for stock {}: {}", stockId, e.getMessage());
            return ResponseEntity.internalServerError().build();
        }
    }

    /** POST /api/analysis/run-all – trigger analysis for all active stocks now */
    @PostMapping("/run-all")
    public ResponseEntity<Map<String, String>> runAll() {
        schedulerService.runNow();
        return ResponseEntity.ok(Map.of("status", "Analysis triggered for all active stocks"));
    }

    /** GET /api/analysis/schedule – next automatic run + cadence for the dashboard */
    @GetMapping("/schedule")
    public Map<String, Object> schedule() {
        return schedulerService.getScheduleInfo();
    }
}
