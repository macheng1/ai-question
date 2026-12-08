package com.aiquestion.controller;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.security.ManagementAccess;
import com.aiquestion.service.MaintenanceService;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/management/maintenance")
public class MaintenanceController {
  private final MaintenanceService service;
  public MaintenanceController(MaintenanceService service) { this.service = service; }
  @GetMapping("/options") public ApiResponse<MaintenanceService.Options> options() {
    return ApiResponse.ok(service.options(ManagementAccess.userId()));
  }
  @GetMapping("/retakes") public ApiResponse<List<java.util.Map<String,Object>>> retakes(@RequestParam(defaultValue="0") long afterId) {
    return ApiResponse.ok(service.retakes(ManagementAccess.userId(), afterId));
  }
  @PostMapping("/preview") public ApiResponse<MaintenanceService.Preview> preview(@RequestBody MaintenanceService.Selection selection) {
    return ApiResponse.ok(service.preview(ManagementAccess.userId(), selection));
  }
  public record Execute(String confirmation) {}
  @PostMapping("/operations/{id}/execute") public ApiResponse<MaintenanceService.Operation> execute(@PathVariable String id, @RequestBody Execute request) {
    return ApiResponse.ok(service.execute(ManagementAccess.userId(), id, request.confirmation()));
  }
  @GetMapping("/operations") public ApiResponse<List<MaintenanceService.Operation>> history() {
    return ApiResponse.ok(service.history(ManagementAccess.userId()));
  }
}
