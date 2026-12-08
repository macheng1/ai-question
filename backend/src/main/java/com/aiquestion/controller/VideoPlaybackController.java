package com.aiquestion.controller;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.common.BackendLogContext;
import com.aiquestion.common.VideoLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.security.LearnerAccess;
import com.aiquestion.security.VideoPlaybackTickets;
import com.aiquestion.security.VideoPlaybackTickets.Source;
import jakarta.servlet.http.HttpServletRequest;
import com.aiquestion.service.*;
import java.io.IOException;
import java.util.List;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourceRegion;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRange;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class VideoPlaybackController {
    static final long MAX_RANGE_CHUNK_BYTES = 2L * 1024 * 1024;
    private static final Logger log = LoggerFactory.getLogger(VideoPlaybackController.class);
    private final AccountService accounts;
    private final TrainingReviewService review;
    private final TrainingService trainings;
    private final CandidateLearningService learning;
    private final VideoPlaybackTickets tickets;
    private final TrainingVideoStorage storage;

    public VideoPlaybackController(AccountService accounts, TrainingReviewService review, TrainingService trainings,
            CandidateLearningService learning, VideoPlaybackTickets tickets, TrainingVideoStorage storage) {
        this.accounts = accounts;
        this.review = review;
        this.trainings = trainings;
        this.learning = learning;
        this.tickets = tickets;
        this.storage = storage;
    }

    @PostMapping("/trainings/{id}/videos/{video}/playback")
    public ApiResponse<String> preview(@PathVariable long id, @PathVariable long video,
            @RequestHeader("Authorization") String auth) {
        trainings.get(id, accounts.requireAdministrator(auth).accountId());
        trainings.video(id, video);
        return ApiResponse.ok(tickets.issue(id, video, Source.ADMIN_PREVIEW));
    }

    @PostMapping("/learner/trainings/{id}/review/videos/{video}/playback")
    public ApiResponse<String> review(@PathVariable long id, @PathVariable long video,
            @RequestHeader("Authorization") String auth) {
        review.video(accounts.requireEmployee(auth), id, video);
        return ApiResponse.ok(tickets.issue(id, video, Source.LEARNER_REVIEW));
    }

    public record Session(String token) {}

    @PostMapping("/public/{kind:courses|exams}/{id}/learning/videos/{video}/playback")
    public ApiResponse<String> learning(@PathVariable String kind, @PathVariable long id, @PathVariable long video,
            @RequestBody Session session, @RequestAttribute(LearnerAccess.PROFILE) AccountService.Profile employee) {
        if (id <= 0) throw new BusinessException(ErrorCode.BAD_REQUEST);
        var row = learning.video(kind.equals("courses") ? -id : id, video, session.token());
        if (((Number) row.get("employee_id")).longValue() != employee.userId())
            throw new BusinessException(ErrorCode.FORBIDDEN);
        return ApiResponse.ok(tickets.issue(((Number) row.get("training_id")).longValue(), video,
            kind.equals("courses") ? Source.COURSE_LEARNING : Source.EXAM_LEARNING));
    }

    public record PlayerError(String ticket, int code, String detail, double position, int readyState,
                              int networkState, boolean online, long occurredAt, Double bufferedAheadSeconds, Boolean paused) {}

    @PostMapping("/video-playback/{video}/errors")
    public ResponseEntity<Void> playerError(@PathVariable long video, @RequestBody PlayerError error) {
        if (error.ticket() == null || error.ticket().length() > 4096 || error.code() < 0 || error.code() > 4
                || !Double.isFinite(error.position()) || error.position() < 0
                || error.readyState() < 0 || error.readyState() > 4 || error.networkState() < 0 || error.networkState() > 3
                || (error.bufferedAheadSeconds() != null && (!Double.isFinite(error.bufferedAheadSeconds()) || error.bufferedAheadSeconds() < 0))
                || error.occurredAt() <= 0 || (error.detail() != null && !error.detail().matches("[A-Z_]{1,48}"))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        var grant = tickets.verify(video, error.ticket());
        var row = trainings.video(grant.training(), video);
        if (row.get("log_owner_id") instanceof Number owner) {
            BackendLogContext.bind(owner.longValue());
            String reason = switch (error.code()) {
                case 1 -> "aborted";
                case 2 -> "network";
                case 3 -> "decode";
                case 4 -> "source_not_supported";
                default -> "PLAYBACK_STALLED".equals(error.detail()) ? "stalled" : "unknown";
            };
            boolean lifecycle = error.code() == 0 && error.detail() != null && switch (error.detail()) {
                case "PLAY_REQUESTED", "PLAYING", "PROGRESS_SAVE_BLOCKED", "PLAY_REJECTED", "RESYNC_FAILED" -> true;
                default -> false;
            };
            var entry = lifecycle && ("PLAYING".equals(error.detail()) || "PLAY_REQUESTED".equals(error.detail()))
                    ? log.atInfo() : log.atWarn();
            entry.log("video event={} training={} video={} source={} playbackRef={} reason={} code={} detail={} position={} readyState={} networkState={} online={} clientTimeMs={} bufferedAheadSeconds={} paused={}",
                    lifecycle ? "player_state" : "player_error", grant.training(), video, grant.source(), VideoLog.id(error.ticket()), lifecycle ? error.detail() : reason, error.code(),
                    error.detail(), error.position(), error.readyState(), error.networkState(), error.online(), error.occurredAt(), error.bufferedAheadSeconds(), error.paused());
        }
        return ResponseEntity.noContent().build();
    }

    @GetMapping(value = "/video-playback/{video}", headers = "!" + HttpHeaders.RANGE)
    public ResponseEntity<Resource> content(@PathVariable long video, @RequestParam String ticket, HttpServletRequest request) {
        ResponseEntity<Resource> full = loadVideo(video, ticket, request);
        HttpHeaders headers = new HttpHeaders();
        headers.putAll(full.getHeaders());
        headers.set(HttpHeaders.ACCEPT_RANGES, "bytes");
        return ResponseEntity.status(full.getStatusCode()).headers(headers).body(full.getBody());
    }

    @GetMapping(value = "/video-playback/{video}", headers = HttpHeaders.RANGE)
    public ResponseEntity<ResourceRegion> contentRange(@PathVariable long video, @RequestParam String ticket,
            @RequestHeader(HttpHeaders.RANGE) String rangeHeader, HttpServletRequest request) {
        ResponseEntity<Resource> full = loadVideo(video, ticket, request);
        Resource resource = full.getBody();
        HttpHeaders headers = new HttpHeaders();
        headers.putAll(full.getHeaders());
        headers.set(HttpHeaders.ACCEPT_RANGES, "bytes");
        if (resource == null) {
            return ResponseEntity.status(full.getStatusCode()).headers(headers).build();
        }
        long contentLength;
        try {
            contentLength = resource.contentLength();
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "视频读取失败，请重试");
        }
        if (contentLength <= 0) {
            return rangeNotSatisfiable(headers, Math.max(contentLength, 0));
        }
        List<HttpRange> ranges;
        try {
            ranges = HttpRange.parseRanges(rangeHeader);
        } catch (IllegalArgumentException ex) {
            return rangeNotSatisfiable(headers, contentLength);
        }
        if (ranges.isEmpty()) {
            return rangeNotSatisfiable(headers, contentLength);
        }
        HttpRange range = ranges.get(0);
        long start = range.getRangeStart(contentLength);
        long end = range.getRangeEnd(contentLength);
        if (start < 0 || start >= contentLength || start > end) {
            return rangeNotSatisfiable(headers, contentLength);
        }
        long length = Math.min(end - start + 1, MAX_RANGE_CHUNK_BYTES);
        return ResponseEntity.status(HttpStatus.PARTIAL_CONTENT)
                .headers(headers)
                .body(new ResourceRegion(resource, start, length));
    }

    private ResponseEntity<Resource> loadVideo(long video, String ticket, HttpServletRequest request) {
        var grant = tickets.verify(video, ticket);
        request.setAttribute("videoPlaybackSource", grant.source());
        var row = trainings.video(grant.training(), video);
        if (row.get("log_owner_id") instanceof Number owner) com.aiquestion.common.BackendLogContext.bind(owner.longValue());
        return storage.content(row);
    }

    private ResponseEntity<ResourceRegion> rangeNotSatisfiable(HttpHeaders headers, long contentLength) {
        headers.set(HttpHeaders.CONTENT_RANGE, "bytes */" + contentLength);
        return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE).headers(headers).build();
    }
}
