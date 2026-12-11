package com.aiquestion.service;

import com.aiquestion.common.*;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.aiquestion.repository.TrainingRepository;

@Service
public class TrainingService {

    private final TrainingRepository persistence;

    private final TrainingVideoStorage videoStorage;
    private final ObjectMapper json;
    private final TrainingExamService exams;

    public TrainingService(TrainingRepository persistence, ObjectMapper json, AssessmentRosterService assessmentRosterService, TrainingAudienceService trainingAudienceService, TrainingExamService exams, TrainingVideoStorage videoStorage) {
        this.videoStorage = videoStorage;
        this.exams = exams;
        this.persistence = persistence;
        this.json = json;
        this.assessmentRosterService = assessmentRosterService;
        this.trainingAudienceService = trainingAudienceService;
    }

    public record SaveTraining(String name, String description, boolean surveyEnabled, List<TrainingSurveyRules.Question> questions, Integer version, Long assessmentId, String category, String requirementType, TrainingAudienceService.Scope audience, java.time.LocalDateTime endAt, java.time.LocalDateTime startAt, TrainingExamService.Settings exam) {
        public SaveTraining {
            if (startAt != null) startAt = startAt.truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
            if (endAt != null) endAt = endAt.truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        }
        public SaveTraining(String name, String description, boolean surveyEnabled, List<TrainingSurveyRules.Question> questions, Integer version, Long assessmentId, String category, String requirementType, TrainingAudienceService.Scope audience, java.time.LocalDateTime endAt, java.time.LocalDateTime startAt) {
            this(name, description, surveyEnabled, questions, version, assessmentId, category, requirementType, audience, endAt, startAt, null);
        }
        public void requireSchedule() {
            if (startAt == null || endAt == null || !endAt.isAfter(startAt))
                throw new BusinessException(ErrorCode.BAD_REQUEST, "请填写培训开始和结束时间，结束时间须晚于开始时间");
        }
        SaveTraining withAssessment(Long task) {
            return new SaveTraining(name, description, surveyEnabled, questions, version, task, category, requirementType, audience, endAt, startAt, null);
        }
    }

    public record Submission(Integer version, Map<String, String> answers) {
    }

