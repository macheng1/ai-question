package com.aiquestion.controller;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.security.ManagementAccess;
import com.aiquestion.service.TrainingCorrectionService;
import com.aiquestion.service.TrainingVideoCorrection;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/management/maintenance/trainings/{training}/corrections")
public class TrainingCorrectionController {
    private final TrainingCorrectionService service;

    private final TrainingVideoCorrection videos;

    public TrainingCorrectionController(TrainingCorrectionService service, TrainingVideoCorrection videos) {
        this.videos = videos;
        this.service = service;
    }

    @PostMapping("/preview")
    public ApiResponse<?> preview(@PathVariable long training, @RequestBody TrainingCorrectionService.Change change) {
        long owner = ManagementAccess.userId();
        if (change != null && change.kind() == TrainingCorrectionService.Kind.VIDEO_HOURS)
            videos.verifyDuration(training, owner, change.videoId());
        return ApiResponse.ok(service.preview(training, owner, change));
    }

    @PostMapping("/{operation}/execute")
    public ApiResponse<?> execute(@PathVariable long training, @PathVariable String operation) {
        return ApiResponse.ok(service.execute(training, ManagementAccess.userId(), operation));
    }

    @GetMapping("/supplemental-videos")
    public ApiResponse<?> supplementalVideos(@PathVariable long training) {
        return ApiResponse.ok(videos.supplementalVideos(training, ManagementAccess.userId()));
    }

    @GetMapping
    public ApiResponse<?> history(@PathVariable long training) {
        return ApiResponse.ok(service.history(training, ManagementAccess.userId()));
    }
}
