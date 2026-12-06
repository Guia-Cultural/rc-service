package com.rotacultural.rcservice.services;

import com.rotacultural.rcservice.dtos.reports.ReportReq;
import com.rotacultural.rcservice.dtos.reports.ReportResp;
import com.rotacultural.rcservice.dtos.reports.ReportStatusReq;
import com.rotacultural.rcservice.entities.PlaceReport;
import com.rotacultural.rcservice.entities.Places;
import com.rotacultural.rcservice.entities.Users;
import com.rotacultural.rcservice.entities.enums.ReportStatus;
import com.rotacultural.rcservice.entities.enums.Status;
import com.rotacultural.rcservice.repositories.PlaceReportsRepository;
import com.rotacultural.rcservice.repositories.PlacesRepository;
import jakarta.persistence.EntityNotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class ReportsService {
    private final PlaceReportsRepository reportsRepository;
    private final PlacesRepository placesRepository;
    private final AuthService authService;

    public ReportsService(
            PlaceReportsRepository reportsRepository,
            PlacesRepository placesRepository,
            AuthService authService
    ) {
        this.reportsRepository = reportsRepository;
        this.placesRepository = placesRepository;
        this.authService = authService;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReportResp create(ReportReq req) {
        Users user = authService.getCurrentUser();
        // O bloqueio do local serializa a consulta e a criação da denúncia.
        Places place = placesRepository.findForUpdateByIdLoc(req.locId())
                .orElseThrow(() -> new EntityNotFoundException("Local não encontrado"));
        if (place.getStatus() != Status.APROVADO) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Apenas locais aprovados podem ser denunciados");
        }
        if (reportsRepository.existsByUser_IdUserAndPlace_IdLocAndStatus(
                user.getIdUser(), place.getIdLoc(), ReportStatus.ABERTA
        )) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Você já tem uma denúncia aberta para este local");
        }

        PlaceReport report = new PlaceReport();
        report.setPlace(place);
        report.setUser(user);
        report.setReason(req.reason());
        report.setDetails(req.details());
        return toResponse(reportsRepository.save(report));
    }

    @Transactional(readOnly = true)
    public List<ReportResp> getMine() {
        Long userId = authService.getCurrentUser().getIdUser();
        return reportsRepository.findByUser_IdUserOrderByDateCreateDescIdReportDesc(userId)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ReportResp> getAll(String status) {
        List<PlaceReport> reports = status == null
                ? reportsRepository.findAllByOrderByDateCreateDescIdReportDesc()
                : reportsRepository.findByStatusOrderByDateCreateDescIdReportDesc(parseStatus(status));
        return reports.stream().map(this::toResponse).toList();
    }

    @Transactional
    public ReportResp resolve(Long id, ReportStatusReq req) {
        if (req.status() != ReportStatus.RESOLVIDA && req.status() != ReportStatus.DESCARTADA) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "O status deve ser RESOLVIDA ou DESCARTADA");
        }
        PlaceReport report = reportsRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Denúncia não encontrada"));

        report.setStatus(req.status());
        report.setAdminNote(req.adminNote());
        report.setDateResolved(LocalDateTime.now());
        return toResponse(report);
    }

    private ReportStatus parseStatus(String status) {
        try {
            return ReportStatus.valueOf(status);
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Status de denúncia inválido");
        }
    }

    private ReportResp toResponse(PlaceReport report) {
        return new ReportResp(
                report.getIdReport(),
                report.getPlace().getIdLoc(),
                report.getPlace().getName(),
                report.getUser().getIdUser(),
                report.getUser().getName(),
                report.getReason(),
                report.getDetails(),
                report.getStatus(),
                report.getAdminNote(),
                report.getDateCreate(),
                report.getDateResolved()
        );
    }
}
