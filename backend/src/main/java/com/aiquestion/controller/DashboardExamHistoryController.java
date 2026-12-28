package com.aiquestion.controller;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.security.ManagementAccess;
import com.aiquestion.service.DashboardExamHistoryService;
import com.aiquestion.service.DashboardFilters;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class DashboardExamHistoryController {
  private final DashboardExamHistoryService service;

  public DashboardExamHistoryController(DashboardExamHistoryService service) {
    this.service = service;
  }

  @GetMapping("/management/dashboard/exam-history")
  public ApiResponse<DashboardExamHistoryService.Page> history(
      @ModelAttribute DashboardFilters filters,
      @RequestParam(defaultValue = "1") int page,
      @RequestParam(defaultValue = "10") int pageSize) {
    return ApiResponse.ok(service.history(ManagementAccess.userId(), filters, page, pageSize));
  }
}
