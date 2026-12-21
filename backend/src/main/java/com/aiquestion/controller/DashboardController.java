package com.aiquestion.controller;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.security.ManagementAccess;
import com.aiquestion.service.DashboardService;
import java.time.LocalDate;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import com.aiquestion.service.DashboardLogExporter;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/management/dashboard")
public class DashboardController {
  private final DashboardService service;

  public DashboardController(DashboardService service) {
    this.service = service;
  }

  @GetMapping("/options")
  public ApiResponse<Map<String, Object>> options() {
    return ApiResponse.ok(service.options(ManagementAccess.userId()));
  }

  @GetMapping("/logs/export")
  public ResponseEntity<byte[]> exportLogs(
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate inviteStart,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate inviteEnd,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end,
      @RequestParam(required = false) Long trainingId,
      @RequestParam(required = false) Long departmentId,
      @RequestParam(required = false) Long employeeId,
      @RequestParam(required = false) String category,
      @RequestParam(defaultValue = "ALL") String status) throws IOException {
    var rows = service.exportLogs(ManagementAccess.userId(), start, end, inviteStart, inviteEnd, trainingId, departmentId, category, status, employeeId);
    return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
            .filename("学习日志.xlsx", StandardCharsets.UTF_8).build().toString())
        .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
        .body(DashboardLogExporter.write(rows));
  }

  @GetMapping("/report/export")
  public ResponseEntity<byte[]> exportReport(
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate inviteStart,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate inviteEnd,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end,
      @RequestParam(required = false) Long trainingId,
      @RequestParam(required = false) Long departmentId,
      @RequestParam(required = false) String category,
      @RequestParam(required = false) Long employeeId) throws IOException {
    var report = service.report(ManagementAccess.userId(), start, end, inviteStart, inviteEnd, trainingId, departmentId, category, employeeId);
    return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
            .filename(employeeId == null ? "企业培训报告.pdf" : "个人培训报告.pdf", StandardCharsets.UTF_8).build().toString())
        .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
        .contentType(MediaType.APPLICATION_PDF)
        .body(com.aiquestion.service.DashboardPdfExporter.write(report));
  }

  @GetMapping("/incomplete/export")
  public ResponseEntity<byte[]> exportRoster(
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate inviteStart,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate inviteEnd,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end,
      @RequestParam(required = false) Long trainingId,
      @RequestParam(required = false) Long departmentId,
      @RequestParam(required = false) Long employeeId,
      @RequestParam(required = false) String category,
      @RequestParam(defaultValue = "ALL") String status) throws IOException {
    var rows = service.exportRoster(ManagementAccess.userId(), start, end, inviteStart, inviteEnd, trainingId, departmentId, category, status, employeeId);
    return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
            .filename("未完成人员名单.xlsx", StandardCharsets.UTF_8).build().toString())
        .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
        .body(DashboardLogExporter.writeRoster(rows));
  }

  @GetMapping("/failedExams/export")
  public ResponseEntity<byte[]> exportFailedExams(
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate inviteStart,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate inviteEnd,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end,
      @RequestParam(required = false) Long trainingId,
      @RequestParam(required = false) Long departmentId,
      @RequestParam(required = false) Long employeeId,
      @RequestParam(required = false) String category) throws IOException {
    var rows = service.exportFailedExams(ManagementAccess.userId(), start, end, inviteStart, inviteEnd, trainingId, departmentId, category, employeeId);
    return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
            .filename("考试未通过人员清单.xlsx", StandardCharsets.UTF_8).build().toString())
        .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
        .body(DashboardLogExporter.writeFailedExams(rows));
  }

  @GetMapping
  public ApiResponse<DashboardService.Result> load(
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate inviteStart,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate inviteEnd,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate start,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end,
      @RequestParam(required = false) Long trainingId,
      @RequestParam(required = false) Long departmentId,
      @RequestParam(required = false) Long employeeId,
      @RequestParam(required = false) String category,
      @RequestParam(defaultValue = "trainings") String tab,
      @RequestParam(defaultValue = "ALL") String status,
      @RequestParam(defaultValue = "1") int page,
      @RequestParam(defaultValue = "10") int pageSize,
      @RequestParam(required = false) Integer completionPage) {
    return ApiResponse.ok(
        service.load(
            ManagementAccess.userId(),
            start,
            end,
            inviteStart,
            inviteEnd,
            trainingId,
            departmentId,
            category,
            tab,
            status,
            page,
            pageSize, employeeId, completionPage));
  }
}
