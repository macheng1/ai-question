package com.aiquestion.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.aiquestion.integration.TrainingReminderMailer;
import com.aiquestion.repository.PreOnboardingIntegrationRepository;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PreOnboardingFailureNotificationServiceTest {
  @Test
  void sendsOnlyClaimedFailuresAndIncludesManualRetryInstructions() {
    var repository = mock(PreOnboardingIntegrationRepository.class);
    var mailer = mock(TrainingReminderMailer.class);
    var row = new LinkedHashMap<String, Object>();
    row.put("id", 7L);
    row.put("name", "张三");
    row.put("phone", "13800138000");
    row.put("batchCode", "NEW202612-001");
    row.put("result", "PASS");
    row.put("retryCount", 5);
    row.put("lastHttpStatus", 500);
    row.put("lastError", "gateway timeout");
    when(repository.findFailedCallbacksForNotification(any(), any())).thenReturn(List.of(row));
    when(repository.markFailureNotified(7L)).thenReturn(1);

    var service = new PreOnboardingFailureNotificationService(repository, mailer,
        "ops@example.com", "21:00");
    service.notifyFailedCallbacks();

    verify(mailer).sendPlainText(eq("ops@example.com"), eq("【e-learning】镭芯培训状态回传失败汇总"),
        argThat(body -> body.contains("张三") && body.contains("138****0000")
            && body.contains("callback-tasks/{任务ID}/retry")));
    verify(repository).markFailureNotified(7L);
    verify(repository, never()).clearFailureNotification(anyLong());
  }

  @Test
  void clearsNotificationClaimWhenMailSendingFails() {
    var repository = mock(PreOnboardingIntegrationRepository.class);
    var mailer = mock(TrainingReminderMailer.class);
    var row = Map.<String, Object>of("id", 9L, "phone", "13900139000");
    when(repository.findFailedCallbacksForNotification(any(), any())).thenReturn(List.of(row));
    when(repository.markFailureNotified(9L)).thenReturn(1);
    doThrow(new IllegalStateException("SMTP unavailable")).when(mailer)
        .sendPlainText(any(), any(), any());

    var service = new PreOnboardingFailureNotificationService(repository, mailer,
        "ops@example.com", "21:00");
    service.notifyFailedCallbacks();

    verify(repository).clearFailureNotification(9L);
  }

  @Test
  void doesNotSendWhenRecipientIsNotConfigured() {
    var repository = mock(PreOnboardingIntegrationRepository.class);
    var mailer = mock(TrainingReminderMailer.class);
    var service = new PreOnboardingFailureNotificationService(repository, mailer, "", "21:00");

    service.notifyFailedCallbacks();

    verifyNoInteractions(repository, mailer);
  }
}
