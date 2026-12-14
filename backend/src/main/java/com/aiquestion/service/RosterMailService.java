package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.integration.TrainingReminderMailer;

import java.io.IOException;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
public class RosterMailService {
  private final DashboardService dashboard;
  private final TrainingReminderMailer mailer;

  public RosterMailService(DashboardService dashboard, TrainingReminderMailer mailer) {
    this.dashboard = dashboard;
    this.mailer = mailer;
  }

  public record Selection(LocalDate start, LocalDate end, Long trainingId, Long departmentId, String category,
                          List<String> records, List<String> recipients, Long employeeId, LocalDate inviteStart, LocalDate inviteEnd) {
    public Selection(LocalDate start, LocalDate end, Long trainingId, Long departmentId, String category,
        List<String> records, List<String> recipients) {
      this(start, end, trainingId, departmentId, category, records, recipients, null, null, null);
    }
  }

  private static String key(Map<String, Object> row) {
    return row.get("trainingId") + "-" + row.get("employeeId");
  }

  public List<String> keys(String scope, long owner, Selection selection) {
    return roster(scope, owner, selection).stream().map(RosterMailService::key).toList();
  }

  public List<TrainingReminderMailer.Failure> email(String scope, long owner, Selection selection) throws IOException {
    var rows = selectedRows(scope, owner, selection);
    if ("incomplete".equals(scope))
      return mailer.sendIncompleteRoster(selection.recipients(), DashboardLogExporter.writeRoster(rows), rows.size());
    return mailer.sendOverdueRoster(selection.recipients(), DashboardLogExporter.writeOverdue(rows), rows.size());
  }

  public record NotifyResult(int sent, int missingEmail, int failed, int unknown, List<String> unsentKeys, List<NotifyFailure> failures) {}
  public record NotifyFailure(long employeeId, String name, String reason) {}

  public NotifyResult notifyLearners(String scope, long owner, Selection selection) {
    var rows = selectedRows(scope, owner, selection);
    var groups = rows.stream().collect(java.util.stream.Collectors.groupingBy(row -> ((Number) row.get("employeeId")).longValue()));
    var emails = dashboard.learnerEmails(owner, groups.keySet());
    var unsent = new java.util.ArrayList<String>();
    int sent = 0, missing = 0, failed = 0, unknown = 0;
    var failures = new java.util.ArrayList<NotifyFailure>();
    for (var group : groups.entrySet()) {
      var personal = group.getValue();
      String email = emails.get(group.getKey());
      if (!TrainingReminderMailer.validEmail(email)) {
        missing++;
        failures.add(new NotifyFailure(group.getKey(), String.valueOf(personal.get(0).get("name")), "学员未填写有效邮箱"));
      } else {
        var issue = "incomplete".equals(scope)
            ? mailer.sendLearnerIncomplete(email, personal) : mailer.sendLearnerOverdue(email, personal);
        if (issue == null) { sent++; continue; }
        failures.add(new NotifyFailure(group.getKey(), String.valueOf(personal.get(0).get("name")), issue.reason()));
        if (issue.uncertain()) { unknown++; continue; }
        failed++;
      }
      personal.forEach(row -> unsent.add(key(row)));
    }
    return new NotifyResult(sent, missing, failed, unknown, unsent, failures);
  }

  private List<Map<String,Object>> roster(String scope, long owner, Selection s) {
    if ("incomplete".equals(scope))
      return dashboard.exportRoster(owner, s.start(), s.end(), s.inviteStart(), s.inviteEnd(), s.trainingId(),
          s.departmentId(), s.category(), "ALL", s.employeeId());
    return dashboard.overdueRows(owner, s.start(), s.end(), s.inviteStart(), s.inviteEnd(), s.trainingId(),
        s.departmentId(), s.category(), s.employeeId());
  }

  private List<Map<String,Object>> selectedRows(String scope, long owner, Selection selection) {
    if (selection.records() == null || selection.records().isEmpty())
      throw new BusinessException(ErrorCode.BAD_REQUEST, "incomplete".equals(scope) ? "请选择未完成记录" : "请选择逾期记录");
    var selected = new HashSet<>(selection.records());
    var rows = roster(scope, owner, selection).stream().filter(row -> selected.contains(key(row))).toList();
    if (rows.size() != selected.size())
      throw new BusinessException(ErrorCode.BAD_REQUEST, "所选名单已变化，请刷新后重新选择");
    return rows;
  }
}
