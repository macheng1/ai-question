package com.aiquestion.integration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.javamail.*;

class MailLoopbackTest {
  @Test @SuppressWarnings("unchecked")
  void twoSeparateMessagesOverOneLocalConnectionWithoutServletRequest() throws Exception {
    try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
      server.setSoTimeout(4000);
      var transcript = CompletableFuture.supplyAsync(() -> {
        try (var socket = server.accept()) {
          socket.setSoTimeout(4000);
          var in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
          var out = new PrintWriter(socket.getOutputStream(), true);
          out.print("220 localhost SMTP\r\n"); out.flush();
          var commands = new ArrayList<String>();
          boolean data = false;
          for (String line; (line = in.readLine()) != null;) {
            if (data && !line.equals(".")) continue;
            commands.add(line);
            data = line.equals("DATA");
            out.print((data ? "354 continue" : line.equals("QUIT") ? "221 bye" : "250 OK") + "\r\n");
            out.flush();
            if (line.equals("QUIT")) break;
          }
          return commands;
        } catch (IOException ex) { throw new UncheckedIOException(ex); }
      });
      var smtp = new JavaMailSenderImpl();
      smtp.setHost("127.0.0.1");
      smtp.setPort(server.getLocalPort());
      smtp.getJavaMailProperties().setProperty("mail.smtp.timeout","4000");
      smtp.getJavaMailProperties().setProperty("mail.smtp.localhost","localhost");
      var provider = (ObjectProvider<JavaMailSender>) mock(ObjectProvider.class);
      when(provider.getIfAvailable()).thenReturn(smtp);
      var mailer = new TrainingReminderMailer(provider,"localhost","sender@example.org");
      mailer.inBatch("https://learn.example.org:58460", () -> {}, () -> {
        assertEquals("https://learn.example.org:58460",mailer.requireConfigured());
        List<Map<String,Object>> rows = List.of(Map.of("name","学员","trainingName","礼仪","trainingId",18));
        assertNull(mailer.sendLearnerIncomplete("a@example.org",rows));
        assertNull(mailer.sendLearnerOverdue("b@example.org",rows));
        return null;
      });
      var lines = transcript.get(5,TimeUnit.SECONDS);
      assertEquals(2,Collections.frequency(lines,"DATA"));
      assertEquals(1,Collections.frequency(lines,"QUIT"));
      assertEquals(List.of("RCPT TO:<a@example.org>","RCPT TO:<b@example.org>"),
          lines.stream().filter(line -> line.startsWith("RCPT")).toList());
      assertThrows(com.aiquestion.common.BusinessException.class,mailer::requireConfigured);
    }
  }
}
