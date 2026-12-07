package com.rotacultural.rcservice.repositories;

import com.rotacultural.rcservice.entities.PlaceReport;
import com.rotacultural.rcservice.entities.enums.ReportStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PlaceReportsRepository extends JpaRepository<PlaceReport, Long> {
    boolean existsByUser_IdUserAndPlace_IdLocAndStatus(Long userId, Long locId, ReportStatus status);

    List<PlaceReport> findByUser_IdUserOrderByDateCreateDescIdReportDesc(Long userId);

    List<PlaceReport> findByStatusOrderByDateCreateDescIdReportDesc(ReportStatus status);

    List<PlaceReport> findAllByOrderByDateCreateDescIdReportDesc();

    void deleteByUser_IdUser(Long userId);

    void deleteByPlace_IdLoc(Long locId);
}
