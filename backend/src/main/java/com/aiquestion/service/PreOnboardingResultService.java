package com.aiquestion.service;

import com.aiquestion.repository.PreOnboardingResultRepository;
import com.aiquestion.repository.RepositoryRows;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PreOnboardingResultService {
  private final PreOnboardingResultRepository persistence;
  private final ObjectMapper mapper;

  public PreOnboardingResultService(PreOnboardingResultRepository persistence, ObjectMapper mapper) {
    this.persistence = persistence;
    this.mapper = mapper;
  }

  @Transactional
  public void onExamSubmitted(long employeeId, long taskId) {
    evaluate(employeeId, taskId, "submission");
  }

  @Transactional
  public void evaluate(long employeeId, long taskId, String trigger) {
    var employeeRows = persistence.findEmployee(employeeId);
    if (employeeRows.isEmpty()) return;
    var employee = employeeRows.get(0);
    long owner = RepositoryRows.longValue(employee, "enterpriseId");
    var required = persistence.findRequiredExams(employeeId);
    if (required.stream().noneMatch(exam -> RepositoryRows.longValue(exam, "taskId") == taskId)) return;
    HrLog.info(owner, "hr.result scope batch={} employeeId={} trigger={} exams={}",
        employee.get("batchCode"), employeeId, trigger, describeExams(required));
    HrLog.info(owner, "hr.result evaluating batch={} employeeId={} examId={} trigger={} requiredExams={}",
        employee.get("batchCode"), employeeId, taskId, trigger, required.size());
    boolean allPassed = true;
    for (var exam : required) {
      var attempts = persistence.findLatestAttempt(employeeId, RepositoryRows.longValue(exam, "taskId"));
      // 新一轮正在作答或待阅时，不能用上一轮成绩提前结算。
      if (attempts.isEmpty() || !"SUBMITTED".equals(attempts.get(0).get("status"))) {
        HrLog.info(owner, "hr.result blocked employeeId={} trainingId={} examId={} reason={} attemptStatus={}", employeeId,
            exam.get("trainingId"), exam.get("taskId"), attempts.isEmpty() ? "not_started" : "attempt_not_submitted",
            attempts.isEmpty() ? "NONE" : attempts.get(0).get("status"));
        return;
      }
      var latest = attempts.get(0);
      if (RepositoryRows.booleanValue(latest, "passed")) {
        HrLog.info(owner, "hr.result exam_final employeeId={} trainingId={} examId={} status={} passed={} used={} limit={} expired={}",
            employeeId, exam.get("trainingId"), exam.get("taskId"), latest.get("status"), latest.get("passed"),
            latest.get("attemptCount"), exam.get("maxAttempts"), exam.get("expired"));
        continue;
      }
      if (RepositoryRows.booleanValue(exam, "allowRetake") && !RepositoryRows.booleanValue(exam, "expired")
          && RepositoryRows.intValue(latest, "attemptCount") < RepositoryRows.intValue(exam, "maxAttempts")) {
        HrLog.info(owner, "hr.result blocked employeeId={} trainingId={} examId={} reason=retake_available attemptStatus={} passed={} used={} limit={}",
            employeeId, exam.get("trainingId"), exam.get("taskId"), latest.get("status"), latest.get("passed"),
            latest.get("attemptCount"), exam.get("maxAttempts"));
        return;
      }
      HrLog.info(owner, "hr.result exam_final employeeId={} trainingId={} examId={} status={} passed={} used={} limit={} expired={}",
          employeeId, exam.get("trainingId"), exam.get("taskId"), latest.get("status"), latest.get("passed"),
          latest.get("attemptCount"), exam.get("maxAttempts"), exam.get("expired"));
      allPassed = false;
    }
    String result = allPassed ? "PASS" : "FAIL";
    var existingTasks = persistence.findCallbackTask(employeeId);
    if (!existingTasks.isEmpty() && result.equals(existingTasks.get(0).get("result"))) {
      HrLog.info(owner, "hr.result unchanged employeeId={} result={} callbackStatus={}", employeeId, result, existingTasks.get(0).get("status"));
      return;
    }
    String batchCode = String.valueOf(employee.getOrDefault("batchCode", ""));
    String requestId = "AIQ-RESULT-" + employeeId + "-" + taskId + "-" + System.currentTimeMillis();
    Map<String, Object> identity = new LinkedHashMap<>();
    identity.put("externalUserId", employee.get("externalUserId"));
    identity.put("localUserIdentity", "AIQ-EMPLOYEE-" + employeeId);
    identity.put("name", employee.get("name"));
    identity.put("phone", employee.get("phone"));
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("requestId", requestId); payload.put("batchCode", batchCode); payload.put("userIdentity", identity);
    payload.put("result", result); payload.put("completedAt", OffsetDateTime.now().toString());
    try {
      String json = mapper.writeValueAsString(payload);
      if (persistence.updateCallbackTask(employeeId, requestId, result, json) == 0)
        persistence.insertCallbackTask(((Number) employee.get("enterpriseId")).longValue(), employeeId, batchCode, requestId, result, json);
      HrLog.info(owner, "hr.result queued batch={} employeeId={} examId={} requestId={} result={}", batchCode, employeeId, taskId, requestId, result);
      HrLog.transaction(owner, "callback", requestId);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException("无法生成结果回传任务", e);
    } catch (org.springframework.dao.DuplicateKeyException ignored) {
      HrLog.info(owner, "hr.result duplicate employeeId={} requestId={}", employeeId, requestId);
      // A unique employee callback task makes the completion hook idempotent.
    }
  }

  private static String describeExams(List<Map<String, Object>> exams) {
    return exams.stream().map(exam -> "trainingId=" + exam.get("trainingId") + ",examId=" + exam.get("taskId")
        + ",status=" + exam.getOrDefault("latestStatus", "UNKNOWN") + ",passed=" + exam.getOrDefault("latestPassed", "UNKNOWN"))
        .collect(java.util.stream.Collectors.joining(";", "[", "]"));
  }
}
