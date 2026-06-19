package com.stockanalyser.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AnalysisDto {

    private Long id;
    private Long stockId;
    private String ticker;
    private String companyName;

    // Price
    private Double currentPrice;
    private Double priceChange;
    private Double priceChangePct;
    private Long volume;

    // Fundamentals
    private Double marketCap;
    private Double peRatio;
    private Double eps;
    private Double weekHigh52;
    private Double weekLow52;
    private Double beta;
    private Double profitMargin;
    private Double revenueGrowth;
    private Double debtToEquity;

    // AI output
    private String recommendation;   // BUY / SELL / HOLD
    private String riskLevel;        // LOW / MEDIUM / HIGH
    private String analysisText;
    private String optionStrategies;

    // Supporting data
    private List<String> newsHeadlines;
    private String earningsData;
    private String nextEarningsDate;

    // Quant signals
    private String quantSignalsJson;   // full QuantSignalsDto as JSON
    private String keyRisks;           // Claude's identified risks

    // Metadata
    private String status;
    private String errorMessage;
    private LocalDateTime analyzedAt;
}
