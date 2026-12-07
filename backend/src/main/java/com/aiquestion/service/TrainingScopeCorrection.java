package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.BusinessTime;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.repository.RepositoryRows;
import com.aiquestion.repository.TrainingAudienceRepository;
import com.aiquestion.repository.TrainingRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import org.springframework.stereotype.Service;

/** Invoked inside maintenance transactions after locking the allocation owner and training. */
@Service
public class TrainingScopeCorrection {
    private final TrainingAudienceRepository audience;
    private final TrainingEligibilityService eligibility;
    private final TrainingRepository trainings;
    private final ObjectMapper json;

    public TrainingScopeCorrection(TrainingAudienceRepository audience, TrainingEligibilityService eligibility,
                                   TrainingRepository trainings, ObjectMapper json) {
        this.audience = audience;
        this.eligibility = eligibility;
        this.trainings = trainings;
        this.json = json;
    }

    /** Retained counts only the out-of-scope employees whose history protects their assignment. */
    public record Counts(int added, int removed, int retained, String fingerprint) {}

    private record Plan(Long exam, Set<Long> targets, Map<Long, Map<String,Object>> additions,
                        Set<Long> removals, Counts counts) {}

    public Counts preview(long trainingId, long owner, TrainingAudienceService.Scope scope) {
        return plan(trainingId, owner, scope).counts();
    }

    public Counts apply(long trainingId, long owner, TrainingAudienceService.Scope scope) {
        var plan = plan(trainingId, owner, scope);
        for (var entry : plan.additions().entrySet()) {
            long employee = entry.getKey();
            if (!eligibility.bind(plan.exam(), owner, trainingId, employee))
                throw new BusinessException(ErrorCode.BAD_REQUEST, "学员试卷绑定已变化，请重新预览");
            var row = entry.getValue();
            audience.insertAssignment(trainingId, employee, (String) row.get("name"), (String) row.get("phone"),
                    RepositoryRows.nullableLong(row.get("department_id")), (String) row.get("department_name"), null);
        }
        if (!plan.removals().isEmpty()) {
            TrainingBindingRelease.removeReferences(trainings, json, trainingId, owner, plan.removals()::contains);
            for (long employee : plan.removals()) audience.deleteAssignment(trainingId, employee);
        }
        audience.deleteScopeTargets(trainingId);
        audience.updateAudienceType(scope.type(), trainingId);
        for (long target : plan.targets()) audience.insertScopeTarget(trainingId, target);
        return plan.counts();
    }

    private Plan plan(long trainingId, long owner, TrainingAudienceService.Scope scope) {
        var course = audience.lockTraining(trainingId);
        if (course.isEmpty() || RepositoryRows.longValue(course.get(0), "created_by") != owner)
            throw new BusinessException(ErrorCode.NOT_FOUND, "培训不存在");
        var row = course.get(0);
        var now = BusinessTime.now();
        var start = RepositoryRows.localDateTime(row.get("start_at"));
        var end = RepositoryRows.localDateTime(row.get("end_at"));
        if (!"PUBLISHED".equals(row.get("publication_status")) || (start != null && start.isAfter(now))
                || (end != null && !end.isAfter(now)))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "仅能修正进行中培训的学习范围");
        Long exam = RepositoryRows.nullableLong(row.get("assessment_id"));
        if (scope == null || scope.type() == null || !Set.of("ALL", "DEPARTMENT", "USERS").contains(scope.type())
                || scope.ids() == null || scope.ids().stream().anyMatch(Objects::isNull))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "学习范围无效");
        var targets = new TreeSet<>(scope.ids());
        var employees = audience.findActiveEmployees(owner);
        switch (scope.type()) {
            case "ALL" -> {
                if (!targets.isEmpty()) throw new BusinessException(ErrorCode.BAD_REQUEST, "全部员工范围无需指定部门或人员");
            }
            case "DEPARTMENT" -> requireTargets(targets, new HashSet<>(audience.findActiveDepartmentIds(owner)));
            case "USERS" -> {
                var active = new HashSet<Long>();
                for (var e : employees) active.add(RepositoryRows.longValue(e, "id"));
                requireTargets(targets, active);
            }
        }
        var existing = new TreeSet<Long>();
        for (var current : audience.findAssignments(trainingId))
            existing.add(RepositoryRows.longValue(current, "employee_id"));
        var removed = new TreeSet<>(existing);
        var excluded = eligibility.excludedEmployees(exam, owner, trainingId);
        var additions = new TreeMap<Long, Map<String,Object>>();
        for (var e : employees) {
            long id = RepositoryRows.longValue(e, "id");
            if (scope.type().equals("USERS") && !targets.contains(id)
                    || scope.type().equals("DEPARTMENT") && !targets.contains(RepositoryRows.longValue(e, "department_id"))) continue;
            if (removed.remove(id)) continue;
            if (excluded.contains(id)) {
                if (scope.type().equals("USERS"))
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "所选学员已绑定该试卷或已交卷，请重新选择人员");
            } else additions.put(id, e);
        }
        var retained = new TreeSet<>(audience.findEmployeesWithHistory(trainingId));
        retained.retainAll(removed);
        removed.removeAll(retained);
        if (existing.size() == removed.size() && additions.isEmpty())
            throw new BusinessException(ErrorCode.BAD_REQUEST, "选择范围内没有可分配学员");
        var counts = new Counts(additions.size(), removed.size(), retained.size(),
                fingerprint(List.of(existing, additions.keySet(), removed, retained)));
        return new Plan(exam, targets, additions, removed, counts);
    }

    private static void requireTargets(Set<Long> targets, Set<Long> allowed) {
        if (targets.isEmpty() || !allowed.containsAll(targets))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择本企业有效的部门或员工");
    }

    private String fingerprint(Object ids) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(ids)));
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
