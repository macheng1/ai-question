package com.aiquestion.service;

import java.util.*;
import org.springframework.stereotype.Service;
import com.aiquestion.repository.TrainingLogRepository;

@Service
public class TrainingLogService {

    private final TrainingLogRepository persistence;

    private final TrainingService trainings;

    public TrainingLogService(TrainingLogRepository persistence, TrainingService trainings) {
        this.persistence = persistence;
        this.trainings = trainings;
    }

    /**
     * 提醒名单只需完成状态，批量查询计数，避免逐人加载材料与答卷明细。
     */
    public Set<Long> completedParticipants(long id, long user) {
        trainings.get(id, user);
        return completedForReminder(id, null);
    }

    Set<Long> completedForReminder(long id, Long employeeId) {
        long total = com.aiquestion.repository.RepositoryRows.one(persistence.countTrainingUnits(id, id));
        var completed = new HashSet<Long>();
        for (var session : persistence.findCandidateCompletion(id, employeeId)) {
            if ("COMPLETED".equals(LearnerTaskStatus.learning(true, total-com.aiquestion.repository.RepositoryRows.longValue(session, "optional_units"), ((Number) session.get("completed_parts")).longValue(), session.get("completed_at") != null))) {
                completed.add(((Number) session.get("employee_id")).longValue());
            }
        }
        return completed;
    }

    public List<Map<String, Object>> list(long id, long user) {
        trainings.get(id, user);
        var sessions = persistence.findLearningSessions(id);
        if (sessions.isEmpty()) return sessions;
        var sessionIds = new ArrayList<Long>(sessions.size());
        var employeesByTask = new LinkedHashMap<Long, Set<Long>>();
        for (var s : sessions) {
            Long sessionId = com.aiquestion.repository.RepositoryRows.nullableLong(s.get("id"));
            if (sessionId != null) sessionIds.add(sessionId);
            Long taskId = com.aiquestion.repository.RepositoryRows.nullableLong(s.get("taskId"));
            Long employeeId = com.aiquestion.repository.RepositoryRows.nullableLong(s.get("employeeId"));
            if (taskId != null && employeeId != null) {
                employeesByTask.computeIfAbsent(taskId, k -> new LinkedHashSet<>()).add(employeeId);
            }
        }
        var videos = persistence.findTrainingVideos(id);
        var materialPages = persistence.findTrainingMaterialPages(id);
        var videoProgressBySession = new HashMap<Long, Map<Long, Map<String, Object>>>();
        if (!videos.isEmpty() && !sessionIds.isEmpty()) {
            for (var p : persistence.findVideoProgressBySessions(id, sessionIds)) {
                Long sid = com.aiquestion.repository.RepositoryRows.nullableLong(p.get("sessionId"));
                Long vid = com.aiquestion.repository.RepositoryRows.nullableLong(p.get("videoId"));
                if (sid != null && vid != null) {
                    videoProgressBySession.computeIfAbsent(sid, k -> new HashMap<>()).put(vid, p);
                }
            }
        }
        var materialProgressBySession = new HashMap<Long, Map<String, Map<String, Object>>>();
        if (!materialPages.isEmpty() && !sessionIds.isEmpty()) {
            for (var r : persistence.findMaterialProgressBySessions(id, sessionIds)) {
                Long sid = com.aiquestion.repository.RepositoryRows.nullableLong(r.get("sessionId"));
                Object mid = r.get("materialId");
                Object pageNo = r.get("pageNumber");
                if (sid != null && mid != null && pageNo != null) {
                    materialProgressBySession.computeIfAbsent(sid, k -> new HashMap<>()).put(mid + ":" + pageNo, r);
                }
            }
        }
        var attemptsByKey = new HashMap<String, List<Map<String, Object>>>();
        for (var entry : employeesByTask.entrySet()) {
            for (var a : persistence.findCandidateAttemptsByEmployees(entry.getKey(), new ArrayList<>(entry.getValue()))) {
                Long eid = com.aiquestion.repository.RepositoryRows.nullableLong(a.remove("employeeId"));
                if (eid != null) {
                    attemptsByKey.computeIfAbsent(entry.getKey() + ":" + eid, k -> new ArrayList<>()).add(a);
                }
            }
        }
        for (var s : sessions) {
            Long sessionId = com.aiquestion.repository.RepositoryRows.nullableLong(s.get("id"));
            var vProgress = sessionId == null ? Map.<Long, Map<String, Object>>of() : videoProgressBySession.getOrDefault(sessionId, Map.of());
            var mProgress = sessionId == null ? Map.<String, Map<String, Object>>of() : materialProgressBySession.getOrDefault(sessionId, Map.of());
            var parts = new ArrayList<Map<String, Object>>(videos.size() + materialPages.size());
            for (var v : videos) {
                var item = new LinkedHashMap<String, Object>();
                item.put("id", v.get("id"));
                item.put("title", v.get("title"));
                var p = vProgress.get(com.aiquestion.repository.RepositoryRows.nullableLong(v.get("id")));
                item.put("optional", p != null && com.aiquestion.repository.RepositoryRows.booleanValue(p, "optional"));
                item.put("positionSeconds", p == null ? null : p.get("positionSeconds"));
                item.put("studiedSeconds", p == null ? null : p.get("studiedSeconds"));
                item.put("completed", p == null ? null : p.get("completed"));
                item.put("firstStudiedAt", p == null ? null : p.get("firstStudiedAt"));
                item.put("lastStudiedAt", p == null ? null : p.get("lastStudiedAt"));
                item.put("completedAt", p == null ? null : p.get("completedAt"));
                parts.add(item);
            }
            for (var m : materialPages) {
                var item = new LinkedHashMap<String, Object>();
                item.put("id", m.get("id"));
                item.put("title", m.get("title"));
                item.put("pageNumber", m.get("pageNumber"));
                item.put("requiredSeconds", m.get("requiredSeconds"));
                var r = mProgress.get(m.get("id") + ":" + m.get("pageNumber"));
                item.put("studiedSeconds", r == null ? null : r.get("studiedSeconds"));
                item.put("completed", r == null ? null : r.get("completed"));
                item.put("firstStudiedAt", r == null ? null : r.get("firstStudiedAt"));
                item.put("lastStudiedAt", r == null ? null : r.get("lastStudiedAt"));
                item.put("completedAt", r == null ? null : r.get("completedAt"));
                parts.add(item);
            }
            s.put("materials", parts);
            double recovered = s.get("recoveredSeconds") instanceof Number seconds ? seconds.doubleValue() : 0d;
            s.put("studiedSeconds", recovered + parts.stream().filter(p -> p.get("studiedSeconds") instanceof Number).mapToDouble(p -> ((Number) p.get("studiedSeconds")).doubleValue()).sum());
            var requiredParts = parts.stream().filter(p -> !Boolean.TRUE.equals(p.get("optional"))).toList();
            long completedParts = requiredParts.stream().filter(p -> Boolean.TRUE.equals(p.get("completed")) || "1".equals(String.valueOf(p.get("completed")))).count();
            s.put("completed", "COMPLETED".equals(LearnerTaskStatus.learning(true, requiredParts.size(), (int) completedParts, s.get("completedAt") != null)));
            Long taskId = com.aiquestion.repository.RepositoryRows.nullableLong(s.get("taskId"));
            Long employeeId = com.aiquestion.repository.RepositoryRows.nullableLong(s.get("employeeId"));
            s.put("attempts", taskId != null && employeeId != null ? attemptsByKey.getOrDefault(taskId + ":" + employeeId, List.of()) : List.of());
        }
        return sessions;
    }
}
