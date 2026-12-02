package com.aiquestion.controller;
import com.aiquestion.common.ApiResponse;
import com.aiquestion.security.ManagementAccess;
import com.aiquestion.service.BackendLogService;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/management/maintenance/logs")
public class BackendLogController {
 private final BackendLogService logs;
 public BackendLogController(BackendLogService logs) { this.logs=logs; }
 @GetMapping public ApiResponse<BackendLogService.Batch> list(
     @RequestParam(defaultValue="0") long after,@RequestParam(required=false) String level,
     @RequestParam(required=false) String keyword,@RequestParam(required=false) String traceId,
     @RequestParam(defaultValue="200") int limit) {
  return ApiResponse.ok(logs.read(ManagementAccess.userId(),after,level,keyword,traceId,limit));
 }
}
