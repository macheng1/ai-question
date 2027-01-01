package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.repository.*;
import com.aiquestion.service.TrainingRecoveryEvidence.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static com.aiquestion.repository.RepositoryRows.*;

/** Recover a documented completion after a single-video replacement without inventing playback events. */
@Service
public class TrainingRecoveryService {
    /** An explicitly attested runtime for the original video, never a learner's playback position. */
    public record DurationInput(long oldVideoId, double seconds, String source) {}
    public record Totals(int historicalCount, double historicalSeconds, int estimatedCount,
                         double estimatedSeconds, int statusOnlyCount) {}
    public record Row(long employeeId, String name, String status, String detail, Long confirmedAt, Long submittedAt,
                      double currentSeconds, Double historicalSeconds, Double estimatedSeconds) {}
    public record Preview(String id, long expiresAt, String trainingName, long oldVideoId, long currentVideoId,
                          long deletedAt, String source, int recoverable, int skipped, int review, List<Row> rows,
                          String fingerprint, DurationInput duration, Double suggestedDurationSeconds,
                          int durationCandidateCount, Totals totals) {}
    public record Result(int restored, int withHours, long oldVideoId, long currentVideoId,
                         DurationInput duration, Totals totals, int previousVersion) {}

    private record Course(String name, int version, Long exam, long video, boolean sharedExam) {}
    private record Session(long employee, long session, Long assigned, Long started, Long confirmed, Long submitted, double seconds,
                           boolean finished, boolean exempt, boolean recovered, boolean conflict, String missingOperation) {}
    // Keep historical and estimated seconds distinct in the persisted, per-session audit trail.
    private record Action(Session before, long completedAt, Double seconds, String basis, Double estimatedSeconds) {
        Double amount() { return seconds != null ? seconds : estimatedSeconds; }
    }
    private record Plan(Course course, List<Deletion> chain, List<Action> actions, DurationInput duration) {}
    private record Prior(Map<Key, Double> seconds, Set<Key> creditedCurrent, Set<Double> durations) {
        Double suggestion() { return durations.size() == 1 ? durations.iterator().next() : null; }
    }

    private final TrainingRecoveryRepository repository;
    private final TrainingCorrectionRepository operations;
    private final TrainingRepository trainings;
    private final TrainingCopyRepository exams;
    private final TrainingAudienceService audience;
    private final TrainingRecoveryEvidence logs;
    private final TrainingRecoveryFile archive;
    private final ObjectMapper json;

    public TrainingRecoveryService(TrainingRecoveryRepository repository, TrainingCorrectionRepository operations,
            TrainingRepository trainings, TrainingCopyRepository exams, TrainingAudienceService audience,
            TrainingRecoveryEvidence logs, TrainingRecoveryFile archive, ObjectMapper json) {
        this.repository = repository;
        this.operations = operations;
        this.trainings = trainings;
        this.exams = exams;
        this.audience = audience;
        this.logs = logs;
        this.archive = archive;
        this.json = json;
    }

    /** Read only, including when there are eligible rows. No token usable by execute is issued. */
    public Preview estimate(long training, long owner, String reason, DurationInput duration) {
        return evaluate(training, owner, reason, duration, null, false);
    }

    public Preview preview(long training, long owner, String reason) {
        return preview(training, owner, reason, null, null);
    }

    public Preview preview(long training, long owner, String reason, DurationInput duration, String fingerprint) {
        if (duration != null && (fingerprint == null || fingerprint.isBlank())) throw bad("请先预览原视频时长补录范围");
        return evaluate(training, owner, reason, duration, fingerprint, true);
    }

