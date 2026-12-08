package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aiquestion.common.BackendLogContext;
import com.aiquestion.common.BusinessException;
import com.aiquestion.repository.PreOnboardingIntegrationRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HrLogTest {
  @Test void authAndBackgroundRetriesAreSearchableOnlyUnderTheirOwnEnterprise(@TempDir Path directory) {
    var archive = new BackendLogArchive(new ObjectMapper(), directory.toString(), 7, 1000000, true);
    var logs = new BackendLogService(100, 30);
    logs.setArchive(archive);
    archive.start();
    logs.attach();
    try {
      var repository = mock(PreOnboardingIntegrationRepository.class);
      var push = new PreOnboardingIntegrationService(repository, mock(RequiredTrainingAssignmentService.class),
          11, "configured-test-secret", "");
      BackendLogContext.begin("/integration/pre-onboarding/employees");
      BackendLogContext.bind(99);
      BackendLogContext.trace("hr-test-trace");
      assertThrows(BusinessException.class, () -> push.authenticate("supplied-test-secret", "127.0.0.1"));
      assertEquals(99L, BackendLogContext.owner());
      assertEquals(1, logs.read(11, 0, "WARN", "hr.auth", "hr-test-trace", 20).entries().size());
      BackendLogContext.clear();

      when(repository.findPendingCallbacks(20)).thenReturn(List.of(Map.of("id", 7L, "enterpriseId", 12L,
          "employeeId", 42L, "requestId", "safe-request-7", "batchCode", "TEST-001",
          "payload", Map.of("userIdentity", Map.of("phone", "private-invalid-phone"), "result", "PASS"))));
      when(repository.claimCallback(eq(7L), eq("safe-request-7"), anyString())).thenReturn(1);
      new PreOnboardingCallbackService(repository, mock(LaixinTokenService.class), "http://localhost", "ops",
          false, true, 60000, 60000, 60000).dispatch();
      verify(repository).markCallbackRetry(eq(7L), eq("safe-request-7"), anyString(), eq(1),
          org.mockito.ArgumentMatchers.<Integer>isNull(), anyString());
      assertNull(BackendLogContext.owner());
      assertTrue(logs.read(11, 0, null, "safe-request-7", null, 20).entries().isEmpty());
      assertTrue(logs.read(99, 0, null, "hr.", null, 20).entries().isEmpty());
    } finally {
      BackendLogContext.clear();
      logs.detach();
      archive.close();
    }
    long end = System.currentTimeMillis() + 1000;
    var auth = archive.read(11, end - 60000, end, null, "hr.auth", null, null, 20).entries();
    assertEquals(1, auth.size());
    assertFalse(auth.toString().contains("test-secret"));
    var retries = archive.read(12, end - 60000, end, "WARN", "safe-request-7", null, null, 20).entries();
    assertEquals(1, retries.size());
    assertFalse(retries.toString().contains("private-invalid-phone"));
  }
}
