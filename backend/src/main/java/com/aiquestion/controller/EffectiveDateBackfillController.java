package com.aiquestion.controller;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.security.ManagementAccess;
import com.aiquestion.service.EffectiveDateBackfillService;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/management/maintenance/effective-dates")
public class EffectiveDateBackfillController {
    private final EffectiveDateBackfillService service;

    public EffectiveDateBackfillController(EffectiveDateBackfillService service) {
        this.service = service;
    }

    public record Request(List<EffectiveDateBackfillService.Entry> entries) {}
    public record Confirmation(String id) {}

    @PostMapping("/preview")
    public ApiResponse<EffectiveDateBackfillService.Preview> preview(@RequestBody Request request) {
        return ApiResponse.ok(service.preview(ManagementAccess.userId(), request.entries()));
    }

    @PostMapping("/execute")
    public ApiResponse<EffectiveDateBackfillService.Result> execute(@RequestBody Confirmation request) {
        return ApiResponse.ok(service.execute(ManagementAccess.userId(), request.id()));
    }
}
