package com.stockanalyser.service;

import com.stockanalyser.dto.AnalysisDto;
import com.stockanalyser.dto.StockDto;
import com.stockanalyser.model.Stock;
import com.stockanalyser.model.StockAnalysis;
import com.stockanalyser.repository.StockAnalysisRepository;
import com.stockanalyser.repository.StockRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional
public class StockService {

    private final StockRepository stockRepository;
    private final StockAnalysisRepository analysisRepository;
    private final AnalysisProgressService progressService;

    // ── CRUD ─────────────────────────────────────────────────────────────────

    public List<StockDto> getAllStocks() {
        return stockRepository.findAll().stream()
                .map(this::toDto)
                .collect(Collectors.toList());
    }

    public List<StockDto> getActiveStocks() {
        return stockRepository.findByActiveTrue().stream()
                .map(this::toDto)
                .collect(Collectors.toList());
    }

    public Optional<StockDto> getById(Long id) {
        return stockRepository.findById(id).map(this::toDto);
    }

    public StockDto create(StockDto dto) {
        String ticker = dto.getTicker().toUpperCase().trim();
        if (stockRepository.existsByTickerIgnoreCase(ticker)) {
            throw new IllegalArgumentException("Stock '" + ticker + "' is already in your watchlist.");
        }
        Stock stock = Stock.builder()
                .ticker(ticker)
                .companyName(dto.getCompanyName())
                .sector(dto.getSector())
                .notes(dto.getNotes())
                .active(true)
                .build();
        return toDto(stockRepository.save(stock));
    }

    public Optional<StockDto> update(Long id, StockDto dto) {
        return stockRepository.findById(id).map(stock -> {
            if (dto.getCompanyName() != null) stock.setCompanyName(dto.getCompanyName());
            if (dto.getSector() != null) stock.setSector(dto.getSector());
            if (dto.getNotes() != null) stock.setNotes(dto.getNotes());
            stock.setActive(dto.isActive());
            return toDto(stockRepository.save(stock));
        });
    }

    public boolean delete(Long id) {
        if (stockRepository.existsById(id)) {
            stockRepository.deleteById(id);
            return true;
        }
        return false;
    }

    public Optional<StockDto> toggleActive(Long id) {
        return stockRepository.findById(id).map(stock -> {
            stock.setActive(!stock.isActive());
            return toDto(stockRepository.save(stock));
        });
    }

    // ── Mapping ──────────────────────────────────────────────────────────────

    public StockDto toDto(Stock stock) {
        Optional<StockAnalysis> latest = analysisRepository.findLatestCompletedByStockId(stock.getId());
        Optional<StockAnalysis> mostRecent = analysisRepository.findFirstByStockIdOrderByAnalyzedAtDesc(stock.getId());
        AnalysisProgressService.Step step = progressService.get(stock.getTicker());
        return StockDto.builder()
                .id(stock.getId())
                .ticker(stock.getTicker())
                .companyName(stock.getCompanyName())
                .sector(stock.getSector())
                .notes(stock.getNotes())
                .active(stock.isActive())
                .createdAt(stock.getCreatedAt())
                .updatedAt(stock.getUpdatedAt())
                .latestAnalysis(latest.map(this::toAnalysisDto).orElse(null))
                .analysisStatus(mostRecent.map(StockAnalysis::getStatus).orElse(null))
                .analysisError(mostRecent.map(StockAnalysis::getErrorMessage).orElse(null))
                .analysisRunAt(mostRecent.map(StockAnalysis::getAnalyzedAt).orElse(null))
                .analysisStep(step != null ? step.index() : null)
                .analysisStepLabel(step != null ? step.label() : null)
                .analysisTotalSteps(step != null ? AnalysisProgressService.TOTAL_STEPS : null)
                .build();
    }

    public AnalysisDto toAnalysisDto(StockAnalysis a) {
        List<String> headlines = null;
        if (a.getNewsHeadlines() != null && !a.getNewsHeadlines().isBlank()) {
            // stored as newline-separated strings for simplicity
            headlines = Arrays.asList(a.getNewsHeadlines().split("\n"));
        }
        return AnalysisDto.builder()
                .id(a.getId())
                .stockId(a.getStock().getId())
                .ticker(a.getStock().getTicker())
                .companyName(a.getStock().getCompanyName())
                .currentPrice(a.getCurrentPrice())
                .priceChange(a.getPriceChange())
                .priceChangePct(a.getPriceChangePct())
                .volume(a.getVolume())
                .marketCap(a.getMarketCap())
                .peRatio(a.getPeRatio())
                .eps(a.getEps())
                .weekHigh52(a.getWeekHigh52())
                .weekLow52(a.getWeekLow52())
                .beta(a.getBeta())
                .profitMargin(a.getProfitMargin())
                .revenueGrowth(a.getRevenueGrowth())
                .debtToEquity(a.getDebtToEquity())
                .recommendation(a.getRecommendation())
                .riskLevel(a.getRiskLevel())
                .analysisText(a.getAnalysisText())
                .optionStrategies(a.getOptionStrategies())
                .newsHeadlines(headlines)
                .earningsData(a.getEarningsData())
                .nextEarningsDate(a.getNextEarningsDate())
                .quantSignalsJson(a.getQuantSignalsJson())
                .keyRisks(a.getKeyRisks())
                .status(a.getStatus())
                .errorMessage(a.getErrorMessage())
                .analyzedAt(a.getAnalyzedAt())
                .build();
    }
}