    private Preview evaluate(long training, long owner, String reason, DurationInput input,
                             String expectedFingerprint, boolean prepare) {
        if (reason == null || reason.isBlank() || reason.length() > 300) throw bad("请填写恢复原因，最多 300 字");
        Course course = course(owner, training, false);
        // Never keep a DB connection or a write lock while walking the log archive.
        Evidence evidence = archive.merge(owner, training, course.video(), logs.scan(owner, training, course.video()));
        if (evidence.deletions().isEmpty()) throw bad("没有找到可核实的删除和重传记录，请核对培训和历史日志保留范围");
        if (!course.equals(course(owner, training, false))) throw changed();
        Deletion first = evidence.deletions().get(0);
        var prior = corrections(training, first, course.video());
        DurationInput duration = validateDuration(input, first, prior);
        var rows = new ArrayList<Row>();
        var actions = new ArrayList<Action>();
        var recipients = new HashSet<Long>();
        int review = 0, candidates = 0;
        for (var data : repository.learners(training, course.video(), first.oldVideoId(), false)) {
            Session s = session(data);
            if (s.employee() <= 0 || !recipients.add(s.employee())) throw bad("培训名单存在重复或无效学员，请人工核实");
            // RequiredTrainingAssignment can create an audience row with no assigned_at.
            // In that case the existing, tenant-scoped session must have started before the evidence.
            Long lowerBound = s.assigned() != null ? s.assigned() : s.started();
            var key = new Key(s.employee(), s.session(), first.oldVideoId());
            var bySession = new Key(0, s.session(), first.oldVideoId());
            Double observed = max(evidence.seconds().get(key), evidence.seconds().get(bySession));
            Double credit = prior.seconds().get(key);
            Double seconds = max(observed, credit);
            Long loggedAt = max(evidence.completedAt().get(key), evidence.completedAt().get(bySession));
            Long completed = s.confirmed() != null ? s.confirmed() : loggedAt;
            Double partial = max(evidence.previewSeconds().get(key), evidence.previewSeconds().get(bySession));
            Double estimated = null;
            // Previously restored status may be supplemented once. Require the same applied operation,
            // video pair, exemption and original completion, then rerun all remaining checks.
            boolean fillOnly = s.missingOperation() != null && s.exempt() && s.confirmed() != null && !s.finished();
            String status, detail;
            if (!fillOnly && (s.recovered() || s.exempt() || s.finished())) {
                status = "SKIP";
                detail = s.recovered() ? "该会话已恢复" : s.exempt() ? "当前视频已免修" : "当前视频已学完";
            } else if (s.conflict() || prior.creditedCurrent().contains(new Key(s.employee(), s.session(), course.video()))) {
                status = "REVIEW";
                detail = s.conflict() ? "同一学员存在多个学习会话" : "当前视频已有补录，需排除重复计时";
            } else if (s.session() <= 0 || (s.assigned() != null && s.assigned() >= first.deletedAt())) {
                status = "SKIP";
                detail = s.session() <= 0 ? "没有原学习会话" : "删除后才分配培训";
            } else if (completed == null || course.sharedExam() && (loggedAt == null || s.confirmed() == null)
                    || partial != null && loggedAt == null) {
                status = "REVIEW";
                detail = partial != null ? "有未完成快照，学时仅供核对"
                        : course.sharedExam() ? "共用考试，无法单独确认本培训的历史完成状态" : "缺少本培训的历史完成凭据";
            } else if (!beforeDeletion(completed, lowerBound, first)
                    || loggedAt != null && !beforeDeletion(loggedAt, lowerBound, first)) {
                status = "REVIEW";
                detail = "完成时间与分配或删除时间不符";
            } else if (course.exam() != null && !beforeDeletion(s.submitted(), lowerBound, first)) {
                status = "REVIEW";
                detail = "缺少删除前的有效交卷记录";
            } else {
                if (seconds == null) candidates++;
                if (fillOnly && seconds == null && duration == null) {
                    status = "SKIP";
                    detail = "已恢复状态，可按原视频时长补录";
                } else {
                    status = "READY";
                    detail = fillOnly ? "仅补学时，保留已恢复状态"
                            : s.confirmed() == null ? "原视频完成快照" : "原学习完成记录";
                    if (course.exam() != null) detail += "、交卷记录";
                    if (seconds != null) {
                        detail += credit != null && credit.equals(seconds) ? "。学时取自补录记录" : "。学时取自删除前快照";
                    } else if (duration != null) {
                        estimated = Math.max(0d, duration.seconds() - s.seconds());
                        detail += estimated > 0 ? "。按原视频时长折算，扣除当前视频已计学时" : "。当前视频学时已足额，不增加学时";
                    } else {
                        detail += "。仅恢复状态，学时未知";
                    }
                    actions.add(new Action(s, completed, seconds, detail, estimated));
                }
            }
            if ("REVIEW".equals(status)) review++;
            Double shown = "READY".equals(status) ? seconds : max(seconds, partial);
            rows.add(new Row(s.employee(), string(data,"name"), status, detail, completed, s.submitted(),
                    s.seconds(), shown, estimated));
        }
        long expires = System.currentTimeMillis() + 600_000;
        var plan = new Plan(course, evidence.deletions(), actions, duration);
        var impact = summary(plan);
        // Rebuild after the operator confirms. Do not accept a recipient list or per-person amount from the client.
        String fingerprint = fingerprint(List.of(owner, training, reason.strip(), plan, rows, prior.durations().stream().sorted().toList()));
        if (expectedFingerprint != null && !fingerprint.equals(expectedFingerprint)) throw changed();
        String id = null;
        if (prepare && !actions.isEmpty()) {
            id = UUID.randomUUID().toString();
            operations.insert(id, owner, training, course.name(), course.version(), "RECOVERY", reason.strip(),
                    encode(plan), encode(impact), expires);
        }
        String source = "核实到 " + evidence.deletions().size() + " 次视频更换。以首次删除前的记录为准，同一会话取最大历史学时。";
        if (prior.durations().size() > 1) source += "原视频时长记录冲突，需人工核实。";
        return new Preview(id, expires, course.name(), first.oldVideoId(), course.video(), first.deletedAt(),
                source, actions.size(), rows.size() - actions.size() - review, review, rows,
                fingerprint, duration, prior.suggestion(), candidates, impact.totals());
    }

