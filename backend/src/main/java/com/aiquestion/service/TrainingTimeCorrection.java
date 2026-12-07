package com.aiquestion.service;

import static com.aiquestion.repository.RepositoryRows.*;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.BusinessTime;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.repository.DashboardRepository;
import com.aiquestion.repository.TrainingTimeCorrectionRepository;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;

/** Called within the correction transaction, after the owner, exam and training locks are held. */
@Service
public class TrainingTimeCorrection {
    private final TrainingTimeCorrectionRepository schedules;
    private final DashboardRepository dashboard;

    public TrainingTimeCorrection(TrainingTimeCorrectionRepository schedules, DashboardRepository dashboard) {
        this.schedules = schedules;
        this.dashboard = dashboard;
    }

    public Map<String,Object> preview(long trainingId, long owner, LocalDateTime startAt, LocalDateTime endAt, boolean syncExam) {
        return evaluate(trainingId, owner, startAt, endAt, syncExam, false);
    }

    public Map<String,Object> apply(long trainingId, long owner, LocalDateTime startAt, LocalDateTime endAt, boolean syncExam) {
        return evaluate(trainingId, owner, startAt, endAt, syncExam, true);
    }

    private Map<String,Object> evaluate(long id, long owner, LocalDateTime start, LocalDateTime end, boolean sync,
                                        boolean write) {
        start = millis(start);
        end = millis(end);
        if (start == null || end == null || !end.isAfter(start)) throw invalid("培训结束时间必须晚于开始时间");
        if (start.getYear() < 1000 || end.getYear() > 9999)
            throw invalid("培训日期超出可保存范围（1000 至 9999 年）");
        // assessment_task uses MySQL TIMESTAMP(3), unlike the training DATETIME(3) columns.
        if (sync && (epochMillis(start) < 1000L || epochMillis(end) > 2147483647499L))
            throw invalid("关联考试时间超出数据库支持的日期范围（1970 至 2038 年）");
        var row = schedules.schedule(id, owner);
        if (row == null) throw new BusinessException(ErrorCode.NOT_FOUND, "培训不存在");
        Long exam = nullableLong(row.get("assessmentId"));
        if (exam != null && row.get("ownedExamId") == null) throw invalid("关联考试归属异常，请检查考试关联");
        if (exam == null && sync) throw invalid("本培训未关联考试，无法同步考试时间");
        var oldStart = localDateTime(row.get("startAt"));
        var oldEnd = localDateTime(row.get("endAt"));
        var examStart = businessDate(nullableLong(row.get("examStartMillis")));
        var examEnd = businessDate(nullableLong(row.get("examEndMillis")));
        boolean changeExam = sync && (!start.equals(examStart) || !end.equals(examEnd));
        if (start.equals(oldStart) && end.equals(oldEnd) && !changeExam) throw invalid("修正后的时间与当前时间相同");
        var linked = exam == null ? List.of(row) : schedules.linkedTrainings(exam);
        if (sync && linked.stream().anyMatch(t -> longValue(t, "ownerId") != owner))
            throw invalid("考试存在其他企业的培训关联，无法同步");
        var now = BusinessTime.now();
        if (start.isAfter(now) && (!start.equals(oldStart) || (sync && !start.equals(examStart)))
                && schedules.hasHistory(id, exam, sync || linked.size() == 1))
            throw invalid("已有学习、反馈或答题记录，不能将开始时间移至未来");

        var affected = new ArrayList<Map<String,Object>>();
        int before = 0, after = 0, newlyOverdue = 0, ongoing = 0;
        for (var training : linked) {
            long linkedId = longValue(training, "id");
            if (linkedId != id && !changeExam) continue;
            affected.add(Map.of("id", linkedId, "name", training.get("name")));
            var trainingEnd = localDateTime(training.get("endAt"));
            for (var employee : dashboard.rows(owner, Map.of("trainingId", linkedId))) {
                var learning = LearnerTaskStatus.learning(employee.get("sessionId") != null,
                    longValue(employee, "totalUnits"), longValue(employee, "completedUnits"), employee.get("confirmedAt") != null);
                boolean learned = "COMPLETED".equals(learning);
                boolean examDone = "PENDING_REVIEW".equals(employee.get("attemptStatus"))
                    || ("SUBMITTED".equals(employee.get("attemptStatus")) && booleanValue(employee, "passed"));
                boolean wasOverdue = !TrainingReminderRules.reasons(trainingEnd, learned, examEnd, examDone, now).isEmpty();
                boolean willBeOverdue = !TrainingReminderRules.reasons(linkedId == id ? end : trainingEnd, learned,
                    sync ? end : examEnd, examDone, now).isEmpty();
                if (wasOverdue) before++;
                if (willBeOverdue) after++;
                if (!wasOverdue && willBeOverdue) newlyOverdue++;
                if (linkedId == id && "IN_PROGRESS".equals(learning)) ongoing++;
            }
        }
        String previousStatus = string(row, "examStatus");
        int attempts = 0;
        if (exam != null && !"DISABLED".equals(previousStatus) && !"ENDED".equals(previousStatus)) {
            var oldTrainingCutoff = latestEnd(linked, id, oldEnd);
            var newTrainingCutoff = latestEnd(linked, id, end);
            for (var started : schedules.openAttemptStarts(exam)) {
                var deadline = earliest(businessDate(started).plusMinutes(intValue(row, "durationMinutes")), earliest(examEnd, oldTrainingCutoff));
                if (!now.isBefore(deadline)) continue;
                attempts++;
                if (earliest(sync ? end : examEnd, newTrainingCutoff).isBefore(deadline))
                    throw invalid("修正将缩短正在作答学员的可用时间，请在本次答卷结束后调整");
            }
        }
        var warnings = new ArrayList<String>();
        boolean past = !now.isBefore(end);
        if (past) warnings.add("新截止时间已到，保存后将立即关闭本培训的学习和考试入口");
        if (!sync && examStart != null && examEnd != null && (!end.isAfter(examStart) || !examEnd.isAfter(start)))
            warnings.add("修正后的培训时段与考试时段没有重叠，学员将无法在本培训期间进入考试");
        if (newlyOverdue > 0) warnings.add("将新增 " + newlyOverdue + " 条逾期学员培训记录");
        if (affected.size() > 1) warnings.add("该考试由多个培训共用，考试起止时间将同时影响列出的培训");
        if (sync && "DISABLED".equals(previousStatus)) warnings.add("该考试已被手动关闭，修正时间后仍保持关闭");
        var impact = new LinkedHashMap<String,Object>();
        impact.put("before", dates(oldStart, oldEnd, examStart, examEnd));
        impact.put("after", dates(start, end, sync ? start : examStart, sync ? end : examEnd));
        impact.put("syncExam", sync);
        impact.put("pastDeadline", past);
        impact.put("overdueBefore", before);
        impact.put("overdueAfter", after);
        impact.put("newlyOverdue", newlyOverdue);
        impact.put("ongoingLearners", ongoing);
        impact.put("ongoingAttempts", attempts);
        impact.put("affectedTrainings", affected);
        impact.put("warnings", warnings);
        if (write) {
            if (changeExam) {
                String status = previousStatus;
                if (!"DISABLED".equals(status) && !"DRAFT".equals(status)) {
                    status = past ? "ENDED" : now.isBefore(start) ? "PUBLISHED" : "STARTED";
                }
                schedules.updateExam(exam, owner, epochMillis(start), epochMillis(end), status);
            }
            schedules.updateTraining(id, owner, start, end);
        }
        return impact;
    }

