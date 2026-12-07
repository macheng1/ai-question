package com.aiquestion.service;

import com.aiquestion.repository.PreOnboardingResultRepository;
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
    var employeeRows = persistence.findEmployee(employeeId);
    if (employeeRows.isEmpty()) return;
    var employee = employeeRows.get(0);
    var required = persistence.findRequiredExamIds(employeeId);
    if (required.isEmpty()) return;
    boolean allCompleted = true;
    boolean allPassed = true;
    for (var exam : required) {
      long id = ((Number) exam.get("taskId")).longValue();
      var results = persistence.findExamResults(employeeId, id);
      if (results.isEmpty()) { allCompleted = false; break; }
      Object passed = results.get(0).get("passed");
      if (!(passed instanceof Boolean b ? b : "1".equals(String.valueOf(passed)))) allPassed = false;
    }
    if (!allCompleted) return;
    String result = allPassed ? "PASS" : "FAIL";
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
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException("无法生成结果回传任务", e);
    } catch (org.springframework.dao.DuplicateKeyException ignored) {
      // A unique employee callback task makes the completion hook idempotent.
    }
  }
}
