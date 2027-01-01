package com.aiquestion.service;

import com.aiquestion.repository.PreOnboardingResultRepository;
import com.aiquestion.repository.RepositoryRows;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PreOnboardingResultService {
  private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PreOnboardingResultService.class);
  private final PreOnboardingResultRepository persistence;
  private final ObjectMapper mapper;
  private final String operator;
  private final boolean printCost;

  public PreOnboardingResultService(PreOnboardingResultRepository persistence, ObjectMapper mapper,
      @Value("${integration.pre-onboarding.laixin-operator:}") String operator,
      @Value("${integration.pre-onboarding.laixin-print-cost:false}") boolean printCost) {
    this.persistence = persistence;
    this.mapper = mapper;
    this.operator = operator == null ? "" : operator.trim();
    this.printCost = printCost;
  }

  @Transactional
  public void onExamSubmitted(long employeeId, long taskId) {
    evaluate(employeeId, taskId, "submission");
  }

  @Transactional
  public void evaluate(long employeeId, long taskId, String trigger) {
    var employeeRows = persistence.findEmployee(employeeId);
    if (employeeRows.isEmpty()) {
      var owners = persistence.findEmployeeOwner(employeeId);
      if (owners.isEmpty())
        log.warn("hr.result skipped employeeId={} taskId={} trigger={} reason=employee_not_found", employeeId, taskId, trigger);
      else
        HrLog.warn(owners.get(0), "hr.result skipped employeeId={} taskId={} trigger={} reason=employee_not_hr", employeeId, taskId, trigger);
      return;
    }
    var employee = employeeRows.get(0);
    long owner = RepositoryRows.longValue(employee, "enterpriseId");
    var required = persistence.findRequiredExams(employeeId);
    if (required.stream().noneMatch(exam -> RepositoryRows.longValue(exam, "taskId") == taskId)) {
      HrLog.warn(owner, "hr.result skipped employeeId={} taskId={} trigger={} reason=exam_not_in_assigned_scope", employeeId, taskId, trigger);
      return;
    }
    evaluate(employeeId, taskId, trigger, employee, required, false);
  }

  public enum QueueStatus { QUEUED, ALREADY_QUEUED, ALREADY_SENT, SKIPPED, ERROR }

  public record QueueResult(long employeeId, QueueStatus status, String result, List<String> reasons) {}

  @Transactional(isolation = Isolation.READ_COMMITTED)
  public QueueResult queueFromMaintenance(long owner, long employeeId) {
    var employeeRows = persistence.findEmployee(employeeId);
    if (employeeRows.isEmpty() || RepositoryRows.longValue(employeeRows.get(0), "enterpriseId") != owner) {
      return new QueueResult(employeeId, QueueStatus.SKIPPED, null, List.of("学员不存在或不是本企业的 HR 来源学员"));
    }
    var required = persistence.findRequiredExams(employeeId);
    if (required.isEmpty()) {
      return new QueueResult(employeeId, QueueStatus.SKIPPED, null, List.of("没有已分配的培训考试"));
    }
    long taskId = required.stream().mapToLong(exam -> RepositoryRows.longValue(exam, "taskId")).min().orElseThrow();
    return evaluate(employeeId, taskId, "maintenance_batch", employeeRows.get(0), required, true);
  }

  private QueueResult evaluate(long employeeId, long taskId, String trigger, Map<String, Object> employee,
      List<Map<String, Object>> required, boolean manual) {
    long owner = RepositoryRows.longValue(employee, "enterpriseId");
    HrLog.info(owner, "hr.result scope batch={} employeeId={} trigger={} exams={}",
        employee.get("batchCode"), employeeId, trigger, describeExams(required));
    HrLog.info(owner, "hr.result evaluating batch={} employeeId={} examId={} trigger={} requiredExams={}",
        employee.get("batchCode"), employeeId, taskId, trigger, required.size());
    boolean allPassed = true;
    var reasons = new ArrayList<String>();
    for (var exam : required) {
      var attempts = persistence.findLatestAttempt(employeeId, RepositoryRows.longValue(exam, "taskId"));
      // 新一轮正在作答或待阅时，不能用上一轮成绩提前结算。
      if (attempts.isEmpty() || !"SUBMITTED".equals(attempts.get(0).get("status"))) {
        HrLog.info(owner, "hr.result blocked employeeId={} trainingId={} examId={} reason={} attemptStatus={}", employeeId,
            exam.get("trainingId"), exam.get("taskId"), attempts.isEmpty() ? "not_started" : "attempt_not_submitted",
            attempts.isEmpty() ? "NONE" : attempts.get(0).get("status"));
        String reason = attempts.isEmpty() ? "尚未考试"
            : "PENDING_REVIEW".equals(attempts.get(0).get("status")) ? "等待阅卷" : "尚未形成交卷结果";
        reasons.add(examReason(exam, reason));
        continue;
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
        reasons.add(examReason(exam, "未通过，仍可重考（已用 " + latest.get("attemptCount") + "/" + exam.get("maxAttempts") + " 次）"));
        continue;
      }
      HrLog.info(owner, "hr.result exam_final employeeId={} trainingId={} examId={} status={} passed={} used={} limit={} expired={}",
          employeeId, exam.get("trainingId"), exam.get("taskId"), latest.get("status"), latest.get("passed"),
          latest.get("attemptCount"), exam.get("maxAttempts"), exam.get("expired"));
      allPassed = false;
    }
    if (!reasons.isEmpty()) {
      HrLog.info(owner, "hr.result waiting employeeId={} taskId={} reason=exam_scope_blocked", employeeId, taskId);
      return new QueueResult(employeeId, QueueStatus.SKIPPED, null, List.copyOf(reasons));
    }
    String result = allPassed ? "PASS" : "FAIL";
    var existingTasks = persistence.findCallbackTask(employeeId);
    var existing = existingTasks.isEmpty() ? Map.<String, Object>of() : existingTasks.get(0);
    boolean sameResult = result.equals(existing.get("result"));
    if (manual && isQueued(existing)) return existingQueueResult(employeeId, result, existing);
    if (sameResult && (!manual || !"FAILED".equals(existing.get("status")))) {
      HrLog.info(owner, "hr.result unchanged employeeId={} result={} callbackStatus={}", employeeId, result, existing.get("status"));
      return existingQueueResult(employeeId, result, existing);
    }
    String batchCode = String.valueOf(employee.getOrDefault("batchCode", ""));
    String requestId = "AIQ-RESULT-" + employeeId + "-" + taskId + "-" + (manual ? UUID.randomUUID() : System.currentTimeMillis());
    Map<String, Object> mainTable = new LinkedHashMap<>();
    mainTable.put("pxzt", allPassed ? "0" : "1");
    mainTable.put("yddh", employee.get("phone"));
    Map<String, Object> datajson = new LinkedHashMap<>();
    datajson.put("operationinfo", Map.of("printCost", String.valueOf(printCost)));
    datajson.put("datas", List.of(Map.of("mainTable", mainTable)));
    datajson.put("header", Map.of("operator", operator));
    Map<String, Object> callbackRequest = new LinkedHashMap<>();
    callbackRequest.put("access_token", "[发送时动态获取，不落库]");
    callbackRequest.put("datajson", datajson);
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("requestId", requestId); payload.put("batchCode", batchCode); payload.put("employeeId", employeeId);
    payload.put("result", result); payload.put("completedAt", OffsetDateTime.now().toString());
    payload.put("callbackRequest", callbackRequest);
    try {
      String json = mapper.writeValueAsString(payload);
      if (manual && !existing.isEmpty()) {
        if (persistence.requeueCallbackTask(owner, employeeId, RepositoryRows.string(existing, "requestId"), batchCode, requestId, result, json) == 0)
          return concurrentQueueResult(employeeId, result);
      } else if (manual || persistence.updateCallbackTask(employeeId, requestId, result, json) == 0) {
        persistence.insertCallbackTask(owner, employeeId, batchCode, requestId, result, json);
      }
      HrLog.info(owner, "hr.result queued batch={} employeeId={} examId={} requestId={} result={} trigger={}", batchCode, employeeId, taskId, requestId, result, trigger);
      HrLog.transaction(owner, "callback", requestId);
      return new QueueResult(employeeId, QueueStatus.QUEUED, result, List.of());
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException("无法生成结果回传任务", e);
    } catch (org.springframework.dao.DuplicateKeyException ignored) {
      HrLog.info(owner, "hr.result duplicate employeeId={} requestId={}", employeeId, requestId);
      // A unique employee callback task makes the completion hook idempotent.
      return manual ? concurrentQueueResult(employeeId, result) : null;
    }
  }

  private QueueResult concurrentQueueResult(long employeeId, String result) {
    var current = persistence.findCallbackTask(employeeId);
    if (!current.isEmpty()) return existingQueueResult(employeeId, result, current.get(0));
    return new QueueResult(employeeId, QueueStatus.ERROR, result, List.of("任务已变化，请刷新后重试"));
  }

  private static boolean isQueued(Map<String, Object> task) {
    return "PENDING".equals(task.get("status")) || "PROCESSING".equals(task.get("status"));
  }

  private static QueueResult existingQueueResult(long employeeId, String result, Map<String, Object> task) {
    String taskResult = RepositoryRows.string(task, "result");
    if (isQueued(task)) return new QueueResult(employeeId, QueueStatus.ALREADY_QUEUED, taskResult, List.of());
    if ("SENT".equals(task.get("status")) && result.equals(taskResult))
      return new QueueResult(employeeId, QueueStatus.ALREADY_SENT, taskResult, List.of());
    return new QueueResult(employeeId, QueueStatus.SKIPPED, result, List.of("回传任务当前状态不允许重新入队"));
  }

  private static String examReason(Map<String, Object> exam, String reason) {
    return "培训 " + exam.get("trainingId") + " / 考试 " + exam.get("taskId") + "：" + reason;
  }

  private static String describeExams(List<Map<String, Object>> exams) {
    return exams.stream().map(exam -> "trainingId=" + exam.get("trainingId") + ",examId=" + exam.get("taskId")
        + ",status=" + exam.getOrDefault("latestStatus", "UNKNOWN") + ",passed=" + exam.getOrDefault("latestPassed", "UNKNOWN"))
        .collect(java.util.stream.Collectors.joining(";", "[", "]"));
  }
}
