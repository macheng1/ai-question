package com.aiquestion.service;

import static com.aiquestion.service.PreOnboardingResultService.QueueStatus.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aiquestion.repository.PreOnboardingResultRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class HrCallbackBatchQueueTest {
  private final PreOnboardingResultRepository repository = mock(PreOnboardingResultRepository.class);
  private final PreOnboardingResultService service = new PreOnboardingResultService(repository, new ObjectMapper(), "operator", false);

  @Test
  void rejectsEmployeeFromAnotherEnterpriseBeforeReadingExams() {
    when(repository.findEmployee(7L)).thenReturn(List.of(Map.of("enterpriseId", 2L)));
    assertEquals(SKIPPED, service.queueFromMaintenance(3L, 7L).status());
    verify(repository).findEmployee(7L);
    verifyNoMoreInteractions(repository);
  }

  @Test
  void incompleteResultReportsItsBlockingExam() {
    assignedExam();
    var outcome = service.queueFromMaintenance(2L, 7L);
    assertEquals(SKIPPED, outcome.status());
    assertEquals(List.of("培训 10 / 考试 20：尚未考试"), outcome.reasons());
    verify(repository, never()).findCallbackTask(7L);
  }

  @Test
  void createsFinalResultForEmployeeWithoutTask() {
    passedExam();
    assertEquals(QUEUED, service.queueFromMaintenance(2L, 7L).status());
    verify(repository).insertCallbackTask(eq(2L), eq(7L), eq("B1"), anyString(), eq("PASS"), anyString());
  }

  @ParameterizedTest
  @CsvSource({"PENDING, ALREADY_QUEUED", "PROCESSING, ALREADY_QUEUED", "SENT, ALREADY_SENT"})
  void existingQueuedOrSentTaskIsNotChanged(String status, PreOnboardingResultService.QueueStatus expected) {
    passedExam();
    existingTask(status);
    assertEquals(expected, service.queueFromMaintenance(2L, 7L).status());
    verify(repository, never()).requeueCallbackTask(anyLong(), anyLong(), anyString(), anyString(), anyString(), anyString(), anyString());
    verify(repository, never()).insertCallbackTask(anyLong(), anyLong(), anyString(), anyString(), anyString(), anyString());
  }

  @Test
  void requeuesFailedTaskWithSameResult() {
    passedExam();
    existingTask("FAILED");
    when(repository.requeueCallbackTask(eq(2L), eq(7L), eq("old"), eq("B1"), anyString(), eq("PASS"), anyString())).thenReturn(1);
    assertEquals(QUEUED, service.queueFromMaintenance(2L, 7L).status());
    verify(repository).requeueCallbackTask(eq(2L), eq(7L), eq("old"), eq("B1"), anyString(), eq("PASS"), anyString());
  }

  private void assignedExam() {
    when(repository.findEmployee(7L)).thenReturn(List.of(Map.of("enterpriseId", 2L, "batchCode", "B1", "phone", "13000000000")));
    when(repository.findRequiredExams(7L)).thenReturn(List.of(Map.of("trainingId", 10L, "taskId", 20L)));
  }

  private void passedExam() {
    assignedExam();
    when(repository.findLatestAttempt(7L, 20L)).thenReturn(List.of(Map.of("status", "SUBMITTED", "passed", true)));
  }

  private void existingTask(String status) {
    when(repository.findCallbackTask(7L)).thenReturn(List.of(Map.of("requestId", "old", "status", status, "result", "PASS")));
  }
}
