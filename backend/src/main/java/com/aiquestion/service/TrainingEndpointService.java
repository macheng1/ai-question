package com.aiquestion.service;

import com.aiquestion.controller.TrainingController;
import com.aiquestion.common.*;
import com.aiquestion.security.JwtTokenService;
import com.aiquestion.service.TrainingService;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import static com.aiquestion.controller.TrainingController.*;
import com.aiquestion.repository.TrainingAccessRepository;

@org.springframework.stereotype.Service()
public class TrainingEndpointService {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(TrainingEndpointService.class);

    private final TrainingService service;
    private final TrainingVideoUploads videoUploads;
    private final PreparedTrainingVideos preparedVideos;

    private final com.aiquestion.service.AccountService accounts;

    private final com.aiquestion.service.TrainingLogService logs;

    private final com.aiquestion.service.TrainingMaterialService materials;

    private final JwtTokenService tokens;

    private final TrainingAccessRepository persistence;

    private final com.aiquestion.service.TrainingVideoStorage storage;

    public TrainingEndpointService(com.aiquestion.service.AccountService accounts, TrainingService service, JwtTokenService tokens, TrainingAccessRepository persistence, com.aiquestion.service.TrainingVideoStorage storage, com.aiquestion.service.TrainingMaterialService materials, com.aiquestion.service.TrainingLogService logs, TrainingVideoUploads videoUploads, PreparedTrainingVideos preparedVideos) {
        this.preparedVideos = preparedVideos;
        this.videoUploads = videoUploads;
        this.accounts = accounts;
        this.logs = logs;
        this.materials = materials;
        this.service = service;
        this.tokens = tokens;
        this.persistence = persistence;
        this.storage = storage;
    }

    private long user(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer "))
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        long id;
        try {
            id = Long.parseLong(tokens.subject(authorization.substring(7), false));
        } catch (RuntimeException e) {
            throw new BusinessException(ErrorCode.INVALID_TOKEN);
        }
        if (com.aiquestion.repository.RepositoryRows.one(persistence.countActiveAdministrator(id)) == 0)
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        return id;
    }

    public ApiResponse<?> learningRecords(long id, String auth) {
        return ApiResponse.ok(logs.list(id, user(auth)));
    }

    public ApiResponse<?> materials(long id, String auth) {
        service.get(id, user(auth));
        return ApiResponse.ok(materials.list(id));
    }

    public ApiResponse<?> retryPreview(long id, long material, String auth) {
        materials.retryPreview(id, material, user(auth));
        return ApiResponse.ok(null);
    }

    public ApiResponse<?> reorderMaterials(long id, List<Long> ids, String auth) {
        materials.reorder(id, user(auth), ids);
        return ApiResponse.ok(null);
    }

    public ApiResponse<?> prepareMaterial(org.springframework.web.multipart.MultipartFile file, String auth) throws java.io.IOException {
        return ApiResponse.ok(materials.prepare(user(auth), file));
    }

    public ApiResponse<?> inspectMaterial(org.springframework.web.multipart.MultipartFile file, String auth) throws java.io.IOException {
        user(auth);
        return ApiResponse.ok(materials.inspect(file));
    }

    public ApiResponse<?> uploadMaterial(long id, org.springframework.web.multipart.MultipartFile file, String auth) throws java.io.IOException {
        materials.upload(id, user(auth), file);
        return ApiResponse.ok(materials.list(id));
    }

    public org.springframework.http.ResponseEntity<byte[]> materialPage(long id, long material, int page, String auth) throws java.io.IOException {
        service.get(id, user(auth));
        return org.springframework.http.ResponseEntity.ok().header("Cache-Control", "private, no-store").body(materials.page(id, material, page));
    }

    public ApiResponse<?> materialTimings(long id, long material, List<com.aiquestion.service.TrainingMaterialService.PageTime> times, String auth) {
        materials.timings(id, material, user(auth), times);
        return ApiResponse.ok(null);
    }

    public ApiResponse<?> deleteMaterial(long id, long material, String auth) {
        materials.delete(id, material, user(auth));
        return ApiResponse.ok(null);
    }

    public ApiResponse<?> createQuestionDraft(QuestionDraftRequest command, String auth) {
        user(auth);
        return ApiResponse.ok(service.createQuestionDraft(command.type()));
    }

    public ApiResponse<?> list(String auth) {
        return ApiResponse.ok(service.list(user(auth)));
    }

    public ApiResponse<?> get(long id, String auth) {
        return ApiResponse.ok(service.get(id, user(auth)));
    }

