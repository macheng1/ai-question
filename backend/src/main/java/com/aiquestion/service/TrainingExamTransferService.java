package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.BusinessTime;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.repository.RepositoryRows;
import com.aiquestion.repository.TrainingCorrectionRepository;
import com.aiquestion.repository.TrainingExamTransferRepository;
import com.aiquestion.repository.TrainingRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TrainingExamTransferService {
    private static final String CONFIRMATION = "确认迁移考试";
    private final TrainingExamTransferRepository transfers;
    private final TrainingCorrectionRepository operations;
    private final TrainingRepository trainings;
    private final TrainingAudienceService audience;
    private final AssessmentRosterService roster;
    private final PublicExamService publicExams;
    private final ObjectMapper json;

    public TrainingExamTransferService(TrainingExamTransferRepository transfers, TrainingCorrectionRepository operations,
            TrainingRepository trainings, TrainingAudienceService audience, AssessmentRosterService roster,
            PublicExamService publicExams, ObjectMapper json) {
        this.transfers = transfers;
        this.operations = operations;
        this.trainings = trainings;
        this.audience = audience;
        this.roster = roster;
        this.publicExams = publicExams;
        this.json = json;
    }

    public record Selection(long sourceId, long targetId) {}
    public record AttemptBlocker(long attemptId, Long employeeId, String name, long startedAt, boolean expired) {}
    public record CallbackBlocker(long taskId, long employeeId, String status) {}
    public record Impact(long sourceId, String sourceName, long targetId, String targetName, long examId, String examName,
                         String startAt, String endAt, int attempts, long activeAttempts, long pendingReview,
                         int historicalEmployees, int addedEmployees, int existingTargetEmployees, long unlinkedAttempts,
                         long sourceSessions, long targetSessions, long queuedCallbacks, long sentCallbacks, long failedCallbacks,
                         List<Long> addedEmployeeIds, List<Long> targetEmployeeIds,
                         long expiredAttempts, List<AttemptBlocker> blockingAttempts, List<CallbackBlocker> blockingCallbacks,
                         List<String> blockers) {}
    public record Preview(String id, long expiresAt, String confirmation, Impact impact) {}
    public record Result(String id, long appliedAt, Impact impact) {}
    private record SavedImpact(Impact impact, String fingerprint) {}
    private record Snapshot(Impact impact, int sourceVersion, Long copiedExam, long paper, boolean managed, String fingerprint) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Preview preview(long owner, Selection selection) {
        if (selection == null || selection.sourceId() <= 0 || selection.targetId() <= 0 || selection.sourceId() == selection.targetId())
            throw bad("请选择不同的源培训和目标培训");
        audience.lockAllocationOwner(owner);
        var snapshot = inspect(owner, selection, false);
        if (!snapshot.impact().blockers().isEmpty()) return new Preview(null, 0, CONFIRMATION, snapshot.impact());
        String id = UUID.randomUUID().toString();
        long expires = System.currentTimeMillis() + Duration.ofMinutes(10).toMillis();
        operations.insert(id, owner, selection.sourceId(), snapshot.impact().sourceName(), snapshot.sourceVersion(),
                "EXAM_MOVE", "迁移培训考试", encode(selection), encode(new SavedImpact(snapshot.impact(), snapshot.fingerprint())), expires);
        return new Preview(id, expires, CONFIRMATION, snapshot.impact());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Result execute(long owner, String id, String confirmation) {
        if (!CONFIRMATION.equals(confirmation)) throw bad("请输入正确的确认文字");
        audience.lockAllocationOwner(owner);
        var operation = transfers.lockOperation(owner, id);
        if (operation == null) throw new BusinessException(ErrorCode.NOT_FOUND, "迁移预览不存在");
        if (operation.get("result_json") != null) return decode(operation.get("result_json"), Result.class);
        if (RepositoryRows.longValue(operation, "expires_at") <= System.currentTimeMillis()) throw bad("预览已过期，请重新预览");
        var selection = decode(operation.get("request_json"), Selection.class);
        var snapshot = inspect(owner, selection, true);
        var impact = snapshot.impact();
        if (!impact.blockers().isEmpty()) throw bad(impact.blockers().get(0));
        var expected = decode(operation.get("impact_json"), SavedImpact.class);
        if (!snapshot.fingerprint().equals(expected.fingerprint()))
            throw bad("培训、学员或考试记录已变化，请重新预览");

        long source = selection.sourceId(), target = selection.targetId(), exam = impact.examId();
        var start = LocalDateTime.parse(impact.startAt());
        var end = LocalDateTime.parse(impact.endAt());
        var now = BusinessTime.now();
        if (!end.isAfter(now)) throw bad("目标培训已结束，请重新选择");
        String status = start.isAfter(now) ? "PUBLISHED" : "STARTED";
        if (transfers.detach(owner, source, exam) != 1 || transfers.attach(owner, target, exam, snapshot.copiedExam()) != 1)
            throw bad("培训考试关联已变化，请重新预览");
        transfers.keepSourceSessions(source, exam);
        transfers.linkTargetSessions(target, exam);
        if (transfers.addHistoricalAudience(owner, source, target, exam) != impact.addedEmployees())
            throw bad("历史学员名单已变化，请重新预览");
        transfers.syncUserScope(target);
        if (!snapshot.managed()) transfers.bindLegacyAudience(owner, target, snapshot.paper());
        transfers.schedule(owner, exam, epochMillis(start), epochMillis(end), status);

        var result = new Result(id, System.currentTimeMillis(), impact);
        operations.complete(id, encode(result));
        return result;
    }

    public List<Result> history(long owner) {
        return transfers.history(owner).stream().map(row -> decode(row, Result.class)).toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public int settleExpiredAttempts(long owner, long source, long task) {
        audience.lockAllocationOwner(owner);
        requireLinkedExam(owned(source, owner, false), task);
        if (transfers.exam(task, owner) == null) throw bad("源考试不存在或不属于本企业");
        roster.lockTask(task);
        requireLinkedExam(owned(source, owner, true), task);
        if (RepositoryRows.one(trainings.countAssessmentReferences(task)) != 1)
            throw bad("源考试被多个培训共用，无法在此结算");
        var expired = transfers.attempts(task, source).stream()
                .filter(row -> "IN_PROGRESS".equals(row.get("status")) && RepositoryRows.booleanValue(row, "expired"))
                .map(row -> RepositoryRows.longValue(row, "id")).toList();
        publicExams.finishOpenTaskAttempts(expired);
        return expired.size();
    }

    private static void requireLinkedExam(Map<String, Object> training, long task) {
        if (!Objects.equals(RepositoryRows.nullableLong(training.get("assessment_id")), task))
            throw bad("源培训的关联考试已变化，请重新预览");
    }

    private Snapshot inspect(long owner, Selection selection, boolean executing) {
        long source = selection.sourceId(), target = selection.targetId();
        Long examId = RepositoryRows.nullableLong(owned(source, owner, false).get("assessment_id"));
        owned(target, owner, false);
        if (examId == null) throw bad("源培训没有可迁移的考试");
        if (transfers.exam(examId, owner) == null) throw bad("源考试不存在或不属于本企业");
        // Match the task-before-training lock order used by exam entry.
        roster.lockTask(examId);
        var first = owned(Math.min(source, target), owner, true);
        var second = owned(Math.max(source, target), owner, true);
        var old = source < target ? first : second;
        var dest = source < target ? second : first;
        var exam = transfers.exam(examId, owner);
        if (!Objects.equals(examId, RepositoryRows.nullableLong(old.get("assessment_id"))) || exam == null)
            throw bad("源培训的关联考试已变化，请重新选择");
        var blockers = new ArrayList<String>();
        if (!"PUBLISHED".equals(old.get("publication_status"))) blockers.add("源培训尚未发布");
        if (!"PUBLISHED".equals(dest.get("publication_status"))) blockers.add("目标培训尚未发布");
        if (dest.get("assessment_id") != null || dest.get("copied_assessment_id") != null) blockers.add("目标培训已关联考试");
        if (RepositoryRows.one(trainings.countAssessmentReferences(examId)) != 1) blockers.add("源考试被多个培训共用");
        var copied = RepositoryRows.nullableLong(old.get("copied_assessment_id"));
        if (copied != null && !copied.equals(examId)) blockers.add("源培训的副本考试关联异常");
        var start = RepositoryRows.localDateTime(dest.get("start_at"));
        var end = RepositoryRows.localDateTime(dest.get("end_at"));
        if (start == null || end == null || !end.isAfter(start)) blockers.add("请先为目标培训设置有效的开始和结束时间");
        else if (!end.isAfter(BusinessTime.now())) blockers.add("目标培训已结束");

        var attempts = transfers.attempts(examId, source);
        var openAttempts = attempts.stream().filter(row -> "IN_PROGRESS".equals(row.get("status"))).toList();
        long expired = openAttempts.stream().filter(row -> RepositoryRows.booleanValue(row, "expired")).count();
        if (openAttempts.size() > expired) blockers.add("仍有学员正在答题，请等待交卷后重新预览");
        if (expired > 0) blockers.add("有未结算的超时答卷，请结算后重新预览");
        var targetEmployees = new HashSet<>(transfers.targetEmployees(target));
        var historical = new HashSet<>(transfers.historicalEmployees(examId, owner));
        var sessions = transfers.sessions(source, target, examId);
        var sourceStandalone = new HashSet<Long>();
        var sourceExam = new HashSet<Long>();
        for (var session : sessions) {
            Long employee = RepositoryRows.nullableLong(session.get("employee_id"));
            Long training = RepositoryRows.nullableLong(session.get("training_id"));
            Long task = RepositoryRows.nullableLong(session.get("task_id"));
            if (task != null) {
                if (employee != null) sourceExam.add(employee);
                if (!task.equals(examId) || training != null && training != source)
                    blockers.add("发现归属于其他培训或考试的学习记录");
            } else if (training != null && training == source && employee != null) sourceStandalone.add(employee);
        }
        if (sourceStandalone.stream().anyMatch(sourceExam::contains)) blockers.add("源培训存在需要合并的重复学习记录，请先核对记录");
        boolean managed = RepositoryRows.booleanValue(exam, "training_managed");
        long paper = RepositoryRows.longValue(exam, "paper_id");
        if (!managed) {
            int conflicts = transfers.paperConflicts(owner, source, target, examId, paper).size();
            if (conflicts > 0) blockers.add("有 " + conflicts + " 名学员在其他培训已有同一试卷的绑定或答卷");
        }
        var callbacks = transfers.callbacks(owner, source, target, examId, executing);
        var queued = callbacks.stream().filter(row -> "PENDING".equals(row.get("status")) || "PROCESSING".equals(row.get("status"))).toList();
        if (!queued.isEmpty()) blockers.add("受影响学员仍有排队或发送中的 HR 回传任务，请等待任务处理后重新预览");
        var additions = historical.stream().filter(employee -> !targetEmployees.contains(employee)).sorted().toList();
        var targetIds = targetEmployees.stream().sorted().toList();
        var impact = new Impact(source, RepositoryRows.string(old, "name"), target, RepositoryRows.string(dest, "name"),
                examId, RepositoryRows.string(exam, "name"), start == null ? null : start.toString(), end == null ? null : end.toString(),
                attempts.size(), openAttempts.size(), countStatus(attempts, "PENDING_REVIEW"), historical.size(),
                additions.size(), targetEmployees.size(),
                attempts.stream().filter(row -> !historical.contains(RepositoryRows.nullableLong(row.get("employee_id")))).count(),
                sessions.stream().filter(row -> row.get("task_id") != null).count(),
                sessions.stream().filter(row -> Objects.equals(RepositoryRows.nullableLong(row.get("training_id")), target)).count(),
                queued.size(), countStatus(callbacks, "SENT"),
                countStatus(callbacks, "FAILED"), additions.stream().limit(100).toList(), targetIds.stream().limit(100).toList(),
                expired, openAttempts.stream().limit(100).map(row -> new AttemptBlocker(RepositoryRows.longValue(row, "id"),
                    RepositoryRows.nullableLong(row.get("employee_id")), RepositoryRows.string(row, "candidate_name"),
                    RepositoryRows.longValue(row, "started_ms"), RepositoryRows.booleanValue(row, "expired"))).toList(),
                queued.stream().limit(100).map(row -> new CallbackBlocker(RepositoryRows.longValue(row, "id"),
                    RepositoryRows.longValue(row, "employee_id"), RepositoryRows.string(row, "status"))).toList(),
                blockers.stream().distinct().toList());
        String fingerprint = fingerprint(List.of(impact, exam, RepositoryRows.intValue(old, "version"),
                RepositoryRows.intValue(dest, "version"), attempts, targetIds,
                historical.stream().sorted().toList(), sessions, callbacks));
        return new Snapshot(impact, RepositoryRows.intValue(old, "version"), copied, paper, managed, fingerprint);
    }

    private Map<String, Object> owned(long id, long owner, boolean lock) {
        var rows = trainings.findById(id, lock);
        if (rows.isEmpty() || RepositoryRows.longValue(rows.get(0), "created_by") != owner)
            throw new BusinessException(ErrorCode.NOT_FOUND, "培训不存在");
        return rows.get(0);
    }

    private static long countStatus(List<Map<String, Object>> rows, String status) {
        return rows.stream().filter(row -> status.equals(row.get("status"))).count();
    }

    private static long epochMillis(LocalDateTime date) {
        return date.atZone(BusinessTime.ZONE).toInstant().toEpochMilli();
    }

    private String fingerprint(Object value) {
        try {
            byte[] data = json.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).writeValueAsBytes(value);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (JsonProcessingException | NoSuchAlgorithmException e) { throw new IllegalStateException("无法生成迁移预览", e); }
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("无法保存迁移记录", e); }
    }

    private <T> T decode(Object value, Class<T> type) {
        try { return json.readValue(value.toString(), type); }
        catch (JsonProcessingException e) { throw new IllegalStateException("无法读取迁移记录", e); }
    }

    private static BusinessException bad(String message) { return new BusinessException(ErrorCode.BAD_REQUEST, message); }
}
