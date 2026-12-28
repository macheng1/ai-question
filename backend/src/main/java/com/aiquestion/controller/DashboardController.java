package com.aiquestion.controller;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.security.ManagementAccess;
import com.aiquestion.service.DashboardService;
import com.aiquestion.service.DashboardFilters;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import com.aiquestion.service.DashboardLogExporter;
import com.aiquestion.service.DashboardSummaryExporter;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

  @GetMapping("/summary/keys")
  public ApiResponse<List<String>> summaryKeys(
      @ModelAttribute DashboardFilters filters,
      @RequestParam String tab,
      @RequestParam(defaultValue = "ALL") String status) {
    if (!Set.of("trainings", "people", "pendingPeople").contains(tab))
      throw new BusinessException(ErrorCode.BAD_REQUEST, "此清单不支持全选");
    var rows = service.exportSummary(ManagementAccess.userId(), filters, tab, status);
    if ("pendingPeople".equals(tab)) {
      // 按学员展示，仍按培训与学员组成的记录键发送通知，避免把已完成的培训一起发出。
      return ApiResponse.ok(rows.stream().flatMap(row -> ((List<?>) row.get("pendingTrainingIds")).stream()
          .map(id -> id + "-" + row.get("employeeId"))).toList());
    }
    String key = "trainings".equals(tab) ? "id" : "employeeId";
    return ApiResponse.ok(rows.stream().map(row -> row.get(key).toString()).toList());
  }

  @PostMapping("/summary/export")
  public ResponseEntity<byte[]> exportSummary(
      @ModelAttribute DashboardFilters filters,
      @RequestParam String tab,
      @RequestParam(defaultValue = "ALL") String status,
      @RequestBody(required = false) Set<Long> ids) throws IOException {
    var rows = service.exportSummary(ManagementAccess.userId(), filters, tab, status);
    return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
            .filename(DashboardSummaryExporter.title(tab) + ".xlsx", StandardCharsets.UTF_8).build().toString())
        .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
        .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
        .body(DashboardSummaryExporter.write(tab, rows, ids));
  }

  @GetMapping("/logs/export")
  public ResponseEntity<byte[]> exportLogs(
      @ModelAttribute DashboardFilters filters,
      @RequestParam(defaultValue = "ALL") String status) throws IOException {
    var rows = service.exportLogs(ManagementAccess.userId(), filters, status);
    return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
            .filename("学习日志.xlsx", StandardCharsets.UTF_8).build().toString())
        .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
        .body(DashboardLogExporter.write(rows));
  }

  @GetMapping("/report/export")
  public ResponseEntity<byte[]> exportReport(
      @ModelAttribute DashboardFilters filters) throws IOException {
    var report = service.report(ManagementAccess.userId(), filters);
    return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
            .filename(filters.employeeId() == null ? "企业培训报告.pdf" : "个人培训报告.pdf", StandardCharsets.UTF_8).build().toString())
        .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
        .contentType(MediaType.APPLICATION_PDF)
        .body(com.aiquestion.service.DashboardPdfExporter.write(report));
  }

  @GetMapping("/incomplete/export")
  public ResponseEntity<byte[]> exportRoster(
      @ModelAttribute DashboardFilters filters,
      @RequestParam(defaultValue = "ALL") String status) throws IOException {
    var rows = service.exportRoster(ManagementAccess.userId(), filters, status);
    return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
            .filename("未完成人员名单.xlsx", StandardCharsets.UTF_8).build().toString())
        .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
        .body(DashboardLogExporter.writeRoster(rows));
  }

  @GetMapping("/failedExams/export")
  public ResponseEntity<byte[]> exportFailedExams(
      @ModelAttribute DashboardFilters filters) throws IOException {
    var rows = service.exportFailedExams(ManagementAccess.userId(), filters);
    return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
            .filename("考试未通过人员清单.xlsx", StandardCharsets.UTF_8).build().toString())
        .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
        .body(DashboardLogExporter.writeFailedExams(rows));
  }

  @GetMapping
  public ApiResponse<DashboardService.Result> load(
      @ModelAttribute DashboardFilters filters,
      @RequestParam(defaultValue = "trainings") String tab,
      @RequestParam(defaultValue = "ALL") String status,
      @RequestParam(defaultValue = "1") int page,
      @RequestParam(defaultValue = "10") int pageSize,
      @RequestParam(required = false) Integer completionPage) {
    return ApiResponse.ok(service.load(ManagementAccess.userId(), filters, tab, status, page, pageSize, completionPage));
  }
}
