package com.aiquestion.service;

import com.aiquestion.common.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import com.aiquestion.repository.CandidateLearningRepository;

@Service
public class CandidateLearningService {

    private final CandidateLearningRepository persistence;

    private final TrainingVideoStorage videoStorage;

    private final TransactionTemplate transactions;

    private final Object[] durationProbeLocks = new Object[64];

    public CandidateLearningService(CandidateLearningRepository persistence, AssessmentRosterService assessmentRosterService, LearningClock learningClock, MaterialLearningService materialLearningService, TrainingAudienceService trainingAudienceService, TrainingVideoStorage videoStorage) {
        this(persistence, assessmentRosterService, learningClock, materialLearningService, trainingAudienceService, videoStorage, null);
    }

    @Autowired
    public CandidateLearningService(CandidateLearningRepository persistence, AssessmentRosterService assessmentRosterService, LearningClock learningClock, MaterialLearningService materialLearningService, TrainingAudienceService trainingAudienceService, TrainingVideoStorage videoStorage, PlatformTransactionManager transactionManager) {
        this.videoStorage = videoStorage;
        this.persistence = persistence;
        this.assessmentRosterService = assessmentRosterService;
        this.learningClock = learningClock;
        this.materialLearningService = materialLearningService;
        this.trainingAudienceService = trainingAudienceService;
        this.transactions = transactionManager == null ? null : new TransactionTemplate(transactionManager);
        if (this.transactions != null) {
            this.transactions.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        }
        Arrays.setAll(durationProbeLocks, i -> new Object());
    }

    public static void validate(String name, String phone) {
        if (name == null || name.isBlank() || phone == null || phone.isBlank() || name.trim().length() > 100 || phone.trim().length() > 50 || !phone.trim().matches("^1[0-9]{10}$"))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请填写姓名和手机号");
    }

    public List<Map<String, Object>> trainings(long task) {
        return persistence.findTrainings(Math.abs(task), task > 0);
    }