    public ApiResponse<?> create(TrainingService.SaveTraining command, String auth) {
        command.requireSchedule();
        return ApiResponse.ok(service.save(null, command, user(auth)));
    }

    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public ApiResponse<?> createWithMaterials(TrainingService.SaveTraining command,
        List<org.springframework.web.multipart.MultipartFile> videos,
        List<org.springframework.web.multipart.MultipartFile> documents, List<List<TrainingMaterialService.PageTime>> materialTimings, String auth) throws java.io.IOException {
        long uid = user(auth);
        command.requireSchedule();
        var saved = service.save(null, command, uid);
        long id = ((Number) saved.get("id")).longValue();
        if (videos != null) for (var file : videos) upload(id, file, auth);
        if (materialTimings != null && materialTimings.size() != (documents == null ? 0 : documents.size()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "材料与阅读时长配置不匹配");
        if (documents != null) for (int index = 0; index < documents.size(); index++) {
            long material = materials.upload(id, uid, documents.get(index));
            if (materialTimings != null) materials.timings(id, material, uid, materialTimings.get(index));
        }
        return ApiResponse.ok(service.get(id, uid));
    }

    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public ApiResponse<?> createDraft(TrainingService.SaveTraining command, String requestId,
        List<org.springframework.web.multipart.MultipartFile> videos,
        List<org.springframework.web.multipart.MultipartFile> documents,
        List<List<TrainingMaterialService.PageTime>> timings, String auth) throws java.io.IOException {
        long uid = user(auth);
        var saved = service.saveDraft(command, uid, requestId);
        if (Boolean.TRUE.equals(saved.get("draftReplayed"))) return ApiResponse.ok(saved);
        long id = ((Number) saved.get("id")).longValue();
        if (timings != null && timings.size() != (documents == null ? 0 : documents.size()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "材料与阅读时长配置不匹配");
        if (videos != null) for (var video : videos) upload(id, video, auth);
        if (documents != null) for (int i = 0; i < documents.size(); i++) {
            long material = materials.upload(id, uid, documents.get(i));
            if (timings != null && timings.get(i) != null) materials.timings(id, material, uid, timings.get(i));
        }
        return ApiResponse.ok(service.get(id, uid));
    }

    public ApiResponse<?> updateDraft(long id, TrainingService.SaveTraining command, String auth) {
        return ApiResponse.ok(service.updateDraft(id, command, user(auth)));
    }

    public ApiResponse<?> update(long id, TrainingService.SaveTraining command, String auth) {
        command.requireSchedule();
        return ApiResponse.ok(service.save(id, command, user(auth)));
    }

    public ApiResponse<?> endTraining(long id, String auth) {
        return ApiResponse.ok(service.endTraining(id, user(auth)));
    }

    public ApiResponse<?> endExam(long id, String auth) {
        return ApiResponse.ok(service.endExam(id, user(auth)));
    }

    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public ApiResponse<?> delete(long id, String auth) {
        long uid = user(auth);
        service.validateDeletion(id, uid);
        for (var material : materials.list(id)) materials.deleteForTrainingRemoval(id, ((Number) material.get("id")).longValue());
        service.delete(id, uid);
        return ApiResponse.ok(null);
    }

    public ApiResponse<?> responses(long id, String auth) {
        return ApiResponse.ok(service.responses(id, user(auth)));
    }

    public ApiResponse<?> survey(long id, String auth) {
        var identity = accounts.current(auth);
        return ApiResponse.ok(identity.accountType() == com.aiquestion.security.AccountType.EMPLOYEE ? service.employeeSurvey(id, accounts.employee(identity.accountId())) : service.survey(id, identity.accountId()));
    }

    public ApiResponse<?> submit(long id, TrainingService.Submission command, String auth) {
        var identity = accounts.current(auth);
        if (identity.accountType() == com.aiquestion.security.AccountType.EMPLOYEE)
            service.submitEmployee(id, command, accounts.employee(identity.accountId()));
        else
            service.submit(id, command, identity.accountId());
        return ApiResponse.ok(null);
    }

    public ApiResponse<?> learning(long id, String auth) {
        return ApiResponse.ok(service.learning(id, user(auth)));
    }

    public ApiResponse<?> progress(long id, long video, Progress data, String auth) {
        service.progress(id, video, user(auth), data.position(), data.completed());
        return ApiResponse.ok(null);
    }

    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public ApiResponse<?> upload(long id, org.springframework.web.multipart.MultipartFile file, String auth) throws java.io.IOException {
        long uid = user(auth);
        service.requireEditableMaterials(id, uid);
        attachVideo(id, uid, file);
        return ApiResponse.ok(service.learning(id, uid));
    }

    private long attachVideo(long id, long uid, org.springframework.web.multipart.MultipartFile file) throws java.io.IOException {
        var prepared = preparedVideos.consume(uid, file);
        if (prepared != null) {
            long newId = service.addVideo(id, uid, prepared.name(), prepared.key(), TrainingVideoUploads.type(prepared.name(), prepared.size()));
            log.info("video event=upload_associate training={} upload={} object={} bytes={} result=prepared_linked",
                    id, VideoLog.id(prepared.id()), VideoLog.id(prepared.key()), prepared.size());
            return newId;
        }
        file = videoUploads.resolve(uid, file);
        long start = System.nanoTime();
        String upload = TrainingVideoUploads.uploadRef(file);
        long bytes = file.getSize();
        String stage = "validate";
        try {
            String name = Objects.toString(file.getOriginalFilename(), "");
            String type = TrainingVideoUploads.type(name, bytes);
            try (var stream = file.getInputStream()) {
                TrainingVideoUploads.verifyHeader(type, stream.readNBytes(12));
            }
            stage = "store";
            log.info("video event=upload_store training={} upload={} bytes={} mime={} result=start", id, upload, bytes, type);
            String key = storage.upload(file, type);
            String object = VideoLog.id(key);
            log.info("video event=upload_store training={} upload={} object={} bytes={} result=ok elapsedMs={}",
                    id, upload, object, bytes, VideoLog.elapsedMs(start));
            boolean transactional = org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive();
            if (transactional) {
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
                    public void afterCompletion(int status) {
                        log.info("video event=upload_transaction training={} upload={} object={} bytes={} txStatus={} result={} elapsedMs={}",
                                id, upload, object, bytes, status, status == STATUS_COMMITTED ? "committed" : "uncommitted", VideoLog.elapsedMs(start));
                        if (status != STATUS_COMMITTED) cleanupVideo(key, "rollback");
                    }
                });
            }
            stage = "associate";
            long newId;
            try {
                newId = service.addVideo(id, uid, name.substring(0, Math.min(name.length(), 255)), key, type);
            } catch (RuntimeException error) {
                if (!transactional) cleanupVideo(key, "association_failed");
                throw error;
            }
            log.info("video event=upload_associate training={} upload={} object={} bytes={} result=linked elapsedMs={}",
                    id, upload, object, bytes, VideoLog.elapsedMs(start));
            return newId;
        } catch (java.io.IOException | RuntimeException error) {
            log.warn("video event=upload_save training={} upload={} bytes={} stage={} result=failed error={} elapsedMs={}",
                    id, upload, bytes, stage, VideoLog.error(error), VideoLog.elapsedMs(start));
            throw error;
        }
    }