    public TrainingSurveyRules.Question createQuestionDraft(String type) {
        if (type == null || !Set.of("RATING", "SINGLE", "TEXT").contains(type)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的评估题型");
        }
        return new TrainingSurveyRules.Question(UUID.randomUUID().toString(), type, "", true, "SINGLE".equals(type) ? List.of("满意", "一般") : List.of());
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public List<TrainingSurveyRules.Question> questions(Map<String, Object> row) {
        try {
            return json.readValue(row.get("questions_json").toString(), new TypeReference<>() {
            });
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> row(long id, boolean lock) {
        var rows = persistence.findById(id, lock);
        if (rows.isEmpty())
            throw new BusinessException(ErrorCode.NOT_FOUND, "培训不存在");
        return rows.get(0);
    }

    private void owner(Map<String, Object> row, long user) {
        if (((Number) row.get("created_by")).longValue() != user)
            throw new BusinessException(ErrorCode.NOT_FOUND, "培训不存在");
    }

    private boolean enabled(Map<String, Object> row) {
        return Boolean.TRUE.equals(row.get("survey_enabled")) || "1".equals(String.valueOf(row.get("survey_enabled")));
    }

    private long count(long id) {
        return com.aiquestion.repository.RepositoryRows.one(persistence.countSurveyResponses(id));
    }

    private boolean draft(Map<String, Object> row) { return "DRAFT".equals(row.get("publication_status")); }

    public void requirePublished(long id, long user) {
        var current = row(id, false);
        owner(current, user);
        if (draft(current)) throw new BusinessException(ErrorCode.BAD_REQUEST, "培训为草稿，请先编辑并保存培训");
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Map<String, Object> saveDraft(SaveTraining command, long user, String requestKey) {
        validateDraft(command);
        if (requestKey == null || !requestKey.matches("[a-zA-Z0-9_-]{8,64}"))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "草稿请求标识无效");
        trainingAudienceService.lockAllocationOwner(user);
        var existing = persistence.findDraftByRequest(user, requestKey);
        if (!existing.isEmpty()) {
            var result = new LinkedHashMap<>(get(existing.get(0), user));
            result.put("draftReplayed", true);
            return result;
        }
        var generated = new com.aiquestion.repository.GeneratedId();
        persistence.insertTraining(command.name().trim(), Objects.toString(command.description(), ""), false, "[]", user, generated);
        persistence.markDraft(generated.getId(), encode(command), requestKey);
        return get(generated.getId(), user);
    }

    private void validateDraft(SaveTraining command) {
        if (command == null || command.name() == null || command.name().isBlank() || command.name().length() > 160
            || (command.description() != null && command.description().length() > 2000))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请填写160字以内的培训名称，简介不能超过2000字");
    }

    @Transactional
    public Map<String, Object> updateDraft(long id, SaveTraining command, long user) {
        validateDraft(command);
        var current = row(id, true);
        owner(current, user);
        if (!draft(current))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "培训已发布，无法保存为草稿");
        if (!Objects.equals(command.version(), ((Number) current.get("version")).intValue()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "草稿已被修改，请刷新后重试");
        persistence.updateDraft(id, command.name().trim(), Objects.toString(command.description(), ""), encode(command));
        return get(id, user);
    }

    private Map<String, Object> view(Map<String, Object> row) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", row.get("id"));
        data.put("name", row.get("name"));
        data.put("description", row.get("description"));
        data.put("purpose", row.get("assessment_id") == null ? "STANDALONE" : "EXAM");
        data.put("category", row.get("category"));
        data.put("requirementType", row.get("requirement_type"));
        data.put("assessmentId", row.get("assessment_id"));
        data.put("examStatus", row.get("exam_status"));
        data.put("examEndAt", com.aiquestion.repository.RepositoryRows.localDateTime(row.get("exam_end_at")));
        data.put("examShared", row.get("exam_reference_count") instanceof Number n && n.intValue() > 1);
        data.put("startAt", com.aiquestion.repository.RepositoryRows.localDateTime(row.get("start_at")));
        data.put("endAt", com.aiquestion.repository.RepositoryRows.localDateTime(row.get("end_at")));
        data.put("surveyEnabled", enabled(row));
        data.put("questions", questions(row));
        data.put("version", row.get("version"));
        data.put("publicationStatus", draft(row) ? "DRAFT" : "PUBLISHED");
        if (draft(row)) {
            try {
                var saved = json.readValue(row.get("draft_json").toString(), SaveTraining.class);
                data.put("name", saved.name().trim());
                data.put("description", Objects.toString(saved.description(), ""));
                data.put("startAt", saved.startAt()); data.put("endAt", saved.endAt());
                data.put("category", saved.category()); data.put("requirementType", saved.requirementType());
                data.put("surveyEnabled", saved.surveyEnabled());
                data.put("questions", saved.questions() == null ? List.of() : saved.questions());
                data.put("audience", saved.audience()); data.put("exam", saved.exam());
            } catch (java.io.IOException e) { throw new IllegalStateException("草稿内容无法读取", e); }
        }
        return data;
    }

    public List<Map<String, Object>> list(long user) {
        return persistence.findByOwner(user).stream().map(r -> {
            var v = view(r);
            Object hasShortAnswer = r.get("has_short_answer");
            v.put("hasShortAnswer", Boolean.TRUE.equals(hasShortAnswer) || hasShortAnswer instanceof Number n && n.intValue() > 0);
            v.put("pendingReviewCount", r.get("pending_review_count"));
            v.put("responseCount", count(((Number) r.get("id")).longValue()));
            return v;
        }).toList();
    }

    public Map<String, Object> get(long id, long user) {
        var r = row(id, false);
        owner(r, user);
        var v = view(r);
        v.put("responseCount", count(id));
        if (!draft(r)) {
            v.put("audience", trainingAudienceService.get(id, user));
            v.put("exam", exams.get(assessmentId(r), user));
        }
        v.put("examLocked", com.aiquestion.repository.RepositoryRows.one(persistence.countTrainingAttempts(id)) > 0);
        v.put("learningLocked", (r.get("assessment_id") instanceof Number task && com.aiquestion.repository.RepositoryRows.one(persistence.countExamParticipants(id)) > 0) || com.aiquestion.repository.RepositoryRows.one(persistence.countTrainingLearningSessions(id)) > 0);
        return v;
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Map<String, Object> save(Long id, SaveTraining command, long user) {
        if (command.startAt() != null && command.endAt() != null && !command.endAt().isAfter(command.startAt()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "培训结束时间必须晚于开始时间");
        if (command.name() == null || command.name().isBlank() || command.name().length() > 160 || (command.description() != null && command.description().length() > 2000))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请检查培训名称和简介长度");
        trainingAudienceService.lockAllocationOwner(user);
        if (command.exam() != null) {
            command.requireSchedule();
            Long previous = null;
            boolean locked = false;
            if (id != null) {
                var current = row(id, false);
                owner(current, user);
                if (!Objects.equals(command.version(), ((Number) current.get("version")).intValue()))
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "培训已被修改，请刷新后重试");
                previous = assessmentId(current);
                if (previous != null) assessmentRosterService.lockTask(previous);
                persistence.syncEndedExamSchedule(id);
                locked = com.aiquestion.repository.RepositoryRows.one(persistence.countTrainingAttempts(id)) > 0;
            }
            command = command.withAssessment(exams.save(previous, command.exam().withSchedule(command.startAt(), command.endAt()), command.name(), user, locked));
        }
        if (command.assessmentId() != null && com.aiquestion.repository.RepositoryRows.one(persistence.countOwnedAssessments(command.assessmentId(), user)) == 0)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "只能关联自己创建的考试");
        if (command.assessmentId() != null && com.aiquestion.repository.RepositoryRows.one(persistence.countOtherTrainingReferences(command.assessmentId(), id)) > 0)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "该考试属于其他培训，请在本培训选择试卷重新配置");
        // Use the same task-before-training lock order as starting learning or an exam.
        var assessmentLocks = new TreeSet<Long>();
        Long previousAssessment = null;
        Long copiedAssessment = null;
        boolean rebuildAudience = true;
        boolean syncRequiredAudience = false;
        if (id != null) {
            var existing = row(id, false);
            owner(existing, user);
            previousAssessment = assessmentId(existing);
            if (previousAssessment != null)
                assessmentLocks.add(previousAssessment);
        }
        if (command.assessmentId() != null)
            assessmentLocks.add(command.assessmentId());
        for (long task : assessmentLocks) assessmentRosterService.lockTask(task);
        String purpose = command.assessmentId() == null ? "STANDALONE" : "EXAM";
        String category = Objects.toString(command.category(), "UNCATEGORIZED");
        String requirement = Objects.toString(command.requirementType(), "REQUIRED");
        if (!Set.of("UNCATEGORIZED", "ONBOARDING", "SAFETY", "POLICY").contains(category) || !Set.of("REQUIRED", "ELECTIVE").contains(requirement))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "培训分类或学习要求无效");
        var surveyQuestions = command.surveyEnabled() && command.questions() != null ? command.questions() : List.<TrainingSurveyRules.Question>of();
        TrainingSurveyRules.questions(surveyQuestions);
        if (command.surveyEnabled() && surveyQuestions.isEmpty())
            throw new BusinessException(ErrorCode.BAD_REQUEST, "开启评估时至少添加一道题");
        if (id == null) {
            var inserted1 = new com.aiquestion.repository.GeneratedId();
            persistence.insertTraining(command.name().trim(), Objects.toString(command.description(), ""), command.surveyEnabled(), encode(surveyQuestions), user, inserted1);
            id = inserted1.getId();
        } else {
            var old = row(id, true);
            owner(old, user);
            Long oldAssessment = assessmentId(old);
            if (!Objects.equals(previousAssessment, oldAssessment))
                throw new BusinessException(ErrorCode.BAD_REQUEST, "培训关联考试已变更，请刷新后重试");
            if (!Objects.equals(oldAssessment, command.assessmentId()))
                copiedAssessment = copiedAssessmentId(old);
            if ((!Objects.equals(oldAssessment, command.assessmentId())) && com.aiquestion.repository.RepositoryRows.one(persistence.countLearningBeforeRebind(id, oldAssessment)) > 0)
                throw new BusinessException(ErrorCode.BAD_REQUEST, "已有学习记录，不能变更关联考试");
            if ((!Objects.equals(oldAssessment, command.assessmentId())) && oldAssessment != null && com.aiquestion.repository.RepositoryRows.one(persistence.countParticipantsBeforeRebind(id)) > 0)
                throw new BusinessException(ErrorCode.BAD_REQUEST, "已有考试记录，不能变更关联考试");
            if (!Objects.equals(command.version(), ((Number) old.get("version")).intValue()))
                throw new BusinessException(ErrorCode.BAD_REQUEST, "培训已被修改，请刷新后重试");
            long responseCount = count(id);
            var originalStart = com.aiquestion.repository.RepositoryRows.localDateTime(old.get("start_at"));
            boolean trainingStarted = originalStart != null && !originalStart.isAfter(BusinessTime.now());
            if (trainingStarted && enabled(old) != command.surveyEnabled())
                throw new BusinessException(ErrorCode.BAD_REQUEST, "培训已开始，不能切换满意度评估开关");
            boolean surveyLocked = responseCount > 0 || trainingStarted;
            if (!command.surveyEnabled() && surveyLocked) surveyQuestions = questions(old);
            if (responseCount > 0 && !questions(old).equals(surveyQuestions))
                throw new BusinessException(ErrorCode.BAD_REQUEST, "已有反馈，不能修改题目；请新建培训");
            var scope = command.audience();
            var originalScope = trainingAudienceService.get(id, user);
            var endAt = com.aiquestion.repository.RepositoryRows.localDateTime(old.get("end_at"));
            syncRequiredAudience = "REQUIRED".equals(requirement)
                && (endAt == null || endAt.isAfter(com.aiquestion.common.BusinessTime.now()));
            if (endAt != null && !endAt.isAfter(com.aiquestion.common.BusinessTime.now())
                && scope != null && (!Objects.equals(scope.type(), originalScope.type())
                    || scope.ids() == null || !new HashSet<>(scope.ids()).equals(new HashSet<>(originalScope.ids()))))
                throw new BusinessException(ErrorCode.BAD_REQUEST, "培训已结束，不能追加学员");
            if (scope != null && scope.type() != null && scope.ids() != null && scope.ids().stream().noneMatch(Objects::isNull)
                    && originalScope != null && Objects.equals(oldAssessment, command.assessmentId())
                    && Objects.equals(scope.type(), originalScope.type())
                    && new TreeSet<>(scope.ids()).equals(new TreeSet<>(originalScope.ids()))
                    && ("ALL".equals(scope.type()) || !scope.ids().isEmpty()))
                rebuildAudience = false;
            persistence.updateContent(command.name().trim(), Objects.toString(command.description(), ""), command.surveyEnabled(), encode(surveyQuestions), id);
        }
        persistence.updateSettings(command.assessmentId(), category, requirement, purpose, command.endAt(), command.startAt(), id);
        persistence.publishDraft(id);
        if (rebuildAudience)
            trainingAudienceService.save(id, user, command.audience());
        if (syncRequiredAudience) trainingAudienceService.appendMissingRequiredLearners(id, user);
        if (copiedAssessment != null) {
            persistence.clearCopiedAssessment(id);
            deleteCopiedAssessment(copiedAssessment, user);
        }
        if (previousAssessment != null && !Objects.equals(previousAssessment, command.assessmentId())) exams.retireIfUnlinked(previousAssessment);
        return get(id, user);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Map<String, Object> endTraining(long id, long user) {
        trainingAudienceService.lockAllocationOwner(user);
        var current = row(id, false);
        owner(current, user);
        if (draft(current)) throw new BusinessException(ErrorCode.BAD_REQUEST, "草稿不能结束培训或考试");
        Long task = assessmentId(current);
        if (task != null) assessmentRosterService.lockTask(task);
        var locked = row(id, true);
        if (!Objects.equals(task, assessmentId(locked)))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "考试关联已变更，请刷新后重试");
        var startAt = com.aiquestion.repository.RepositoryRows.localDateTime(locked.get("start_at"));
        if (startAt != null && startAt.isAfter(com.aiquestion.common.BusinessTime.now()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "培训尚未开始，不能结束培训");
        if (task != null) exams.end(task, user);
        persistence.endTraining(id);
        persistence.syncEndedExamSchedule(id);
        return get(id, user);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Map<String, Object> endExam(long id, long user) {
        trainingAudienceService.lockAllocationOwner(user);
        var current = row(id, false);
        owner(current, user);
        if (draft(current)) throw new BusinessException(ErrorCode.BAD_REQUEST, "草稿不能结束培训或考试");
        Long task = assessmentId(current);
        if (task == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "本培训未开启考试");
        assessmentRosterService.lockTask(task);
        var locked = row(id, true);
        if (!Objects.equals(task, assessmentId(locked)))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "考试关联已变更，请刷新后重试");
        exams.end(task, user);
        persistence.bumpVersion(id);
        return get(id, user);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void delete(long id, long user) {
        var r = validateDeletion(id, user);
        Long previousAssessment = assessmentId(r);
        if (com.aiquestion.repository.RepositoryRows.one(persistence.countMaterials(id)) > 0)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请先删除培训材料，再删除培训");
        var paths = new LinkedHashSet<>(persistence.findVideoStoragePaths(id));
        // This path only deletes never-started, unused tasks. Keep references belonging to other training.
        TrainingBindingRelease.removeReferences(persistence, json, id, user, employee -> true);
        persistence.deleteTraining(id);
        if (previousAssessment != null) persistence.deleteUnusedManagedExam(previousAssessment, user);
        paths.forEach(path -> cleanupUnreferencedVideo(path, "training_deleted"));
        if (previousAssessment != null) exams.retireIfUnlinked(previousAssessment);
        Long copiedAssessment = copiedAssessmentId(r);
        if (copiedAssessment != null) deleteCopiedAssessment(copiedAssessment, user);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Map<String, Object> validateDeletion(long id, long user) {
        trainingAudienceService.lockAllocationOwner(user);
        var existing = row(id, false);
        owner(existing, user);
        Long previousAssessment = assessmentId(existing);
        if (previousAssessment != null)
            assessmentRosterService.lockTask(previousAssessment);
        var r = row(id, true);
        owner(r, user);
        if (!Objects.equals(previousAssessment, assessmentId(r)))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "培训关联考试已变更，请刷新后重试");
        Integer notStarted = draft(r) ? 1 : com.aiquestion.repository.RepositoryRows.one(persistence.countUpcomingTrainings(id));
        if (!Integer.valueOf(1).equals(notStarted))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "只有未开始的培训可以删除");
        if (previousAssessment != null && com.aiquestion.repository.RepositoryRows.one(persistence.countParticipantsBeforeDelete(id)) > 0)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "已有考试记录，不能删除培训");
        if (count(id) > 0)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "已有反馈，不能删除培训，可关闭评估");
        if (com.aiquestion.repository.RepositoryRows.one(persistence.countSessionsBeforeDelete(id)) > 0)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "已有学习记录，不能删除培训");
        return r;
    }

    private Long assessmentId(Map<String, Object> training) {
        return training.get("assessment_id") instanceof Number n ? n.longValue() : null;
    }

    private Long copiedAssessmentId(Map<String, Object> training) {
        Long copied = training.get("copied_assessment_id") instanceof Number n ? n.longValue() : null;
        // Only the exam created for this copy may be removed; never infer ownership from its name.
        if (copied != null && !Objects.equals(copied, assessmentId(training)))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "副本考试关联异常，请检查后重试");
        return copied;
    }

    private void deleteCopiedAssessment(long task, long user) {
        if (com.aiquestion.repository.RepositoryRows.one(persistence.countAssessmentReferences(task)) > 0 || com.aiquestion.repository.RepositoryRows.one(persistence.countCopiedExamParticipants(task)) > 0 || com.aiquestion.repository.RepositoryRows.one(persistence.countCopiedExamSessions(task)) > 0)
            return; // A shared or used exam must survive unlinking this training.
        persistence.deleteOwnedAssessment(task, user);
    }

    private void requireLearner(long id, long user) {
        var r = row(id, false);
        if (((Number) r.get("created_by")).longValue() == user)
            return;
        var person = com.aiquestion.repository.RepositoryRows.one(persistence.findAdministratorIdentity(user));
        trainingAudienceService.require(id, trainingAudienceService.employeeId(-id, person.get("name").toString(), person.get("phone").toString()));
    }

    public Map<String, Object> survey(long id, long user) {
        if (draft(row(id, false))) throw new BusinessException(ErrorCode.NOT_FOUND, "培训尚未正式保存");
        requireLearner(id, user);
        return surveyView(id, "user_id", user);
    }

    public Map<String, Object> employeeSurvey(long id, com.aiquestion.service.AccountService.Profile employee) {
        requireEmployeeSurvey(id, employee);
        return surveyView(id, "employee_id", employee.userId());
    }

    private void requireEmployeeSurvey(long id, com.aiquestion.service.AccountService.Profile employee) {
        var course = row(id, false);
        if (((Number) course.get("created_by")).longValue() != employee.enterpriseId())
            throw new BusinessException(ErrorCode.FORBIDDEN);
        trainingAudienceService.require(id, employee.userId());
    }

    private Map<String, Object> surveyView(long id, String identityColumn, long accountId) {
        var r = row(id, false);
        if (!enabled(r))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "此培训尚未开启或已关闭评估");
        var result = view(r);
        result.put("submitted", submitted(id, identityColumn, accountId));
        var ownAnswers = persistence.findOwnSurveyAnswers(id, accountId, "employee_id".equals(identityColumn));
        if (!ownAnswers.isEmpty()) {
            try {
                result.put("submittedAnswers", json.readValue(ownAnswers.get(0), new TypeReference<Map<String, String>>() {}));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        return result;
    }

    private boolean submitted(long id, String identityColumn, long accountId) {
        return com.aiquestion.repository.RepositoryRows.one(persistence.countSubmittedSurvey(id, accountId, "employee_id".equals(identityColumn))) > 0;
    }

    @Transactional
    public void submit(long id, Submission command, long user) {
        var locked = row(id, true);
        requireLearner(id, user);
        saveSurvey(locked, id, command, "user_id", user);
    }

    @Transactional
    public void submitEmployee(long id, Submission command, com.aiquestion.service.AccountService.Profile employee) {
        var locked = row(id, true);
        requireEmployeeSurvey(id, employee);
        saveSurvey(locked, id, command, "employee_id", employee.userId());
    }

    private void saveSurvey(Map<String, Object> r, long id, Submission command, String identityColumn, long accountId) {
        if (!enabled(r))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "评估已关闭");
        if (!Objects.equals(command.version(), ((Number) r.get("version")).intValue()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "评估内容已更新，请刷新页面后填写");
        TrainingSurveyRules.answers(questions(r), command.answers());
        if (submitted(id, identityColumn, accountId))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "你已提交过本次评估");
        persistence.insertSurveyResponse(id, accountId, encode(command.answers()), "employee_id".equals(identityColumn));
    }

    public List<Map<String, Object>> responses(long id, long user) {
        owner(row(id, false), user);
        return persistence.findSurveyResponses(id).stream().map(r -> {
            try {
                r.put("answers", json.readValue(r.remove("answers_json").toString(), new TypeReference<Map<String, String>>() {
                }));
                return r;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).toList();
    }

    public Map<String, Object> learning(long id, long user) {
        requireLearner(id, user);
        var data = view(row(id, false));
        data.put("videos", persistence.findAdministratorVideoProgress(user, id));
        return data;
    }

    public void progress(long id, long video, long user, double position, boolean completed) {
        requireLearner(id, user);
        video(id, video);
        if (!Double.isFinite(position) || position < 0 || position > 86400)
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        persistence.saveAdministratorVideoProgress(video, user, position, completed);
    }

    public void requireEditableMaterials(long id, long user) {
        var training = row(id, true);
        owner(training, user);
        var end = com.aiquestion.repository.RepositoryRows.localDateTime(training.get("end_at"));
        if (!draft(training) && end != null && !end.isAfter(BusinessTime.now()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "培训已结束，材料仅可预览");
    }

    public Map<String, Object> video(long id, long video) {
        var rows = persistence.findVideo(id, video);
        if (rows.isEmpty())
            throw new BusinessException(ErrorCode.NOT_FOUND);
        return rows.get(0);
    }

    @Transactional
    public long addVideo(long id, long user, String title, String path, String type) {
        requireEditableMaterials(id, user);
        var generated = new com.aiquestion.repository.GeneratedId();
        persistence.insertVideo(id, title, path, type, generated);
        return generated.getId();
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void removeVideo(long id, long video, long user) {
        trainingAudienceService.lockAllocationOwner(user);
        requireEditableMaterials(id, user);
        var data = video(id, video);
        persistence.deleteVideo(video, id);
        cleanupUnreferencedVideo(data.get("storage_path").toString(), "video_removed");
    }

    @Transactional
    public void reorderVideos(long id, long user, List<Long> ids) {
        requireEditableMaterials(id, user);
        var current = persistence.findVideoIds(id);
        if (ids == null || ids.stream().anyMatch(Objects::isNull) || ids.size() != current.size() || new HashSet<>(ids).size() != ids.size() || !new HashSet<>(ids).equals(new HashSet<>(current)))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "视频列表已变更，请刷新后重新排序");
        for (int i = 0; i < ids.size(); i++) persistence.updateVideoOrder(i, id, ids.get(i));
    }

    public List<Long> lockVideoOrderForEdit(long training, long videoId, long user) {
        trainingAudienceService.lockAllocationOwner(user);
        requireEditableMaterials(training, user);
        video(training, videoId);
        return new ArrayList<>(persistence.findVideoIds(training));
    }

    public void renameVideo(long training, long videoId, long user, String title) {
        requireEditableMaterials(training, user);
        persistence.renameVideo(training, videoId, title);
    }

    private void cleanupUnreferencedVideo(String path, String reason) {
        // Copies belong to the same owner. Copy and both delete paths hold that owner's allocation lock.
        if (!persistence.hasVideoReference(path)) videoStorage.deleteAfterCommit(path, reason);
    }

    private final AssessmentRosterService assessmentRosterService;

    private final TrainingAudienceService trainingAudienceService;
}
