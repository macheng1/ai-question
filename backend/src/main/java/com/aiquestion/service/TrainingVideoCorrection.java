package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.repository.DashboardRepository;
import com.aiquestion.repository.GeneratedId;
import com.aiquestion.repository.TrainingVideoCorrectionRepository;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TrainingVideoCorrection {
    private final TrainingVideoCorrectionRepository repository;
    private final PreparedTrainingVideos prepared;
    private final TrainingLogService logs;

    private final DashboardRepository dashboard;
    private final CandidateLearningService learning;

    public TrainingVideoCorrection(TrainingVideoCorrectionRepository repository, PreparedTrainingVideos prepared, TrainingLogService logs, DashboardRepository dashboard, CandidateLearningService learning) {
        this.dashboard = dashboard;
        this.learning = learning;
        this.repository = repository;
        this.prepared = prepared;
        this.logs = logs;
    }

    @Transactional
    public Map<String,Object> preview(long trainingId, long owner, String uploadId) {
        return lockedScope(trainingId, owner).summary(prepared.previewReady(owner, uploadId).name());
    }

    @Transactional
    public Map<String,Object> apply(long trainingId, long owner, String uploadId) {
        var scope = lockedScope(trainingId, owner);
        var ticket = prepared.consumeReady(owner, uploadId);
        var video = new GeneratedId();
        repository.insertVideo(trainingId, ticket.name(), ticket.key(), TrainingVideoUploads.type(ticket.name(), ticket.size()),
                repository.nextOrder(trainingId), video);
        for (int i=0; i<scope.optional.size(); i+=500) {
            repository.exempt(video.getId(), scope.optional.subList(i, Math.min(i+500, scope.optional.size())));
        }
        var result = scope.summary(ticket.name());
        result.put("videoId", video.getId());
        return result;
    }

    public List<Map<String,Object>> supplementalVideos(long training, long owner) {
        return repository.supplementalVideos(training, owner).stream()
                .map(v -> Map.of("id", v.get("id"), "title", v.get("title"))).toList();
    }

    private Map<String,Object> supplementalVideo(long training, long owner, Long videoId) {
        return repository.supplementalVideos(training, owner).stream()
                .filter(v -> Objects.equals(((Number)v.get("id")).longValue(), videoId))
                .findFirst().orElseThrow(() -> new BusinessException(ErrorCode.BAD_REQUEST, "请选择本场培训的补传视频"));
    }

    // Probe remote storage before acquiring the enterprise and training correction locks.
    public void verifyDuration(long training, long owner, Long videoId) {
        var video = supplementalVideo(training, owner, videoId);
        learning.resolveVerifiedDuration(videoId, video);
    }

    record Credit(long employeeId, long sessionId, String name, double before, double added, double after) {}

    @Transactional
    public Map<String,Object> creditHours(long training, long owner, Long videoId, boolean apply) {
        var video = supplementalVideo(training, owner, videoId);
        if (!(video.get("verified_duration_seconds") instanceof Number verified) || !(verified.doubleValue() > 0))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请重新预览并核实视频时长");
        double duration = verified.doubleValue();
        var seconds = new HashMap<Long,Double>();
        for (var p : repository.progress(videoId)) seconds.put(p.sessionId(), p.seconds());
        var credits = new ArrayList<Credit>();
        for (var row : dashboard.rows(owner, Map.of("trainingId", training))) {
            if (!"COMPLETED".equals(DashboardService.learningStatus(row))) continue;
            if (row.get("assessmentId") != null && !DashboardService.passedExam(row)) continue;
            long session = ((Number)row.get("sessionId")).longValue();
            double before = seconds.getOrDefault(session, 0d);
            double after = Math.max(duration, before);
            credits.add(new Credit(((Number)row.get("employeeId")).longValue(), session, row.get("name").toString(),
                    before, after - before, after));
            if (apply && after > before) repository.credit(videoId, session, duration);
        }
        return Map.of("title", video.get("title"), "videoId", videoId, "duration", duration, "credits", credits);
    }

    private Scope lockedScope(long id, long owner) {
        Boolean hasExam = repository.lockHasExam(id, owner);
        if (hasExam == null) throw new BusinessException(ErrorCode.NOT_FOUND, "培训不存在");
        // Finishing the original materials alone does not complete an exam-linked training.
        Set<Long> exempt = hasExam ? new HashSet<>(repository.enteredExam(id)) : logs.completedForReminder(id, null);
        var recipients = repository.recipients(id);
        return new Scope(recipients, recipients.stream().filter(exempt::contains).toList());
    }

    private record Scope(List<Long> recipients, List<Long> optional) {
        Map<String,Object> summary(String name) {
            var result = new LinkedHashMap<String,Object>();
            result.put("title", name);
            result.put("requiredCount", recipients.size()-optional.size());
            result.put("optionalCount", optional.size());
            try {
                var digest = MessageDigest.getInstance("SHA-256");
                var exempt = new HashSet<>(optional);
                var buffer = ByteBuffer.allocate(Long.BYTES + 1);
                for (long id : recipients) {
                    buffer.clear();
                    digest.update(buffer.putLong(id).put((byte)(exempt.contains(id) ? 1 : 0)).array());
                }
                result.put("scopeHash", HexFormat.of().formatHex(digest.digest()));
            } catch (NoSuchAlgorithmException ex) {
                throw new IllegalStateException(ex);
            }
            return result;
        }
    }
}
