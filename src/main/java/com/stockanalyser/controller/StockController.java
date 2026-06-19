package com.stockanalyser.controller;

import com.stockanalyser.dto.StockDto;
import com.stockanalyser.service.StockService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/stocks")
@RequiredArgsConstructor
@CrossOrigin(origins = "*")
public class StockController {

    private final StockService stockService;

    /** GET /api/stocks – list all stocks (with latest analysis summary) */
    @GetMapping
    public List<StockDto> getAll() {
        return stockService.getAllStocks();
    }

    /** GET /api/stocks/active – list only active (monitored) stocks */
    @GetMapping("/active")
    public List<StockDto> getActive() {
        return stockService.getActiveStocks();
    }

    /** GET /api/stocks/{id} */
    @GetMapping("/{id}")
    public ResponseEntity<StockDto> getById(@PathVariable Long id) {
        return stockService.getById(id)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    /** POST /api/stocks – add stock to watchlist */
    @PostMapping
    public ResponseEntity<?> create(@Valid @RequestBody StockDto dto) {
        try {
            StockDto created = stockService.create(dto);
            return ResponseEntity.status(HttpStatus.CREATED).body(created);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    /** PUT /api/stocks/{id} – update stock metadata */
    @PutMapping("/{id}")
    public ResponseEntity<StockDto> update(@PathVariable Long id, @RequestBody StockDto dto) {
        return stockService.update(id, dto)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    /** DELETE /api/stocks/{id} */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        return stockService.delete(id)
                ? ResponseEntity.noContent().build()
                : ResponseEntity.notFound().build();
    }

    /** PATCH /api/stocks/{id}/toggle – pause/resume monitoring */
    @PatchMapping("/{id}/toggle")
    public ResponseEntity<StockDto> toggle(@PathVariable Long id) {
        return stockService.toggleActive(id)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }
}
