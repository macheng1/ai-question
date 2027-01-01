package com.aiquestion.controller;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.security.ManagementAccess;
import com.aiquestion.service.TrainingRecoveryService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/management/maintenance/trainings/{training}/learning-recovery")
public class TrainingRecoveryController {
    private final TrainingRecoveryService service;

    public TrainingRecoveryController(TrainingRecoveryService service) {
        this.service = service;
    }

    public record Reason(String reason, TrainingRecoveryService.DurationInput duration, String fingerprint) {}
    public record Confirmation(String id) {}

    @PostMapping("/estimate")
    public ApiResponse<TrainingRecoveryService.Preview> estimate(@PathVariable long training, @RequestBody Reason input) {
        return ApiResponse.ok(service.estimate(training, ManagementAccess.userId(), input.reason(), input.duration()));
    }

    @PostMapping("/preview")
    public ApiResponse<TrainingRecoveryService.Preview> preview(@PathVariable long training, @RequestBody Reason input) {
        return ApiResponse.ok(service.preview(training, ManagementAccess.userId(), input.reason(), input.duration(), input.fingerprint()));
    }

    @PostMapping("/execute")
    public ApiResponse<TrainingRecoveryService.Result> execute(@PathVariable long training, @RequestBody Confirmation input) {
        return ApiResponse.ok(service.execute(training, ManagementAccess.userId(), input.id()));
    }
}
