package com.aiquestion.integration;

import jakarta.mail.MessagingException;
import jakarta.mail.Transport;
import jakarta.mail.internet.MimeMessage;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMailMessage;

/** One worker, one SMTP connection. Never replay a message after an ambiguous failure. */
final class MailBatch implements AutoCloseable {
  private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(MailBatch.class);
  final String origin;
  private final JavaMailSenderImpl sender;
  private Transport transport;
  private final Runnable beforeSend;

  MailBatch(String origin, JavaMailSenderImpl sender, Runnable beforeSend) {
    this.beforeSend = beforeSend;
    this.origin = origin;
    this.sender = sender;
  }

  void send(SimpleMailMessage plain) {
    var message = new MimeMailMessage(sender.createMimeMessage());
    plain.copyTo(message);
    send(message.getMimeMessage());
  }

  void send(MimeMessage message) {
    String phase = "prepare";
    long start = System.nanoTime();
    try {
      message.saveChanges();
      if (transport == null || !transport.isConnected()) {
        close();
        phase = "connect_auth";
        start = System.nanoTime();
        String protocol = sender.getProtocol();
        if (protocol == null) protocol = sender.getSession().getProperty("mail.transport.protocol");
        transport = sender.getSession().getTransport(protocol == null ? "smtp" : protocol);
        transport.connect(sender.getHost(), sender.getPort(), sender.getUsername(), sender.getPassword());
        timing(phase, start, "ok");
      }
      phase = "submit";
      start = System.nanoTime();
      beforeSend.run();
      transport.sendMessage(message, message.getAllRecipients());
      timing(phase, start, "accepted");
    } catch (MessagingException e) {
      timing(phase, start, "failed");
      close();
      throw new MailSendException("SMTP submission failed", e);
    }
  }

  private void timing(String phase, long start, String result) {
    log.info("mail event=smtp phase={} result={} elapsedMs={}", phase, result, (System.nanoTime()-start)/1_000_000);
  }

  public void close() {
    if (transport == null) return;
    long start = System.nanoTime();
    try {
      transport.close();
      timing("close", start, "ok");
    } catch (MessagingException e) {
      timing("close", start, "failed");
    } finally {
      transport = null;
    }
  }
}
