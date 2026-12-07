package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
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

    public TrainingVideoCorrection(TrainingVideoCorrectionRepository repository, PreparedTrainingVideos prepared, TrainingLogService logs) {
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
