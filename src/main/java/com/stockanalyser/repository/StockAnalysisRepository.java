package com.stockanalyser.repository;

import com.stockanalyser.model.StockAnalysis;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface StockAnalysisRepository extends JpaRepository<StockAnalysis, Long> {

    /** Most recent analyses across all stocks, newest first */
    List<StockAnalysis> findTop50ByOrderByAnalyzedAtDesc();

    /** All analyses for a specific stock, newest first */
    List<StockAnalysis> findByStockIdOrderByAnalyzedAtDesc(Long stockId);

    /** The single most recent completed analysis for a stock */
    @Query("SELECT a FROM StockAnalysis a WHERE a.stock.id = :stockId AND a.status = 'COMPLETED' ORDER BY a.analyzedAt DESC LIMIT 1")
    Optional<StockAnalysis> findLatestCompletedByStockId(@Param("stockId") Long stockId);

    /** The single most recent run for a stock regardless of status (RUNNING / COMPLETED / FAILED) */
    Optional<StockAnalysis> findFirstByStockIdOrderByAnalyzedAtDesc(Long stockId);

    /** Mark any analyses still flagged RUNNING as FAILED (orphaned by a restart). */
    @Modifying
    @Query("UPDATE StockAnalysis a SET a.status = 'FAILED', a.errorMessage = :msg WHERE a.status = 'RUNNING'")
    int failStuckRuns(@Param("msg") String msg);
}
