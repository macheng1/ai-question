package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

import com.aiquestion.common.BusinessException;
import com.aiquestion.repository.PreOnboardingIntegrationRepository;
import java.util.LinkedHashMap;
import java.util.List;
import org.junit.jupiter.api.Test;

class HrCallbackMaintenanceServiceTest {
  @Test
  void listsOnlyRowsReturnedForCurrentEnterprise() {
    var repository = mock(PreOnboardingIntegrationRepository.class);
    when(repository.countFailedCallbacks(11L, "张三")).thenReturn(1L);
    var row = new LinkedHashMap<String, Object>();
    row.put("id", 7L); row.put("employeeId", 8L); row.put("name", "张三");
    row.put("phone", "13800138000"); row.put("batchCode", "NEW202612-001");
    row.put("result", "PASS"); row.put("retryCount", 5); row.put("lastHttpStatus", 500);
    row.put("lastError", "gateway timeout"); row.put("failedAt", "2026-12-08T10:00:00");
    when(repository.findFailedCallbacks(11L, "张三", 20, 20)).thenReturn(List.of(row));

    var page = new HrCallbackMaintenanceService(repository, mock(PreOnboardingResultService.class)).failed(11L, 2, 20, " 张三 ");

    assertEquals(1, page.total());
    assertEquals(7L, page.records().get(0).id());
    verify(repository).findFailedCallbacks(11L, "张三", 20, 20);
    verify(repository, never()).findFailedCallbacks(eq(12L), any(), anyInt(), anyInt());
  }

  @Test
  void restoresOnlyFailedTaskOwnedByCurrentEnterprise() {
    var repository = mock(PreOnboardingIntegrationRepository.class);
    when(repository.resetCallbackForRetry(11L, 7L)).thenReturn(1);
    var service = new HrCallbackMaintenanceService(repository, mock(PreOnboardingResultService.class));

    var result = service.retry(11L, 7L);

    assertEquals("PENDING", result.status());
    verify(repository).resetCallbackForRetry(11L, 7L);
  }

  @Test
  void rejectsTaskThatIsMissingOwnedByAnotherEnterpriseOrNotFailed() {
    var repository = mock(PreOnboardingIntegrationRepository.class);
    var service = new HrCallbackMaintenanceService(repository, mock(PreOnboardingResultService.class));

    assertThrows(BusinessException.class, () -> service.retry(11L, 7L));

    verify(repository).resetCallbackForRetry(11L, 7L);
  }

  @Test
  void batchDeduplicatesAndReportsErrorsPerEmployee() {
    var results = mock(PreOnboardingResultService.class);
    var service = new HrCallbackMaintenanceService(mock(PreOnboardingIntegrationRepository.class), results);
    var queued = new PreOnboardingResultService.QueueResult(8, PreOnboardingResultService.QueueStatus.QUEUED, "PASS", List.of());
    when(results.queueFromMaintenance(11L, 7L)).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("unavailable"));
    when(results.queueFromMaintenance(11L, 8L)).thenReturn(queued);

    var outcomes = service.queueBatch(11L, List.of(7L, 7L, 8L));

    assertEquals(PreOnboardingResultService.QueueStatus.ERROR, outcomes.get(0).status());
    assertEquals(queued, outcomes.get(1));
    verify(results).queueFromMaintenance(11L, 7L);
    verify(results).queueFromMaintenance(11L, 8L);
  }
}
