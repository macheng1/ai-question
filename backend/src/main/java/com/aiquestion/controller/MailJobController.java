package com.aiquestion.controller;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.security.ManagementAccess;
import com.aiquestion.service.MailJobs;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/management/mail-jobs")
public class MailJobController {
  private final MailJobs jobs;
  public MailJobController(MailJobs jobs) { this.jobs = jobs; }

  @PostMapping("/{id}")
  public ApiResponse<?> submit(@PathVariable UUID id, @RequestBody MailJobs.Command command) throws Exception {
    return ApiResponse.ok(jobs.submit(ManagementAccess.userId(), id.toString(), command));
  }

  @GetMapping("/{id}")
  public ApiResponse<?> status(@PathVariable UUID id) throws Exception {
    return ApiResponse.ok(jobs.status(ManagementAccess.userId(), id.toString()));
  }
}
