package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

import com.aiquestion.repository.GeneratedId;
import com.aiquestion.repository.PreOnboardingIntegrationRepository;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PreOnboardingIntegrationServiceTest {
  @Test
  void batchSequenceUsesSeparateDailyPrefixesAndPreservesMoreThanThreeDigits() {
    var repository = mock(PreOnboardingIntegrationRepository.class);
    when(repository.findEnterpriseConfig(11L)).thenReturn(List.of(Map.of("id", 21L)));
    when(repository.nextDailySequence(11L, "NEW20261220-")).thenReturn(List.of(1000));
    when(repository.nextDailySequence(11L, "NEW20261221-")).thenReturn(List.of(1));
    doAnswer(invocation -> {
      invocation.<GeneratedId>getArgument(4).setId(31L);
      return 1;
    }).when(repository).insertBatch(eq(11L), eq("HR"), anyString(), eq(1), any());
    var service = new PreOnboardingIntegrationService(repository, mock(RequiredTrainingAssignmentService.class), 11L, "key", "");
    var first = service.push("HR", List.of(new PreOnboardingIntegrationService.EmployeeInput(null, "无效", "bad", null, null, "2026-12-20")));
    var second = service.push("HR", List.of(new PreOnboardingIntegrationService.EmployeeInput(null, "无效", "bad", null, null, "2026-12-21")));
    assertEquals("NEW20261220-1000", first.data().get("batchCode"));
    assertEquals("NEW20261221-001", second.data().get("batchCode"));
  }

  @Test
  void existingPhoneReturnsUnchangedWithoutUpdatingAndRefreshesAssignments() {
    var repository = mock(PreOnboardingIntegrationRepository.class);
    var assignments = mock(RequiredTrainingAssignmentService.class);
    when(repository.findEnterpriseConfig(11L)).thenReturn(List.of(Map.of("id", 21L)));
    when(repository.nextDailySequence(eq(11L), eq("NEW20261220-"))).thenReturn(List.of(1));
    doAnswer(invocation -> {
      invocation.<GeneratedId>getArgument(4).setId(31L);
      return 1;
    }).when(repository).insertBatch(eq(11L), eq("HR"), eq("NEW20261220-001"), eq(1), any());
    var existing = new LinkedHashMap<String, Object>();
    existing.put("id", 41L);
    existing.put("dataSource", "THIRD_PARTY");
    when(repository.findEmployeeByPhone(11L, "13800138000")).thenReturn(List.of(existing));

    var service = new PreOnboardingIntegrationService(repository, assignments, 11L, "key", "");
    var response = service.push("HR", List.of(new PreOnboardingIntegrationService.EmployeeInput(
        null, "张三", "13800138000", "new@example.com", "E1001", "2026-12-20")));

    assertEquals(1, response.data().get("unchanged"));
    assertEquals("NEW20261220-001", response.data().get("batchCode"));
    assertEquals("UNCHANGED", ((List<?>) response.data().get("items")).stream()
        .map(Map.class::cast).findFirst().orElseThrow().get("result"));
    verify(repository, never()).insertEmployee(anyLong(), anyLong(), anyString(), anyString(), any(), any(), anyString(), anyString(), any());
    verify(repository, never()).updateEmployee(anyLong(), anyString(), anyString(), any(), anyString(), anyLong());
    verify(assignments).assignEmployee(41L, 11L, "NEW20261220-001");
  }

  @Test
  void invalidEmployeeDoesNotRejectOtherEmployeesInBatch() {
    var repository = mock(PreOnboardingIntegrationRepository.class);
    var assignments = mock(RequiredTrainingAssignmentService.class);
    when(repository.findEnterpriseConfig(11L)).thenReturn(List.of(Map.of("id", 21L)));
    when(repository.nextDailySequence(eq(11L), eq("NEW20261220-"))).thenReturn(List.of(1));
    doAnswer(invocation -> {
      invocation.<GeneratedId>getArgument(4).setId(31L);
      return 1;
    }).when(repository).insertBatch(eq(11L), eq("HR"), eq("NEW20261220-001"), eq(2), any());
    doAnswer(invocation -> {
      invocation.<GeneratedId>getArgument(8).setId(41L);
      return 1;
    }).when(repository).insertEmployee(eq(11L), eq(21L), eq("张三"), eq("13800138000"),
        isNull(), eq("E1001"), eq("ACTIVE"), eq("THIRD_PARTY"), any());

    var service = new PreOnboardingIntegrationService(repository, assignments, 11L, "key", "");
    var response = service.push("HR", List.of(
        new PreOnboardingIntegrationService.EmployeeInput(null, "无效", "bad", null, null, "2026-12-20"),
        new PreOnboardingIntegrationService.EmployeeInput(null, "张三", "13800138000", null, "E1001", "2026-12-20")));

    assertEquals(1, response.data().get("created"));
    assertEquals(1, response.data().get("failed"));
    verify(assignments).assignEmployee(41L, 11L, "NEW20261220-001");
  }
}