    public void requireComplete(long task, String name, String phone) {
        requireComplete(task, trainingAudienceService.employeeId(task, name, phone));
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void requireComplete(long task, long employeeId) {
        if (task < 0) persistence.lockStandaloneTraining(-task);
        trainingAudienceService.requireOpenTask(task, employeeId);
        int missing = com.aiquestion.repository.RepositoryRows.one(persistence.countIncompleteVideos(Math.abs(task), Math.abs(task), employeeId, task > 0));
        missing += com.aiquestion.repository.RepositoryRows.one(persistence.countIncompletePages(Math.abs(task), Math.abs(task), employeeId, task > 0));
        if (missing > 0)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请先完成全部培训材料学习");
        persistence.confirmSessionsCompleted(Math.abs(task), employeeId, task > 0);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Map<String, Object> learning(long task, String name, String phone) {
        validate(name, phone);
        return learning(task, trainingAudienceService.employeeId(task, name, phone), name.trim(), phone.trim());
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Map<String, Object> learning(long task, long employeeId, String name, String phone) {
        if (task > 0) {
            assessmentRosterService.shareTask(task);
            assessmentRosterService.requireEligible(task, employeeId);
        } else
            com.aiquestion.repository.RepositoryRows.one(persistence.lockStandaloneTraining(-task));
        trainingAudienceService.requireOpenTask(task, employeeId);
        if (task > 0 && persistence.findTask(task).isEmpty())
            throw new BusinessException(ErrorCode.NOT_FOUND, "考试不存在");
        persistence.insertSessionIfAbsent(Math.abs(task), employeeId, name, phone, UUID.randomUUID().toString(), task > 0);
        var session = com.aiquestion.repository.RepositoryRows.one(persistence.findCandidateSession(Math.abs(task), employeeId, task > 0));
        persistence.initializeVideoProgress(com.aiquestion.repository.RepositoryRows.nullableLong(session.get("id")), Math.abs(task), task > 0);
        var videos = persistence.findSessionVideos(com.aiquestion.repository.RepositoryRows.nullableLong(session.get("id")), Math.abs(task), task > 0);
        return Map.of("videos", videos, "materials", materialLearningService.list(task, ((Number) session.get("id")).longValue()), "trainings", persistence.findCandidateTrainings(Math.abs(task), task > 0, employeeId), "token", session.get("token"));
    }

    public Map<String, Object> video(long task, long video, String token) {
        var rows = persistence.findAuthorizedVideo(Math.abs(task), Math.abs(task), token, video, task > 0);
        if (rows.isEmpty())
            throw new BusinessException(ErrorCode.NOT_FOUND, "视频或学习凭证无效");
        long employeeId = ((Number) rows.get(0).get("employee_id")).longValue();
        if (task > 0)
            assessmentRosterService.requireEligible(task, employeeId);
        trainingAudienceService.requireOpenTask(task, employeeId);
        return rows.get(0);
    }

    public static void validateProgress(double position, double duration, double previous, double elapsed, boolean completed) {
        if (!Double.isFinite(position) || !Double.isFinite(duration) || position < 0 || duration <= 0 || position > duration + 1 || position > previous + elapsed + 2 || (completed && position < duration - Math.min(1, duration * 0.02)))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "视频进度无效，请按顺序观看");
    }

    public Map<String, Object> progress(long task, long video, String token, double position, double duration, boolean completed) {
        return progress(task, video, token, position, duration, completed, null);
    }

    public Map<String, Object> progress(long task, long video, String token, double position, double duration, boolean completed, String requestId) {
        if (requestId != null && (requestId.isBlank() || requestId.length() > 80))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "进度请求标识无效");
        var row = video(task, video, token);
        // Validate shape/end position here; advancement is checked against the active
        // video's rolling server budget below, never time since the progress row was created.
        validateProgress(position, duration, position, 0, completed);
        // 完成状态会影响考试解锁，因此必须按服务端从文件核实的时长判断。
        // 核实动作放在事务和数据库行锁之外，避免回源下载和 ffprobe 长时间占用连接或锁住员工计时器。
        if (completed && !com.aiquestion.repository.RepositoryRows.booleanValue(row, "progress_completed")) {
            double trustedDuration = resolveVerifiedDuration(video, row);
            validateProgress(position, trustedDuration, position, 0, true);
        }
        return inTransaction(() -> saveProgress(video, row, position, completed, requestId));
    }

    private Map<String, Object> saveProgress(long video, Map<String, Object> row, double position, boolean completed, String requestId) {
        long sessionId = ((Number) row.get("session_id")).longValue();
        if (completed && row.get("training_id") instanceof Number training) persistence.lockStandaloneTraining(training.longValue());
        var saved = com.aiquestion.repository.RepositoryRows.one(persistence.lockVideoProgress(sessionId, video));
        if (requestId != null && requestId.equals(saved.get("last_request_id")))
            return Map.of("positionSeconds", saved.get("position_seconds"), "completed", com.aiquestion.repository.RepositoryRows.booleanValue(saved,"completed"));
        double previous = ((Number) saved.get("position_seconds")).doubleValue();
        boolean wasCompleted = com.aiquestion.repository.RepositoryRows.booleanValue(saved, "completed");
        if (wasCompleted) {
            // A late completion acknowledgement can arrive after the next video starts.
            // Only an actual replay should reset the shared clock and discard unused carry.
            if (!completed) {
                learningClock.creditVideo(sessionId, video, 0,
                        ((Number) saved.get("recent_elapsed")).doubleValue());
            }
            return Map.of("positionSeconds", previous, "completed", true);
        }
        boolean done = completed;
        double next = Math.max(previous, position);
        double elapsed = ((Number) saved.get("recent_elapsed")).doubleValue();
        double watched = saved.get("studied_seconds") instanceof Number n ? n.doubleValue() : 0;
        // A late request from an unfinished video must not reset the latest timing anchor.
        if (position < previous)
            return Map.of("positionSeconds", previous, "completed", false);
        double lastPlay = saved.get("last_play_position") instanceof Number n ? n.doubleValue() : previous;
        // 视频要求顺序观看。回看后越过已确认的位置时，只为新看的一段计时。
        double anchor = Math.max(previous, lastPlay);
        double requested = Math.max(0, position - anchor);
        Double savedBalance = saved.get("validation_balance") instanceof Number n ? n.doubleValue() : null;
        var accounting = learningClock.recordVideoProgress(sessionId, video, requested, elapsed, savedBalance);
        watched += accounting.credited();
        persistence.updateVideoProgress(next, done, watched, next, requestId, done, sessionId, video);
        persistence.updateValidationBalance(sessionId, video, accounting.balance());
        return Map.of("positionSeconds", next, "completed", done);
    }

    private double resolveVerifiedDuration(long video, Map<String, Object> row) {
        if (row.get("verified_duration_seconds") instanceof Number stored) {
            return stored.doubleValue();
        }
        synchronized (durationProbeLocks[Math.floorMod(Long.hashCode(video), durationProbeLocks.length)]) {
            var persisted = persistence.findVideoDuration(video);
            if (persisted != null && !persisted.isEmpty() && persisted.get(0) != null) {
                return persisted.get(0);
            }
            double trusted = videoStorage.durationSeconds(row);
            persistence.saveVideoDuration(video, trusted);
            return trusted;
        }
    }

    private <T> T inTransaction(java.util.function.Supplier<T> action) {
        if (transactions == null) return action.get();
        return transactions.execute(status -> action.get());
    }

    private final AssessmentRosterService assessmentRosterService;

    private final LearningClock learningClock;

    private final MaterialLearningService materialLearningService;

    private final TrainingAudienceService trainingAudienceService;
}
