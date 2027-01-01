package com.aiquestion.controller;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.security.ManagementAccess;
import com.aiquestion.service.TrainingExamTransferService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/management/maintenance/exam-transfers")
public class TrainingExamTransferController {
    private final TrainingExamTransferService service;

    public TrainingExamTransferController(TrainingExamTransferService service) {
        this.service = service;
    }

    @PostMapping("/preview")
    public ApiResponse<TrainingExamTransferService.Preview> preview(@RequestBody TrainingExamTransferService.Selection selection) {
        return ApiResponse.ok(service.preview(ManagementAccess.userId(), selection));
    }

    public record Confirmation(String confirmation) {}
    public record SettleRequest(long sourceId, long examId) {}

    @PostMapping("/settle-expired")
    public ApiResponse<Integer> settleExpired(@RequestBody SettleRequest request) {
        return ApiResponse.ok(service.settleExpiredAttempts(ManagementAccess.userId(), request.sourceId(), request.examId()));
    }

    @PostMapping("/{id}/execute")
    public ApiResponse<TrainingExamTransferService.Result> execute(@PathVariable String id, @RequestBody Confirmation request) {
        return ApiResponse.ok(service.execute(ManagementAccess.userId(), id, request.confirmation()));
    }

    @GetMapping
    public ApiResponse<List<TrainingExamTransferService.Result>> history() {
        return ApiResponse.ok(service.history(ManagementAccess.userId()));
    }
}
