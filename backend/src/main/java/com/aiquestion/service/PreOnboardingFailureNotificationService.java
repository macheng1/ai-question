package com.aiquestion.service;

import com.aiquestion.integration.TrainingReminderMailer;
import com.aiquestion.repository.PreOnboardingIntegrationRepository;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 每晚汇总已达到自动重试上限的镭芯回传失败任务。 */
@Service
public class PreOnboardingFailureNotificationService {
  private static final Logger log = LoggerFactory.getLogger(PreOnboardingFailureNotificationService.class);
  private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
  private final PreOnboardingIntegrationRepository persistence;
  private final TrainingReminderMailer mailer;
  private final String recipients;

  public PreOnboardingFailureNotificationService(
      PreOnboardingIntegrationRepository persistence,
      TrainingReminderMailer mailer,
      @Value("${integration.pre-onboarding.failure-notify-to:}") String recipients,
      @Value("${integration.pre-onboarding.failure-notify-time:21:00}") String notifyTime) {
    this.persistence = persistence;
    this.mailer = mailer;
    this.recipients = recipients == null ? "" : recipients.trim();
  }

  @Scheduled(cron = "${integration.pre-onboarding.failure-notify-cron:0 0 21 * * *}", zone = "Asia/Shanghai")
  public void notifyFailedCallbacks() {
    if (recipients.isBlank()) return;
    LocalDate today = LocalDate.now(ZONE);
    List<Map<String, Object>> failures = persistence.findFailedCallbacksForNotification();
    if (failures.isEmpty()) return;
    List<Map<String, Object>> claimed = failures.stream()
        .filter(row -> persistence.markFailureNotified(((Number) row.get("id")).longValue()) == 1).toList();
    if (claimed.isEmpty()) return;
    String body = buildBody(today, claimed);
    try {
      mailer.sendPlainText(recipients, "【e-learning】镭芯培训状态回传失败汇总", body);
      for (var row : claimed) HrLog.info(com.aiquestion.repository.RepositoryRows.longValue(row, "enterpriseId"),
          "hr.notification sent taskId={} batch={} attempts={}", row.get("id"), row.get("batchCode"), row.get("retryCount"));
      log.warn("镭芯回传失败通知邮件已发送: count={}", claimed.size());
    } catch (RuntimeException error) {
      claimed.forEach(row -> persistence.clearFailureNotification(((Number) row.get("id")).longValue()));
      for (var row : claimed) HrLog.warn(com.aiquestion.repository.RepositoryRows.longValue(row, "enterpriseId"),
          "hr.notification failed taskId={} batch={} type={}", row.get("id"), row.get("batchCode"), error.getClass().getSimpleName());
      log.error("镭芯回传失败通知邮件发送失败 type={}", error.getClass().getSimpleName());
    }
  }

  private String buildBody(LocalDate date, List<Map<String, Object>> rows) {
    StringBuilder body = new StringBuilder("您好，以下是截至 ").append(date).append(" 当前仍未通知的镭芯培训状态回传失败任务：\n\n");
    for (Map<String, Object> row : rows) {
      body.append("任务ID：").append(row.get("id"))
          .append("，姓名：").append(row.getOrDefault("name", ""))
          .append("，手机号：").append(mask(String.valueOf(row.getOrDefault("phone", ""))))
          .append("，批次：").append(row.getOrDefault("batchCode", ""))
          .append("，结果：").append(row.getOrDefault("result", ""))
          .append("，失败次数：").append(row.getOrDefault("retryCount", ""))
          .append("，HTTP：").append(row.getOrDefault("lastHttpStatus", ""))
          .append("，原因：").append(row.getOrDefault("lastError", "")).append("\n");
    }
    body.append("\n处理建议：\n")
        .append("1. 检查镭芯接口、网络、OAuth 配置和员工手机号。\n")
        .append("2. 问题解决后，使用管理员身份调用后端接口：\n")
        .append("   POST /api/integration/pre-onboarding/callback-tasks/{任务ID}/retry\n")
        .append("3. 接口会将任务恢复为待回传并重置自动重试次数，系统会在下一次扫描时重新发送。\n")
        .append("该接口不在前端页面展示。");
    return body.toString();
  }

  private static String mask(String phone) {
    return phone != null && phone.length() >= 7 ? phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4) : "****";
  }
}
