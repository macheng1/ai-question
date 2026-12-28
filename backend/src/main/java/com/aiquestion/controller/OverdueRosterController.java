package com.aiquestion.controller;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.security.ManagementAccess;
import com.aiquestion.service.RosterMailService;
import com.aiquestion.service.RosterMailService.Selection;
import java.io.IOException;
import com.aiquestion.service.DashboardFilters;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/management/dashboard/{scope:overdue|incomplete|failedExams}")
public class OverdueRosterController {
  private final RosterMailService service;

  public OverdueRosterController(RosterMailService service) {
    this.service = service;
  }

  @GetMapping("/keys")
  public ApiResponse<List<String>> keys(@PathVariable String scope, @ModelAttribute DashboardFilters filters) {
    return ApiResponse.ok(service.keys(scope, ManagementAccess.userId(), Selection.from(filters)));
  }

  @PostMapping("/email")
  public ApiResponse<?> email(@PathVariable String scope, @RequestBody Selection selection) throws IOException {
    return ApiResponse.ok(service.email(scope, ManagementAccess.userId(), selection));
  }

  @PostMapping("/notify")
  public ApiResponse<?> notifyLearners(@PathVariable String scope, @RequestBody Selection selection) {
    return ApiResponse.ok(service.notifyLearners(scope, ManagementAccess.userId(), selection));
  }
}