    private static DurationInput validateDuration(DurationInput input, Deletion first, Prior prior) {
        if (input == null) return null;
        if (input.oldVideoId() != first.oldVideoId()) throw bad("旧视频与首次删除记录不一致，请重新预览");
        if (!Double.isFinite(input.seconds()) || input.seconds() <= 0 || input.seconds() > 86400
                || BigDecimal.valueOf(input.seconds()).stripTrailingZeros().scale() > 3)
            throw bad("原视频时长应大于 0 秒且不超过 86400 秒，最多 3 位小数");
        if (input.source() == null || input.source().isBlank() || input.source().length() > 200)
            throw bad("请填写原视频时长来源，最多 200 字");
        if (prior.durations().size() > 1) throw bad("同一旧视频的历史时长记录冲突，请先人工核对");
        if (prior.suggestion() != null && prior.suggestion() != input.seconds())
            throw bad("输入的原视频时长与历史补录审计不一致，请核对");
        return new DurationInput(first.oldVideoId(), input.seconds(), input.source().strip());
    }

    private String fingerprint(Object scope) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(encode(scope).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Result execute(long training, long owner, String id) {
        if (id == null || !id.matches("[0-9a-f-]{36}")) throw bad("无效的恢复预览");
        audience.lockAllocationOwner(owner);
        var op = operations.lockRecovery(id, owner, training);
        if (op == null) throw new BusinessException(ErrorCode.NOT_FOUND, "恢复预览不存在");
        if (op.get("result_json") != null) return decode(op.get("result_json"), Result.class);
        if (longValue(op, "expires_at") <= System.currentTimeMillis()) throw bad("预览已过期，请重新预览");
        var plan = decode(op.get("request_json"), Plan.class);
        var course = plan.course();
        if (plan.actions().isEmpty() || plan.chain().isEmpty() || intValue(op, "training_version") != course.version())
            throw changed();
        // Same order as exam entry and other correction operations.
        if (course.exam() != null && exams.lockOwnedAssessment(course.exam(), owner).isEmpty()) throw changed();
        if (!course.equals(course(owner, training, true))) throw changed();
        long original = plan.chain().get(0).oldVideoId();
        var actual = new HashMap<Long, Session>();
        for (var row : repository.learners(training, course.video(), original, true)) {
            var session = session(row);
            if (actual.put(session.employee(), session) != null) throw changed();
        }
        for (var action : plan.actions()) {
            var before = action.before();
            if (!before.equals(actual.remove(before.employee()))) throw changed();
        }
        if (longValue(op, "expires_at") <= System.currentTimeMillis()) throw changed();
        for (var action : plan.actions()) {
            var before = action.before();
            if (before.missingOperation() != null) {
                if (action.amount() == null
                        || repository.fillMissing(training, before.employee(), before.session(), original, course.video(),
                                action.amount(), id, before.missingOperation()) != 1) throw changed();
                continue;
            }
            if (before.confirmed() == null && repository.confirm(before.session(), before.employee(), action.completedAt()) != 1)
                throw changed();
            if (repository.exempt(course.video(), before.employee()) != 1
                    || repository.credit(training, before.employee(), before.session(), plan.chain().get(0).oldVideoId(),
                            course.video(), action.amount(), id) != 1) throw changed();
        }
        if (trainings.bumpVersion(training) != 1) throw changed();
        Result result = summary(plan);
        operations.complete(id, encode(result));
        return result;
    }

    private Course course(long owner, long training, boolean lock) {
        var row = repository.training(owner, training, lock);
        if (row == null) throw new BusinessException(ErrorCode.NOT_FOUND, "培训不存在");
        if (!"PUBLISHED".equals(row.get("publicationStatus")) || intValue(row,"videoCount") != 1
                || intValue(row,"materialCount") != 0 || longValue(row,"videoId") <= 0)
            throw bad("仅支持已发布、只有一个视频且没有其他材料的培训");
        return new Course(string(row,"name"), intValue(row,"version"), nullableLong(row.get("assessmentId")),
                longValue(row,"videoId"), intValue(row,"otherLinkedTrainings") > 0);
    }

    private static Session session(Map<String,Object> row) {
        return new Session(longValue(row,"employeeId"), longValue(row,"sessionId"), nullableLong(row.get("assignedAt")),
                nullableLong(row.get("startedAt")), nullableLong(row.get("confirmedAt")), nullableLong(row.get("submittedAt")),
                row.get("currentSeconds") instanceof Number n ? n.doubleValue() : 0d,
                booleanValue(row,"currentCompleted"), booleanValue(row,"exempt"), booleanValue(row,"recovered"),
                booleanValue(row,"sessionConflict"), string(row,"missingOperation"));
    }

    private Prior corrections(long training, Deletion first, long currentVideo) {
        var seconds = new HashMap<Key, Double>();
        var creditedCurrent = new HashSet<Key>();
        var durations = new HashSet<Double>();
        for (var record : repository.corrections(training)) {
            var result = decode(record.get("resultJson"), JsonNode.class);
            long video = result.path("videoId").asLong();
            long applied = longValue(record, "appliedAt");
            // Only an applied VIDEO_HOURS correction stores the verified runtime of the actual media.
            // An individual's maximum studied seconds is not a reliable measure of runtime.
            var runtime = result.path("duration");
            if (video == first.oldVideoId() && applied > 0 && applied < first.deletedAt() && runtime.isNumber()
                    && runtime.asDouble() >= 0.001 && runtime.asDouble() <= 86400)
                durations.add(runtime.decimalValue().setScale(3, RoundingMode.HALF_UP).doubleValue());
            for (var item : result.path("credits")) {
                var key = new Key(item.path("employeeId").asLong(), item.path("sessionId").asLong(), video);
                if (video == currentVideo && item.path("added").asDouble() > 0) creditedCurrent.add(key);
                double after = item.path("after").asDouble();
                if (video == first.oldVideoId() && applied > 0 && applied < first.deletedAt()
                        && after > 0 && after <= 86400) seconds.merge(key, after, Math::max);
            }
        }
        return new Prior(seconds, creditedCurrent, durations);
    }

    // Log timestamps are recorded when the HTTP response finishes. Keep borderline writes for manual review.
    private static boolean beforeDeletion(Long at, Long assigned, Deletion first) {
        return at != null && at > 0 && assigned != null && assigned <= at && at < first.deletedAt() - 60_000;
    }

    private static Result summary(Plan plan) {
        int historical = 0, estimated = 0;
        double historySeconds = 0, estimatedSeconds = 0;
        for (var action : plan.actions()) {
            if (action.seconds() != null) {
                historical++;
                historySeconds += action.seconds();
            } else if (action.estimatedSeconds() != null && action.estimatedSeconds() > 0) {
                estimated++;
                estimatedSeconds += action.estimatedSeconds();
            }
        }
        var totals = new Totals(historical, historySeconds, estimated, estimatedSeconds,
                plan.actions().size() - historical - estimated);
        return new Result(plan.actions().size(), historical + estimated,
                plan.chain().get(0).oldVideoId(), plan.course().video(), plan.duration(), totals, plan.course().version());
    }

    private static <T extends Comparable<T>> T max(T a, T b) {
        return a == null || b != null && a.compareTo(b) < 0 ? b : a;
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("无法保存恢复预览", ex); }
    }

    private <T> T decode(Object value, Class<T> type) {
        try { return json.readValue(value.toString(), type); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("无法读取恢复记录", ex); }
    }

    private static BusinessException changed() { return bad("培训、学员或进度已发生变化，请重新预览"); }
    private static BusinessException bad(String message) { return new BusinessException(ErrorCode.BAD_REQUEST, message); }
}
