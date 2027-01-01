package com.aiquestion.controller;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.security.ManagementAccess;
import com.aiquestion.service.HrCallbackMaintenanceService;
import com.aiquestion.service.MaintenanceService;
import com.aiquestion.service.PreOnboardingResultService;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/management/maintenance")
public class MaintenanceController {
  private final MaintenanceService service;
  private final HrCallbackMaintenanceService hrCallbacks;
  public MaintenanceController(MaintenanceService service, HrCallbackMaintenanceService hrCallbacks) {
    this.service = service; this.hrCallbacks = hrCallbacks;
  }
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
  @GetMapping("/hr-callbacks/failed")
  public ApiResponse<HrCallbackMaintenanceService.Page> failedCallbacks(
      @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int pageSize,
      @RequestParam(required=false) String keyword) {
    return ApiResponse.ok(hrCallbacks.failed(ManagementAccess.userId(), page, pageSize, keyword));
  }
  @PostMapping("/hr-callbacks/{id}/retry")
  public ApiResponse<HrCallbackMaintenanceService.RetryResult> retryCallback(@PathVariable long id) {
    return ApiResponse.ok(hrCallbacks.retry(ManagementAccess.userId(), id));
  }
  public record BatchCallbackRequest(List<Long> employeeIds) {}

  @PostMapping("/hr-callbacks/batch")
  public ApiResponse<List<PreOnboardingResultService.QueueResult>> queueCallbacks(@RequestBody BatchCallbackRequest request) {
    return ApiResponse.ok(hrCallbacks.queueBatch(ManagementAccess.userId(), request.employeeIds()));
  }
}
