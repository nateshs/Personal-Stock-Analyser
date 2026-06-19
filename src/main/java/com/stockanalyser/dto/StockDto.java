package com.stockanalyser.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** Used for both request bodies and API responses */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class StockDto {

    private Long id;

    @NotBlank(message = "Ticker symbol is required")
    @Size(min = 1, max = 10, message = "Ticker must be 1-10 characters")
    private String ticker;

    private String companyName;
    private String sector;
    private String notes;
    private boolean active;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /** Latest *completed* analysis summary – populated on GET requests */
    private AnalysisDto latestAnalysis;

    /** Most recent run of any status (RUNNING / COMPLETED / FAILED) – drives the live status pill */
    private String analysisStatus;
    private String analysisError;
    private LocalDateTime analysisRunAt;

    /** Live pipeline progress while a run is in flight (null otherwise) */
    private Integer analysisStep;        // 0–4 (0 = starting)
    private String analysisStepLabel;    // e.g. "Computing quant signals"
    private Integer analysisTotalSteps;  // 4
}
