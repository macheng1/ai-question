package com.aiquestion.integration;

import com.aiquestion.common.*;
import jakarta.mail.internet.InternetAddress;
import java.net.URI;
import java.util.List;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/** 仅负责邮件通道，资格筛选及发送记录由业务服务负责。 */
@Component
public class TrainingReminderMailer {
  private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(TrainingReminderMailer.class);
  public record Failure(String email, String reason, boolean uncertain) {}

  private final ObjectProvider<JavaMailSender> senders;
  private final String host, from;

  public TrainingReminderMailer(
      ObjectProvider<JavaMailSender> senders,
      @Value("${spring.mail.host:}") String host,
      @Value("${app.reminder.from:}") String from) {
    this.senders = senders;
    this.host = host;
    this.from = from;
  }

  @jakarta.annotation.PostConstruct
  void logConfiguration() {
    var sender = senders.getIfAvailable();
    log.info("mail event=initialize senderAvailable={} hostConfigured={} fromValid={} reminderConfigured={}",
        sender != null, !host.isBlank(), validEmail(from), configured());
    if (sender instanceof org.springframework.mail.javamail.JavaMailSenderImpl smtp) {
      var properties = smtp.getJavaMailProperties();
      log.info("mail event=configuration port={} auth={} starttls={} ssl={} connectTimeoutMs={} readTimeoutMs={} writeTimeoutMs={}",
          smtp.getPort(), properties.getProperty("mail.smtp.auth"), properties.getProperty("mail.smtp.starttls.enable"),
          properties.getProperty("mail.smtp.ssl.enable"), properties.getProperty("mail.smtp.connectiontimeout"),
          properties.getProperty("mail.smtp.timeout"), properties.getProperty("mail.smtp.writetimeout"));
    }
  }

  public static boolean validEmail(String email) {
    if (email == null
        || email.isBlank()
        || email.length() > 254
        || email.contains("\n")
        || email.contains("\r")) return false;
    try {
      var address = new InternetAddress(email, true);
      address.validate();
      return address.getAddress().equals(email) && email.contains("@");
    } catch (jakarta.mail.internet.AddressException e) {
      return false;
    }
  }

  private static URI validUrl(String value, boolean referer) {
    if (value == null || value.isBlank()) return null;
    try {
      URI uri = URI.create(value.trim());
      if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
          || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getPort() == 0
          || uri.getPort() > 65535 || uri.getRawAuthority().endsWith(":")) return null;
      if (!referer && (uri.getRawQuery() != null || uri.getRawFragment() != null)) return null;
      return uri;
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private static String origin(URI uri) {
    String scheme = uri.getScheme().toLowerCase(java.util.Locale.ROOT);
    int port = uri.getPort();
    boolean standard = port == -1 || port == ("https".equals(scheme) ? 443 : 80);
    return scheme + "://" + uri.getHost().toLowerCase(java.util.Locale.ROOT) + (standard ? "" : ":" + port);
  }

  // Next.js 转发时 Host 可能已改为内网地址。优先核对浏览器提供的两个来源。
  private String platformUrl() {
    if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
      var request = attributes.getRequest();
      String source = request.getHeader("Origin");
      String ref = request.getHeader("Referer");
      URI site = validUrl(source == null ? ref : source, source == null);
      String fetchSite = request.getHeader("Sec-Fetch-Site");
      if (site != null && (source == null || site.getRawPath().isEmpty() || site.getRawPath().equals("/"))
          && (fetchSite == null || "same-origin".equals(fetchSite))) {
        String base = origin(site);
        if (source != null && ref != null) {
          URI page = validUrl(ref, true);
          if (page != null && base.equals(origin(page))) return base;
        } else {
          String host = request.getHeader("X-Forwarded-Host");
          if (host == null) host = request.getHeader("Host");
          if (site.getRawAuthority().equalsIgnoreCase(host)) return base;
        }
      }
    }
    throw new BusinessException(ErrorCode.BAD_REQUEST, "无法确认培训链接地址，请从平台页面重新发送");
  }

  public boolean configured() {
    return !host.isBlank() && validEmail(from) && senders.getIfAvailable() != null;
  }

  public String requireConfigured() {
    if (!configured())
      throw new BusinessException(ErrorCode.BAD_REQUEST, "邮件服务未配置完整，请配置发件邮箱");
    return batch.get() == null ? platformUrl() : batch.get().origin;
  }

  private final ThreadLocal<MailBatch> batch = new ThreadLocal<>();

  public <T> T inBatch(String origin, Runnable beforeSend, java.util.concurrent.Callable<T> work) throws Exception {
    if (!(senders.getIfAvailable() instanceof org.springframework.mail.javamail.JavaMailSenderImpl smtp))
      throw new BusinessException(ErrorCode.BAD_REQUEST, "请检查 SMTP 发件服务配置");
    try (var connection = new MailBatch(origin, smtp, beforeSend)) {
      batch.set(connection);
      return work.call();
    } finally {
      batch.remove();
    }
  }

