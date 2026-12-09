package com.aiquestion.controller;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.security.ManagementAccess;
import com.aiquestion.service.EmployeeRestoreService;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/management/maintenance/employee-restores")
public class EmployeeRestoreController {
  private final EmployeeRestoreService service;

  public EmployeeRestoreController(EmployeeRestoreService service) {
    this.service = service;
  }

  public record Request(List<Long> employeeIds) {}

  @GetMapping
  public ApiResponse<EmployeeRestoreService.Page> list(@RequestParam(defaultValue="1") int page) {
    return ApiResponse.ok(service.list(ManagementAccess.userId(), page));
  }

  @PostMapping("/{id}")
  public ApiResponse<Boolean> restore(@PathVariable String id, @RequestBody Request request) {
    service.restore(ManagementAccess.userId(), id, request.employeeIds());
    return ApiResponse.ok(true);
  }
}
