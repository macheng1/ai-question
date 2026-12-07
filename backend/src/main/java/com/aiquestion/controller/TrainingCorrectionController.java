package com.aiquestion.controller;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.security.ManagementAccess;
import com.aiquestion.service.TrainingCorrectionService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/management/maintenance/trainings/{training}/corrections")
public class TrainingCorrectionController {
    private final TrainingCorrectionService service;

    public TrainingCorrectionController(TrainingCorrectionService service) {
        this.service = service;
    }

    @PostMapping("/preview")
    public ApiResponse<?> preview(@PathVariable long training, @RequestBody TrainingCorrectionService.Change change) {
        return ApiResponse.ok(service.preview(training, ManagementAccess.userId(), change));
    }

    @PostMapping("/{operation}/execute")
    public ApiResponse<?> execute(@PathVariable long training, @PathVariable String operation) {
        return ApiResponse.ok(service.execute(training, ManagementAccess.userId(), operation));
    }

    @GetMapping
    public ApiResponse<?> history(@PathVariable long training) {
        return ApiResponse.ok(service.history(training, ManagementAccess.userId()));
    }
}
