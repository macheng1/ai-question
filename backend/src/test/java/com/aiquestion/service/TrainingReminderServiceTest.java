package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aiquestion.common.*;
import com.aiquestion.integration.TrainingReminderMailer;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.aiquestion.repository.TrainingReminderRepository;

class TrainingReminderServiceTest {
  @Test
  void permissionCheckedBeforeReadingRecipients() {
    var jdbc = mock(TrainingReminderRepository.class);
    var trainings = mock(TrainingService.class);
    doThrow(new BusinessException(ErrorCode.NOT_FOUND)).when(trainings).requirePublished(1L, 2L);
    var service =
        new TrainingReminderService(
            jdbc, trainings, mock(TrainingLogService.class), mock(TrainingReminderMailer.class));
    assertThrows(BusinessException.class, () -> service.preview(1, 2));
    verifyNoInteractions(jdbc);
  }

  @Test
  void invalidSelectionCannotSend() {
    var mailer = mock(TrainingReminderMailer.class);
    var service =
        new TrainingReminderService(
            mock(TrainingReminderRepository.class),
            mock(TrainingService.class),
            mock(TrainingLogService.class),
            mailer);
    assertThrows(
        BusinessException.class,
        () -> service.send(1, 2, new TrainingReminderService.SendRequest("invalid", List.of(1L))));
    verifyNoInteractions(mailer);
  }

  @Test void individualTrainingReminderRespectsResultVisibilityAtSendTime() {
    var repo = mock(TrainingReminderRepository.class);
    var mailer = mock(TrainingReminderMailer.class);
    var service = new TrainingReminderService(repo, mock(TrainingService.class), mock(TrainingLogService.class), mailer);
    when(repo.findReminderCandidates(18L,4L,7L)).thenReturn(List.of(Map.of("id",7L,"name","学员","email","a@example.org")));
    for (boolean visible : List.of(false, true)) {
      when(repo.findTrainingDeadline(18L)).thenReturn(List.of(Map.of(
          "name","礼仪","assessment_id",12L,"exam_end_at",java.time.LocalDateTime.of(2020,1,1,0,0),
          "resultVisible",visible ? 1 : 0)));
      var request = new TrainingReminderService.SendRequest(UUID.randomUUID().toString(), List.of(7L));
      assertEquals("SENT", service.send(18,4,request).get(0).status());
      verify(mailer).send(eq("a@example.org"),eq("学员"),eq(18L),eq("礼仪"),
          eq(List.of(visible ? "考试逾期未通过" : "考试已截止")), anyString(), anyString());
    }
  }

  @Test void timeoutPersistsUnknownInsteadOfFailed() {
    var repo = mock(TrainingReminderRepository.class);
    var mailer = mock(TrainingReminderMailer.class);
    var service = new TrainingReminderService(repo, mock(TrainingService.class), mock(TrainingLogService.class), mailer);
    when(repo.findTrainingDeadline(18L)).thenReturn(List.of(Map.of("name","礼仪","end_at",java.time.LocalDateTime.of(2020,1,1,0,0))));
    when(repo.findReminderCandidates(18L,4L,7L)).thenReturn(List.of(Map.of("id",7L,"name","学员","email","a@example.org")));
    doThrow(new org.springframework.mail.MailSendException("timeout",new java.net.SocketTimeoutException()))
        .when(mailer).send(anyString(),anyString(),eq(18L),anyString(),anyList(),anyString(),anyString());
    var id = UUID.randomUUID().toString();
    var results = service.send(18,4,new TrainingReminderService.SendRequest(id,List.of(7L)));
    assertEquals("UNKNOWN",results.get(0).status());
    verify(repo).updateDelivery(eq("UNKNOWN"),contains("待确认"),eq("UNKNOWN"),eq(18L),eq(7L),eq(id));
  }

  @Test
  void rejectsMissingMalformedAndHeaderInjectedEmails() {
    assertFalse(TrainingReminderMailer.validEmail(null));
    assertFalse(TrainingReminderMailer.validEmail("not-an-email"));
    assertFalse(TrainingReminderMailer.validEmail("one@example.com\r\nBcc: other@example.com"));
    assertTrue(TrainingReminderMailer.validEmail("learner@example.com"));
  }
}
