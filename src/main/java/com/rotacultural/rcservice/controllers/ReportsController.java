package com.rotacultural.rcservice.controllers;

import com.rotacultural.rcservice.dtos.reports.ReportReq;
import com.rotacultural.rcservice.dtos.reports.ReportResp;
import com.rotacultural.rcservice.dtos.reports.ReportStatusReq;
import com.rotacultural.rcservice.services.ReportsService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/reports")
public class ReportsController {
    private final ReportsService reportsService;

    public ReportsController(ReportsService reportsService) {
        this.reportsService = reportsService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ReportResp create(@RequestBody @Valid ReportReq req) {
        return reportsService.create(req);
    }

    @GetMapping("/me")
    public List<ReportResp> readMine() {
        return reportsService.getMine();
    }

    @GetMapping
    public List<ReportResp> readAll(@RequestParam(required = false) String status) {
        return reportsService.getAll(status);
    }

    @PatchMapping("/{id}")
    public ReportResp resolve(@PathVariable Long id, @RequestBody @Valid ReportStatusReq req) {
        return reportsService.resolve(id, req);
    }
}