    public org.springframework.http.ResponseEntity<org.springframework.core.io.Resource> content(long id, long video, String auth) {
        service.get(id, user(auth));
        return storage.content(service.video(id, video));
    }

    private static String materialTitle(String value) {
        if (value == null || value.isBlank() || value.strip().length() > 255)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "名称应为1至255个字符");
        return value.strip();
    }

    public ApiResponse<?> editMaterial(long id, long material, String title,
            org.springframework.web.multipart.MultipartFile file, String auth) throws java.io.IOException {
        materials.edit(id, material, user(auth), materialTitle(title), file);
        return ApiResponse.ok(null);
    }

    @org.springframework.transaction.annotation.Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public ApiResponse<?> editVideo(long id, long video, String title,
            org.springframework.web.multipart.MultipartFile file, String auth) throws java.io.IOException {
        String name = materialTitle(title);
        long uid = user(auth);
        var order = service.lockVideoOrderForEdit(id, video, uid);
        if (file != null) {
            int index = order.indexOf(video);
            long replacement = attachVideo(id, uid, file);
            service.removeVideo(id, video, uid);
            video = replacement;
            order.set(index, video);
            service.reorderVideos(id, uid, order);
        }
        service.renameVideo(id, video, uid, name);
        return ApiResponse.ok(null);
    }

    public ApiResponse<?> removeVideo(long id, long video, String auth) {
        service.removeVideo(id, video, user(auth));
        return ApiResponse.ok(null);
    }

    public ApiResponse<?> reorderVideos(long id, List<Long> ids, String auth) {
        service.reorderVideos(id, user(auth), ids);
        return ApiResponse.ok(null);
    }

    private void cleanupVideo(String key, String reason) {
        long start = System.nanoTime();
        try {
            storage.delete(key);
            log.info("video event=object_cleanup object={} reason={} result=ok elapsedMs={}",
                    VideoLog.id(key), reason, VideoLog.elapsedMs(start));
        } catch (RuntimeException error) {
            log.warn("video event=object_cleanup object={} reason={} result=failed error={} elapsedMs={}",
                    VideoLog.id(key), reason, VideoLog.error(error), VideoLog.elapsedMs(start));
        }
    }
}
