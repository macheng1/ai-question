package com.aiquestion.controller;
import com.aiquestion.common.ApiResponse;
import com.aiquestion.security.ManagementAccess;
import com.aiquestion.service.BackendLogService;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/management/maintenance/logs")
public class BackendLogController {
 private final BackendLogService logs;
 private final com.aiquestion.service.BackendLogArchive archive;
 public BackendLogController(BackendLogService logs,com.aiquestion.service.BackendLogArchive archive) { this.logs=logs;this.archive=archive; }
 @GetMapping public ApiResponse<BackendLogService.Batch> list(
     @RequestParam(defaultValue="0") long after,@RequestParam(required=false) String level,
     @RequestParam(required=false) String keyword,@RequestParam(required=false) String traceId,
     @RequestParam(defaultValue="200") int limit) {
  return ApiResponse.ok(logs.read(ManagementAccess.userId(),after,level,keyword,traceId,limit));
 }
 @GetMapping("/history") public ApiResponse<com.aiquestion.service.BackendLogArchive.Page> history(
     @RequestParam long from,@RequestParam long to,@RequestParam(required=false) String level,
     @RequestParam(required=false) String keyword,@RequestParam(required=false) String traceId,
     @RequestParam(required=false) String cursor,@RequestParam(defaultValue="100") int limit) {
  return ApiResponse.ok(archive.read(ManagementAccess.userId(),from,to,level,keyword,traceId,cursor,limit));
 }
}
