package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.integration.TrainingReminderMailer;
import com.fasterxml.jackson.annotation.JsonInclude;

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
                          List<String> records, List<String> recipients, Long employeeId, LocalDate inviteStart, LocalDate inviteEnd,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String pendingLearnerStatus,
                          @JsonInclude(JsonInclude.Include.NON_NULL) LocalDate effectiveStart,
                          @JsonInclude(JsonInclude.Include.NON_NULL) LocalDate effectiveEnd) {
    public static Selection from(DashboardFilters f) {
      return new Selection(f.start(), f.end(), f.trainingId(), f.departmentId(), f.category(), null, null,
          f.employeeId(), f.inviteStart(), f.inviteEnd(), null, f.effectiveStart(), f.effectiveEnd());
    }

    DashboardFilters filters() {
      return new DashboardFilters(start, end, inviteStart, inviteEnd, trainingId, departmentId, category, employeeId,
          effectiveStart, effectiveEnd);
    }

    public Selection(LocalDate start, LocalDate end, Long trainingId, Long departmentId, String category,
        List<String> records, List<String> recipients, Long employeeId, LocalDate inviteStart, LocalDate inviteEnd,
        String pendingLearnerStatus) {
      this(start, end, trainingId, departmentId, category, records, recipients, employeeId, inviteStart, inviteEnd,
          pendingLearnerStatus, null, null);
    }

    public Selection(LocalDate start, LocalDate end, Long trainingId, Long departmentId, String category,
        List<String> records, List<String> recipients, Long employeeId, LocalDate inviteStart, LocalDate inviteEnd) {
      this(start, end, trainingId, departmentId, category, records, recipients, employeeId, inviteStart, inviteEnd, null);
    }

    public Selection(LocalDate start, LocalDate end, Long trainingId, Long departmentId, String category,
        List<String> records, List<String> recipients) {
      this(start, end, trainingId, departmentId, category, records, recipients, null, null, null);
    }
  }

  private static String key(Map<String, Object> row) {
    return row.get("trainingId") + "-" + row.get("employeeId");
  }

  static boolean supports(String scope) {
    return "incomplete".equals(scope) || "overdue".equals(scope) || "failedExams".equals(scope);
  }

  public List<String> keys(String scope, long owner, Selection selection) {
    return roster(scope, owner, selection).stream().map(RosterMailService::key).toList();
  }

  public List<TrainingReminderMailer.Failure> email(String scope, long owner, Selection selection) throws IOException {
    var rows = selectedRows(scope, owner, selection);
    if ("failedExams".equals(scope)) {
      var roster = DashboardLogExporter.failedExamRoster(rows);
      return mailer.sendFailedExamsRoster(selection.recipients(), roster.content(), roster.learnerCount());
    }
    if ("incomplete".equals(scope))
      return mailer.sendIncompleteRoster(selection.recipients(), DashboardLogExporter.writeRoster(rows), rows.size());
    return mailer.sendOverdueRoster(selection.recipients(), DashboardLogExporter.writeOverdue(rows), rows.size());
  }

  public record NotifyResult(int sent, int missingEmail, int failed, int unknown, int skippedUnpublished,
                             List<String> unsentKeys, List<NotifyFailure> failures) {}
  public record NotifyFailure(long employeeId, String name, String reason) {}

  public NotifyResult notifyLearners(String scope, long owner, Selection selection) {
    var selected = selectedRows(scope, owner, selection);
    // 先校验完整选择，再逐场检查公布设置。同一学员的其他已公布考试仍可合并通知。
    var rows = "failedExams".equals(scope)
        ? selected.stream().filter(row -> Boolean.TRUE.equals(row.get("resultVisible"))).toList()
        : selected;
    int skippedUnpublished = selected.size() - rows.size();
    if (rows.isEmpty()) return new NotifyResult(0, 0, 0, 0, skippedUnpublished, List.of(), List.of());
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
        var issue = switch (scope) {
          case "incomplete" -> mailer.sendLearnerIncomplete(email, personal);
          case "failedExams" -> mailer.sendLearnerFailedExams(email, personal);
          default -> mailer.sendLearnerOverdue(email, personal.stream().map(RosterMailService::learnerOverdueRow).toList());
        };
        if (issue == null) { sent++; continue; }
        failures.add(new NotifyFailure(group.getKey(), String.valueOf(personal.get(0).get("name")), issue.reason()));
        if (issue.uncertain()) { unknown++; continue; }
        failed++;
      }
      personal.forEach(row -> unsent.add(key(row)));
    }
    return new NotifyResult(sent, missing, failed, unknown, skippedUnpublished, unsent, failures);
  }

  private static Map<String,Object> learnerOverdueRow(Map<String,Object> row) {
    if (!(row.get("overdueReasons") instanceof List<?> reasons) || Boolean.TRUE.equals(row.get("resultVisible"))) return row;
    var copy = new java.util.LinkedHashMap<>(row);
    copy.put("overdueReasons", TrainingReminderRules.learnerReasons(reasons, false));
    return copy;
  }

  private List<Map<String,Object>> roster(String scope, long owner, Selection s) {
    if (!supports(scope)) throw new BusinessException(ErrorCode.BAD_REQUEST, "名单类型无效");
    if (s.pendingLearnerStatus() != null) {
      if (!"incomplete".equals(scope)) throw new BusinessException(ErrorCode.BAD_REQUEST, "名单不支持人员状态筛选");
      return dashboard.pendingAssignments(owner, s.filters(), s.pendingLearnerStatus());
    }
    if ("failedExams".equals(scope)) return dashboard.exportFailedExams(owner, s.filters());
    if ("incomplete".equals(scope)) return dashboard.exportRoster(owner, s.filters(), "ALL");
    return dashboard.overdueRows(owner, s.filters());
  }

  private List<Map<String,Object>> selectedRows(String scope, long owner, Selection selection) {
    if (selection.records() == null || selection.records().isEmpty())
      throw new BusinessException(ErrorCode.BAD_REQUEST, switch (scope) {
        case "incomplete" -> "请选择未完成记录";
        case "failedExams" -> "请选择考试未通过记录";
        default -> "请选择逾期记录";
      });
    var selected = new HashSet<>(selection.records());
    var rows = roster(scope, owner, selection).stream().filter(row -> selected.contains(key(row))).toList();
    if (rows.size() != selected.size())
      throw new BusinessException(ErrorCode.BAD_REQUEST, "所选名单已变化，请刷新后重新选择");
    return rows;
  }
}
