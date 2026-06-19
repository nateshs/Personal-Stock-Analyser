package com.stockanalyser.service;

import com.stockanalyser.model.Stock;
import com.stockanalyser.repository.StockRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Runs the stock analysis agent hourly on weekdays
 * from 6:30 AM to 12:30 PM Pacific time.
 *
 * Cron: "0 30 6-12 * * MON-FRI" in America/Los_Angeles timezone
 * → fires at 6:30, 7:30, 8:30, 9:30, 10:30, 11:30, 12:30 PT
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SchedulerService {

    /** Cron + zone shared by the scheduler and the schedule-info endpoint, so they can never drift. */
    public static final String CRON = "0 30 6-12 * * MON-FRI";
    public static final String ZONE = "America/Los_Angeles";
    private static final DateTimeFormatter HUMAN =
            DateTimeFormatter.ofPattern("EEE MMM d, h:mm a");

    private final StockRepository stockRepository;
    private final AnalysisService analysisService;

    /** Thread pool for parallel stock analysis – one thread per stock */
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    @Scheduled(cron = CRON, zone = ZONE)
    public void runScheduledAnalysis() {
        LocalDateTime now = LocalDateTime.now(ZoneId.of("America/Los_Angeles"));
        log.info("=== Scheduled analysis triggered at {} PT ===", now);

        List<Stock> activeStocks = stockRepository.findByActiveTrue();
        if (activeStocks.isEmpty()) {
            log.info("No active stocks in watchlist. Skipping.");
            return;
        }

        log.info("Analysing {} active stocks: {}",
                activeStocks.size(),
                activeStocks.stream().map(Stock::getTicker).toList());

        // Submit each stock for analysis in parallel
        activeStocks.forEach(stock ->
                executor.submit(() -> {
                    try {
                        analysisService.analyzeStock(stock);
                    } catch (Exception e) {
                        log.error("Scheduled analysis failed for {}: {}", stock.getTicker(), e.getMessage(), e);
                    }
                })
        );
    }

    /** Manual trigger endpoint for testing */
    public void runNow() {
        log.info("Manual analysis run triggered");
        runScheduledAnalysis();
    }

    /**
     * Schedule metadata for the dashboard: when the next automatic run fires,
     * the human-readable cadence, and whether we're inside the market window now.
     */
    public Map<String, Object> getScheduleInfo() {
        ZoneId zone = ZoneId.of(ZONE);
        ZonedDateTime now = ZonedDateTime.now(zone);
        ZonedDateTime next = CronExpression.parse(CRON).next(now);

        Map<String, Object> info = new LinkedHashMap<>();
        info.put("cron", CRON);
        info.put("timezone", ZONE);
        info.put("description", "Hourly on weekdays, 6:30 AM – 12:30 PM PT");
        info.put("now", now.toOffsetDateTime().toString());
        if (next != null) {
            info.put("nextRun", next.toOffsetDateTime().toString());
            info.put("nextRunLabel", next.format(HUMAN) + " PT");
            info.put("secondsUntilNext", java.time.Duration.between(now, next).getSeconds());
        }
        return info;
    }
}