  private void submit(SimpleMailMessage message) {
    if (batch.get() == null) senders.getObject().send(message);
    else batch.get().send(message);
  }

  /** 每个收件人单独发送，返回发送失败的地址，供管理端定向重试。 */
  public List<Failure> sendOverdueRoster(List<String> recipients, byte[] workbook, int rows) {
    return sendRoster(recipients, workbook, rows, "逾期需跟进人员清单", "条培训记录", "逾期情况", true);
  }

  public List<Failure> sendIncompleteRoster(List<String> recipients, byte[] workbook, int rows) {
    return sendRoster(recipients, workbook, rows, "未完成人员清单", "条培训记录", "学习进度", true);
  }

  public List<Failure> sendFailedExamsRoster(List<String> recipients, byte[] workbook, int learnerCount) {
    return sendRoster(recipients, workbook, learnerCount, "考试未通过人员清单", "名学员", "最后一次考试成绩", false);
  }

  private List<Failure> sendRoster(List<String> recipients, byte[] workbook, int rows,
      String title, String unit, String detail, boolean datedFilename) {
    if (recipients == null || recipients.isEmpty())
      throw new BusinessException(ErrorCode.BAD_REQUEST, "请至少选择一个收件邮箱");
    var addresses = new java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
    for (String address : recipients) {
      if (address == null || !validEmail(address.trim()))
        throw new BusinessException(ErrorCode.BAD_REQUEST, "收件邮箱格式有误");
      addresses.add(address.trim());
    }
    var sender = senders.getIfAvailable();
    if (sender == null || host.isBlank() || !validEmail(from))
      throw new BusinessException(ErrorCode.BAD_REQUEST, "请先配置发件邮箱");
    var failed = new java.util.ArrayList<Failure>();
    String suffix = datedFilename ? "_" + java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")) : "";
    String filename = title + suffix + ".xlsx";
    for (String address : addresses) {
      long started = start("roster", address, rows, workbook.length);
      try {
        var message = sender.createMimeMessage();
        var helper = new org.springframework.mail.javamail.MimeMessageHelper(message, true, "UTF-8");
        helper.setFrom(from);
        helper.setTo(address);
        helper.setSubject("【e-learning】" + title);
        helper.setText("您好，附件为培训管理员选送的" + title + "，共 " + rows + " " + unit + "。请查看附件中的培训名称和" + detail + "。");
        helper.addAttachment(filename, new org.springframework.core.io.ByteArrayResource(workbook),
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        if (batch.get() == null) sender.send(message);
        else batch.get().send(message);
        success("roster", address, started);
      } catch (jakarta.mail.MessagingException | org.springframework.mail.MailException e) {
        failed.add(failure("roster", address, started, e));
      }
    }
    return failed;
  }

  public void sendPlainText(String recipients, String subject, String body) {
    if (recipients == null || recipients.isBlank()) throw new IllegalArgumentException("收件邮箱未配置");
    if (senders.getIfAvailable() == null || host.isBlank() || !validEmail(from))
      throw new IllegalStateException("邮件服务未配置完整");
    var message = new SimpleMailMessage();
    message.setFrom(from);
    String[] addresses = java.util.Arrays.stream(recipients.split(","))
        .map(String::trim).filter(TrainingReminderMailer::validEmail).distinct().toArray(String[]::new);
    if (addresses.length == 0) throw new IllegalArgumentException("收件邮箱格式有误");
    message.setTo(addresses);
    message.setSubject(subject.replaceAll("[\\r\\n]", " "));
    message.setText(body);
    senders.getObject().send(message);
  }

  public Failure sendLearnerFailedExams(String email, List<java.util.Map<String,Object>> rows) {
    String baseUrl = requireConfigured();
    var message = new SimpleMailMessage();
    message.setFrom(from);
    message.setTo(email);
    message.setSubject("【e-learning】考试未通过提醒");
    var body = new StringBuilder().append(rows.get(0).get("name"))
        .append("，您好！\n\n您在以下培训中的考试次数已用完，最后一次考试未通过。\n");
    for (var row : rows) {
      body.append("\n").append(row.get("trainingName"));
      if (row.get("examName") instanceof String exam && !exam.isBlank())
        body.append("（").append(exam).append("）");
      if (Boolean.TRUE.equals(row.get("examEntryOpen")))
        body.append("\n").append(baseUrl).append("/training/").append(row.get("trainingId"));
      body.append("\n");
    }
    message.setText(body.append("\n请登录学员个人中心，在「我的培训」中找到对应培训，点击「查看详情」。\n")
        .append(baseUrl).append("/learner-login\n")
        .append("\n如需了解补考安排或对考试结果有疑问，请联系培训管理员。").toString());
    return deliverLearner(message, email, rows.size());
  }

  public Failure sendLearnerOverdue(String email, List<java.util.Map<String,Object>> rows) {
    return sendLearnerReminder(email, rows, true);
  }

  public Failure sendLearnerIncomplete(String email, List<java.util.Map<String,Object>> rows) {
    return sendLearnerReminder(email, rows, false);
  }

  private Failure sendLearnerReminder(String email, List<java.util.Map<String,Object>> rows, boolean overdue) {
    String baseUrl = requireConfigured();
    var message = new SimpleMailMessage();
    message.setFrom(from);
    message.setTo(email);
    message.setSubject(overdue ? "【e-learning】培训逾期提醒" : "【e-learning】培训学习提醒");
    var body = new StringBuilder().append(rows.get(0).get("name")).append(overdue
        ? "，您好：\n以下是您尚未完成的逾期事项：\n"
        : "，您好！\n\n您还有以下培训尚未完成，请查看培训详情，并按要求完成学习及相关考试。\n");
    for (var row : rows) {
      body.append("\n").append(row.get("trainingName"));
      if (overdue) {
        body.append("：");
        if (row.get("overdueReasons") instanceof List<?> reasons)
          body.append(String.join("、", reasons.stream().map(String::valueOf).toList()));
      }
      body.append("\n").append(baseUrl).append("/training/").append(row.get("trainingId")).append("\n");
    }
    message.setText(body.append(overdue ? "\n如需继续学习或考试，请联系培训管理员。"
        : "\n如培训已结束或您无法继续学习，请联系培训管理员。").toString());
    return deliverLearner(message, email, rows.size());
  }

  private Failure deliverLearner(SimpleMailMessage message, String email, int count) {
    long started = start("learner", email, count, 0);
    try {
      submit(message);
      success("learner", email, started);
      return null;
    } catch (org.springframework.mail.MailException e) {
      return failure("learner", email, started, e);
    }
  }

  public void send(
      String email,
      String name,
      long trainingId,
      String title,
      List<String> reasons,
      String trainingEnd,
      String examEnd) {
    String baseUrl = requireConfigured();
    var message = new SimpleMailMessage();
    message.setFrom(from);
    message.setTo(email);
    message.setSubject("【e-learning】培训逾期提醒：" + title.replaceAll("[\\r\\n]", " "));
    message.setText(
        name
            + "，您好：\n\n您参加的以下培训仍有逾期需跟进事项，请查看详情，并联系培训管理员确认后续安排。\n\n培训名称："
            + title
            + "\n逾期事项："
            + String.join("、", reasons)
            + "\n培训结束时间："
            + trainingEnd
            + "\n考试结束时间："
            + examEnd
            + "\n\n查看培训详情与回看材料：\n"
            + baseUrl
            + "/training/"
            + trainingId
            + "\n\n培训结束后可回看材料，不再记录学习进度或参加考试。如需继续学习或考试，请联系培训管理员。"
            + "\n\n如您已完成相关事项但状态未更新，请联系培训管理员核实。"
            + "\n\ne-learning 企业培训与考试平台");
    long started = start("training", email, 1, 0);
    try {
      submit(message);
      success("training", email, started);
    } catch (org.springframework.mail.MailException e) {
      failure("training", email, started, e);
      throw e;
    }
  }

  private long start(String action, String email, int rows, int bytes) {
    log.info("mail event=send action={} recipient={} rows={} attachmentBytes={} phase=start", action, masked(email), rows, bytes);
    return System.nanoTime();
  }

  private void success(String action, String email, long started) {
    log.info("mail event=send action={} recipient={} result=accepted elapsedMs={}", action, masked(email), (System.nanoTime() - started) / 1_000_000);
  }

  private Failure failure(String action, String email, long started, Exception error) {
    String reason = MailFailureDetails.describe(error);
    boolean uncertain = MailFailureDetails.uncertain(error);
    log.error("mail event=send action={} recipient={} result={} elapsedMs={} reason={} causes={} locations={}",
        action, masked(email), uncertain ? "unknown" : "failed", (System.nanoTime() - started) / 1_000_000, reason,
        MailFailureDetails.causes(error).stream().map(e -> e.getClass().getName()).toList(),
        MailFailureDetails.causes(error).stream().map(e -> java.util.Arrays.stream(e.getStackTrace()).limit(8).toList()).toList());
    return new Failure(email, reason, uncertain);
  }

  private static String masked(String email) {
    return email == null ? "missing" : "recipient-" + Integer.toUnsignedString(email.toLowerCase(java.util.Locale.ROOT).hashCode(), 16);
  }
}
