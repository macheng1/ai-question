package com.aiquestion.integration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.*;
import org.springframework.mail.javamail.JavaMailSender;

class TrainingReminderMailerTest {
  private final org.springframework.mock.web.MockHttpServletRequest request = new org.springframework.mock.web.MockHttpServletRequest();
  private final org.springframework.web.context.request.RequestAttributes previous =
      org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();

  @org.junit.jupiter.api.BeforeEach void bindRequest() {
    request.addHeader("Origin", "https://example.com");
    request.addHeader("Host", "example.com");
    org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
        new org.springframework.web.context.request.ServletRequestAttributes(request));
  }

  @org.junit.jupiter.api.AfterEach void restoreRequest() {
    org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(previous);
  }

  @SuppressWarnings("unchecked")
  private TrainingReminderMailer mailer(JavaMailSender sender) {
    var provider = (ObjectProvider<JavaMailSender>) mock(ObjectProvider.class);
    when(provider.getIfAvailable()).thenReturn(sender);
    when(provider.getObject()).thenReturn(sender);
    return new TrainingReminderMailer(provider, "smtp.example.com", "sender@example.com");
  }

  @Test void rosterRetainsOnlyFailedRecipientsAndContinuesSending() {
    var sender = mock(JavaMailSender.class);
    when(sender.createMimeMessage()).thenAnswer(call -> new MimeMessage(Session.getInstance(new Properties())));
    doThrow(new MailAuthenticationException("private credential")).doNothing().when(sender).send(any(MimeMessage.class));
    var result = mailer(sender).sendOverdueRoster(List.of("a@example.com", "b@example.com"), new byte[]{1}, 2);
    assertEquals(1, result.size());
    assertEquals("a@example.com", result.get(0).email());
    assertTrue(result.get(0).reason().contains("认证失败"));
    verify(sender, times(2)).send(any(MimeMessage.class));
  }

  @Test void forwardingTimeoutIsUnconfirmed() {
    var sender = mock(JavaMailSender.class);
    when(sender.createMimeMessage()).thenAnswer(call -> new MimeMessage(Session.getInstance(new Properties())));
    doThrow(new MailSendException("timeout", new java.net.SocketTimeoutException())).when(sender).send(any(MimeMessage.class));
    var result = mailer(sender).sendIncompleteRoster(List.of("a@example.org"), new byte[]{1}, 1);
    assertTrue(result.get(0).uncertain());
    verify(sender).send(any(MimeMessage.class));
  }

  @Test void learnerReportsErrorAndSuccessSeparately() {
    var sender = mock(JavaMailSender.class);
    doThrow(new MailSendException("failed", new java.net.SocketTimeoutException())).doNothing()
        .when(sender).send(any(SimpleMailMessage.class));
    var mailer = mailer(sender);
    List<Map<String,Object>> rows = List.of(Map.of("name", "学员", "trainingName", "培训", "trainingId", 1));
    var issue = mailer.sendLearnerOverdue("a@example.com", rows);
    assertTrue(issue.uncertain());
    assertTrue(issue.reason().contains("待确认"));
    assertNull(mailer.sendLearnerOverdue("a@example.com", rows));
  }

  @Test void incompleteReminderUsesNeutralCopyAndPersonalTrainingLinks() {
    var sender = mock(JavaMailSender.class);
    assertNull(mailer(sender).sendLearnerIncomplete("a@example.com", List.of(
        Map.of("name","小李","trainingId",1,"trainingName","培训甲","overdueReasons",List.of("考试逾期")),
        Map.of("name","小李","trainingId",2,"trainingName","培训乙"))));
    var captured = org.mockito.ArgumentCaptor.forClass(SimpleMailMessage.class);
    verify(sender).send(captured.capture());
    var mail = captured.getValue();
    assertArrayEquals(new String[]{"a@example.com"}, mail.getTo());
    assertFalse((mail.getSubject()+mail.getText()).contains("逾期"));
    assertTrue(mail.getText().contains("https://example.com/training/1"));
    assertTrue(mail.getText().contains("https://example.com/training/2"));
  }

  @Test void failedExamsIncludeOnlyOpenTrainingLinksAndDoNotPromiseARetake() {
    var sender = mock(JavaMailSender.class);
    assertNull(mailer(sender).sendLearnerFailedExams("learner@example.com", List.of(
        Map.of("name","小李","trainingId",1,"trainingName","培训甲","examName","考试甲","score",43,"examEntryOpen",true),
        Map.of("name","小李","trainingId",2,"trainingName","培训乙","examName","考试乙","examEntryOpen",true),
        Map.of("name","小李","trainingId",3,"trainingName","培训丙","examName","考试丙","examEntryOpen",false))));
    var captured = org.mockito.ArgumentCaptor.forClass(SimpleMailMessage.class);
    verify(sender).send(captured.capture());
    var mail = captured.getValue();
    assertArrayEquals(new String[]{"learner@example.com"}, mail.getTo());
    assertEquals("【e-learning】考试未通过提醒",mail.getSubject());
    assertTrue(mail.getText().contains("考试次数已用完"));
    assertTrue(mail.getText().contains("培训甲（考试甲）\nhttps://example.com/training/1"));
    assertTrue(mail.getText().contains("培训乙（考试乙）\nhttps://example.com/training/2"));
    assertTrue(mail.getText().contains("培训丙（考试丙）"));
    assertFalse(mail.getText().contains("/training/3"));
    assertTrue(mail.getText().contains("https://example.com/learner-login"));
    assertTrue(mail.getText().contains("请联系培训管理员"));
    assertFalse(mail.getText().contains("43"));
    assertFalse(mail.getText().contains("逾期"));
  }

  @Test void closedOrUnknownExamEntriesUseOnlyTheLearnerCenterBehindProxy() {
    var sender = mock(JavaMailSender.class);
    request.removeHeader("Origin");
    request.addHeader("Origin","https://learn.example.org:58460");
    request.addHeader("Referer","https://learn.example.org:58460/profile/dashboard?employeeId=1");
    assertNull(mailer(sender).sendLearnerFailedExams("learner@example.com", List.of(
        Map.of("name","小李","trainingId",1,"trainingName","培训甲","examEntryOpen",false),
        Map.of("name","小李","trainingId",2,"trainingName","培训乙"))));
    var captured = org.mockito.ArgumentCaptor.forClass(SimpleMailMessage.class);
    verify(sender).send(captured.capture());
    var text = captured.getValue().getText();
    assertTrue(text.contains("培训甲"));
    assertTrue(text.contains("培训乙"));
    assertTrue(text.contains("我的培训"));
    assertTrue(text.contains("查看详情"));
    assertEquals(List.of("https://learn.example.org:58460/learner-login"),
        text.lines().filter(line -> line.startsWith("http")).toList());
  }

  @Test void failedExamForwardingUsesSeparateSubjectAndAttachment() throws Exception {
    var sender = mock(JavaMailSender.class);
    var message = new MimeMessage(Session.getInstance(new Properties()));
    when(sender.createMimeMessage()).thenReturn(message);
    assertTrue(mailer(sender).sendFailedExamsRoster(List.of("a@example.com"), new byte[]{1}, 1).isEmpty());
    verify(sender).send(message);
    assertEquals("【e-learning】考试未通过人员清单",message.getSubject());
    var parts = (jakarta.mail.Multipart) message.getContent();
    var body = (jakarta.mail.Multipart) parts.getBodyPart(0).getContent();
    assertTrue(body.getBodyPart(0).getContent().toString().contains("共 1 名学员"));
    assertEquals("考试未通过人员清单.xlsx",jakarta.mail.internet.MimeUtility.decodeText(
        parts.getBodyPart(parts.getCount()-1).getFileName()));
  }

  @Test void usesBrowserSiteAcrossTemplatesBehindProxy() {
    var sender = mock(JavaMailSender.class);
    var mailer = mailer(sender);
    List<Map<String,Object>> rows = List.of(Map.of("name","小李","trainingId",18,"trainingName","礼仪"));
    request.removeHeader("Origin");
    request.addHeader("Origin","https://learn.example.org:58460");
    request.addHeader("Referer","https://learn.example.org:58460/profile/dashboard?employeeId=1");
    request.addHeader("X-Forwarded-Host","inside.example.org:13000");
    mailer.sendLearnerIncomplete("a@example.com",rows);
    mailer.sendLearnerOverdue("a@example.com",rows);
    mailer.send("a@example.com","小李",18,"礼仪",List.of("逾期"),"今天","明天");
    request.removeHeader("Origin");
    request.removeHeader("Referer");
    request.addHeader("Referer","http://inside.example.org:13000/profile/dashboard?employeeId=1");
    mailer.sendLearnerIncomplete("a@example.com",rows);
    var captured = org.mockito.ArgumentCaptor.forClass(SimpleMailMessage.class);
    verify(sender,times(4)).send(captured.capture());
    var messages = captured.getAllValues();
    for (int i=0; i<messages.size(); i++) {
      String base = i<3 ? "https://learn.example.org:58460" : "http://inside.example.org:13000";
      assertTrue(messages.get(i).getText().contains(base+"/training/18"));
      assertFalse(messages.get(i).getText().contains("employeeId"));
    }
  }

  @Test void originAloneRequiresMatchingHostAndRejectsCrossSiteRequests() {
    var mailer = mailer(mock(JavaMailSender.class));
    assertEquals("https://example.com", mailer.requireConfigured());
    request.addHeader("X-Forwarded-Host", "other.example.org");
    assertThrows(com.aiquestion.common.BusinessException.class, mailer::requireConfigured);
    request.removeHeader("X-Forwarded-Host");
    request.addHeader("Sec-Fetch-Site", "cross-site");
    assertThrows(com.aiquestion.common.BusinessException.class, mailer::requireConfigured);
  }

  @Test void refusesMissingOrConflictingOriginsBeforeSending() {
    var sender = mock(JavaMailSender.class);
    var mailer = mailer(sender);
    request.removeHeader("Origin");
    assertThrows(com.aiquestion.common.BusinessException.class, mailer::requireConfigured);
    request.addHeader("Referer","https://example.com/profile/dashboard");
    for (String bad : List.of("https://example.com:8443","https://other.org","https://evil@example.com",
        "null","http://example.com","https://example.com/path","javascript:alert(1)")) {
      request.removeHeader("Origin");
      request.addHeader("Origin",bad);
      assertThrows(com.aiquestion.common.BusinessException.class, mailer::requireConfigured);
    }
    verifyNoInteractions(sender);
  }
}