    // PublicExamRepository uses MAX(training.end_at) across legacy references.
    private static LocalDateTime latestEnd(List<Map<String,Object>> linked, long id, LocalDateTime end) {
        return linked.stream().map(t -> longValue(t, "id") == id ? end : localDateTime(t.get("endAt")))
            .filter(Objects::nonNull).max(LocalDateTime::compareTo).orElse(null);
    }

    private static LocalDateTime earliest(LocalDateTime a, LocalDateTime b) {
        if (a == null) return b;
        return b == null || a.isBefore(b) ? a : b;
    }

    private static Map<String,Object> dates(LocalDateTime start, LocalDateTime end, LocalDateTime examStart, LocalDateTime examEnd) {
        var map = new LinkedHashMap<String,Object>();
        map.put("startAt", start);
        map.put("endAt", end);
        map.put("examStartAt", examStart);
        map.put("examEndAt", examEnd);
        return map;
    }

    private static LocalDateTime businessDate(Long epochMillis) {
        return epochMillis == null ? null : LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), BusinessTime.ZONE);
    }

    private static long epochMillis(LocalDateTime date) {
        return date.atZone(BusinessTime.ZONE).toInstant().toEpochMilli();
    }

    private static LocalDateTime millis(LocalDateTime date) {
        return date == null ? null : date.truncatedTo(ChronoUnit.MILLIS);
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.BAD_REQUEST, message);
    }
}
