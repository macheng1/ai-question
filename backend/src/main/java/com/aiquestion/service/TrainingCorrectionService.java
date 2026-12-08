package com.aiquestion.service;

import com.aiquestion.common.*;
import com.aiquestion.repository.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TrainingCorrectionService {
    public enum Kind { SCOPE, VIDEO, VIDEO_HOURS, TIME }
    public record Change(Kind kind, String reason, Integer version, TrainingAudienceService.Scope scope,
                         LocalDateTime startAt, LocalDateTime endAt, boolean syncExam, String uploadId, Long videoId) {}
    public record Preview(String id, long expiresAt, Object impact) {}

    private final TrainingCorrectionRepository operations;
    private final TrainingRepository trainings;
    private final TrainingCopyRepository exams;
    private final TrainingAudienceService audience;
    private final TrainingScopeCorrection scopes;
    private final TrainingVideoCorrection videos;
    private final TrainingTimeCorrection times;
    private final ObjectMapper json;

    public TrainingCorrectionService(TrainingCorrectionRepository operations, TrainingRepository trainings,
            TrainingCopyRepository exams, TrainingAudienceService audience, TrainingScopeCorrection scopes,
            TrainingVideoCorrection videos, TrainingTimeCorrection times, ObjectMapper json) {
        this.operations = operations;
        this.trainings = trainings;
        this.exams = exams;
        this.audience = audience;
        this.scopes = scopes;
        this.videos = videos;
        this.times = times;
        this.json = json;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Preview preview(long training, long owner, Change change) {
        if (change == null || change.kind() == null || change.reason() == null || change.reason().isBlank()
                || change.reason().length() > 300 || change.version() == null) throw bad("请填写修改原因并刷新培训信息");
        audience.lockAllocationOwner(owner);
        var row = lockActive(training, owner, change.version());
        Object impact = impact(training, owner, change);
        String id = UUID.randomUUID().toString();
        long expires = System.currentTimeMillis() + 600_000;
        operations.insert(id, owner, training, row.get("name").toString(), change.version(), change.kind().name(),
                change.reason().trim(), encode(change), encode(impact), expires);
        return new Preview(id, expires, impact);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public JsonNode execute(long training, long owner, String id) {
        audience.lockAllocationOwner(owner);
        var operation = operations.lock(id, owner, training);
        if (operation == null) throw new BusinessException(ErrorCode.NOT_FOUND, "纠错预览不存在");
        // A retry after a lost response must succeed even when this operation ended the training or consumed its upload.
        if (operation.get("result_json") != null) return decode(operation.get("result_json"), JsonNode.class);
        if (RepositoryRows.longValue(operation, "expires_at") <= System.currentTimeMillis()) throw bad("预览已过期，请重新预览");
        Change change = decode(operation.get("request_json"), Change.class);
        lockActive(training, owner, change.version());
        JsonNode expected = decode(operation.get("impact_json"), JsonNode.class);
        if (!expected.equals(decode(encode(impact(training, owner, change)), JsonNode.class)))
            throw bad("影响范围已变化，请重新预览");
        Object result = switch (change.kind()) {
            case SCOPE -> scopes.apply(training, owner, change.scope());
            case VIDEO_HOURS -> videos.creditHours(training, owner, change.videoId(), true);
            case VIDEO -> videos.apply(training, owner, change.uploadId());
            case TIME -> times.apply(training, owner, change.startAt(), change.endAt(), change.syncExam());
        };
        // A learner may finish between preview and apply. Roll back if the actual recipients differ.
        JsonNode applied = decode(encode(result), JsonNode.class);
        if (change.kind() == Kind.VIDEO) ((com.fasterxml.jackson.databind.node.ObjectNode) applied).remove("videoId");
        JsonNode expectedResult = change.kind() == Kind.SCOPE ? expected.get("counts") : expected;
        if (!expectedResult.equals(applied)) throw bad("影响范围已变化，请重新预览");
        trainings.bumpVersion(training);
        operations.complete(id, encode(result));
        return json.valueToTree(result);
    }

    private Map<String,Object> lockActive(long training, long owner, int version) {
        var initial = owned(training, owner, false);
        Long exam = RepositoryRows.nullableLong(initial.get("assessment_id"));
        // Exam entry takes the task lock before the training lock. Keep the same order during corrections.
        if (exam != null && exams.lockOwnedAssessment(exam, owner).isEmpty()) throw bad("关联考试已变化，请刷新");
        var row = owned(training, owner, true);
        if (!Objects.equals(exam, RepositoryRows.nullableLong(row.get("assessment_id"))) ||
                RepositoryRows.intValue(row, "version") != version) throw bad("培训已修改，请刷新后重新预览");
        var start = RepositoryRows.localDateTime(row.get("start_at"));
        var end = RepositoryRows.localDateTime(row.get("end_at"));
        var now = BusinessTime.now();
        if (!"PUBLISHED".equals(row.get("publication_status")) || start != null && start.isAfter(now)
                || end != null && !end.isAfter(now)) throw bad("仅可纠正进行中的培训");
        return row;
    }

    private Map<String,Object> owned(long training, long owner, boolean lock) {
        var rows = trainings.findById(training, lock);
        if (rows.isEmpty() || RepositoryRows.longValue(rows.get(0), "created_by") != owner)
            throw new BusinessException(ErrorCode.NOT_FOUND, "培训不存在");
        return rows.get(0);
    }

    private Object impact(long training, long owner, Change change) {
        return switch (change.kind()) {
            case SCOPE -> {
                var counts = scopes.preview(training, owner, change.scope());
                yield Map.of("counts", counts, "before", audience.get(training, owner), "after", change.scope());
            }
            case TIME -> times.preview(training, owner, change.startAt(), change.endAt(), change.syncExam());
            case VIDEO_HOURS -> videos.creditHours(training, owner, change.videoId(), false);
            case VIDEO -> videos.preview(training, owner, change.uploadId());
        };
    }

    public List<Map<String,Object>> history(long training, long owner) {
        owned(training, owner, false);
        var rows = operations.history(owner, training);
        for (var row : rows) row.put("impact", decode(row.remove("impactJson"), JsonNode.class));
        return rows;
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("无法保存纠错记录", ex); }
    }
    private <T> T decode(Object value, Class<T> type) {
        try { return json.readValue(value.toString(), type); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("无法读取纠错记录", ex); }
    }
    private static BusinessException bad(String message) { return new BusinessException(ErrorCode.BAD_REQUEST, message); }
}
