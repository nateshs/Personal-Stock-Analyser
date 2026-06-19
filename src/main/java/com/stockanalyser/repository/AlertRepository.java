package com.stockanalyser.repository;

import com.stockanalyser.model.Alert;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface AlertRepository extends JpaRepository<Alert, Long> {

    List<Alert> findTop100ByOrderByFiredAtDesc();

    List<Alert> findByStatusOrderByFiredAtDesc(String status);

    long countByStatus(String status);

    @Modifying
    @Query("UPDATE Alert a SET a.status = 'READ' WHERE a.status = 'UNREAD'")
    void markAllRead();
}
