package com.aiquestion.controller;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.security.ManagementAccess;
import com.aiquestion.service.RosterMailService;
import com.aiquestion.service.RosterMailService.Selection;
import java.io.IOException;
import java.time.LocalDate;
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
  public ApiResponse<List<String>> keys(@PathVariable String scope, @RequestParam(required = false) LocalDate start,
      @RequestParam(required = false) LocalDate end, @RequestParam(required = false) Long trainingId,
      @RequestParam(required = false) Long departmentId, @RequestParam(required = false) String category,
      @RequestParam(required = false) Long employeeId,
      @RequestParam(required = false) LocalDate inviteStart, @RequestParam(required = false) LocalDate inviteEnd) {
    return ApiResponse.ok(service.keys(scope, ManagementAccess.userId(), new Selection(start, end, trainingId, departmentId, category, null, null, employeeId, inviteStart, inviteEnd)));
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
