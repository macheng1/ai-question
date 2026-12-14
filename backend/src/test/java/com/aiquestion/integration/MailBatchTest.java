package com.aiquestion.integration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import jakarta.mail.*;
import jakarta.mail.internet.MimeMessage;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;

class MailBatchTest {
  @Test void sharesConnectionButSeparatesRecipientsAndNeverReplaysFailure() throws Exception {
    var sender = mock(JavaMailSenderImpl.class);
    var session = mock(Session.class);
    var first = mock(Transport.class);
    var second = mock(Transport.class);
    when(sender.getSession()).thenReturn(session);
    when(sender.createMimeMessage()).thenAnswer(call -> new MimeMessage(Session.getInstance(new Properties())));
    when(session.getTransport("smtp")).thenReturn(first,second);
    when(first.isConnected()).thenReturn(true);
    doNothing().doThrow(new MessagingException("connection lost")).when(first).sendMessage(any(),any());
    var plain = new SimpleMailMessage();
    plain.setFrom("sender@example.org");
    plain.setSubject("培训提醒");
    plain.setText("学习链接");
    var heartbeat = mock(Runnable.class);
    try (var batch = new MailBatch("https://example.org", sender, heartbeat)) {
      plain.setTo("a@example.org");
      batch.send(plain);
      plain.setTo("b@example.org");
      assertThrows(MailSendException.class, () -> batch.send(plain));
      plain.setTo("c@example.org");
      batch.send(plain);
    }
    var addresses = org.mockito.ArgumentCaptor.forClass(Address[].class);
    verify(first,times(2)).sendMessage(any(),addresses.capture());
    verify(second).sendMessage(any(),addresses.capture());
    assertEquals(java.util.List.of("a@example.org","b@example.org","c@example.org"),
        addresses.getAllValues().stream().map(a -> { assertEquals(1,a.length); return a[0].toString(); }).toList());
    verify(heartbeat, times(3)).run();
    verify(first).close();
    verify(second).close();
  }
}
