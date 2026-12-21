package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.repository.DashboardRepository;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DashboardService {
  private static final ZoneId DISPLAY_ZONE = ZoneId.of("Asia/Shanghai");
  private final DashboardRepository repository;

  public DashboardService(DashboardRepository repository) {
    this.repository = repository;
  }

  public record Overview(
      long trainingCount,
      long assigned,
      long completed,
      long notStarted,
      long inProgress,
      double studiedHours,
      long examAssigned,
      long passed,
      long failedExams,
      long overdue,
      long missingDuration,
      Double completionRate,
      Double passRate) {}

  public record Result(
      Overview overview,
      List<Map<String, Object>> departments,
      List<Map<String, Object>> trend,
      List<Map<String, Object>> rows,
      int total,
      int page,
      int pageSize,
      String updatedAt,
      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
      CompletionPage completion) {
    public Result(Overview overview, List<Map<String, Object>> departments, List<Map<String, Object>> trend,
        List<Map<String, Object>> rows, int total, int page, int pageSize, String updatedAt) {
      this(overview, departments, trend, rows, total, page, pageSize, updatedAt, null);
    }
  }

  public record TrainingRef(long id, String name) {}
  public record LearnerCompletion(long employeeId, String name, String departmentName,
      List<TrainingRef> completed, List<TrainingRef> pending) {}
  public record CompletionPage(List<LearnerCompletion> rows, int total, int page, int pageSize, int maxAssigned) {}
  private record PendingLearner(long id, int pending) {}

  public Map<String, Object> options(long owner) {
    return repository.options(owner);
  }

  public record Report(Result data, List<String> scope, boolean personal) {}

  @Transactional(readOnly = true)
  public Report report(long owner, LocalDate start, LocalDate end, Long trainingId,
      Long departmentId, String category, Long employeeId) {
    return report(owner, start, end, null, null, trainingId, departmentId, category, employeeId);
  }

  @Transactional(readOnly = true)
  public Report report(long owner, LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd,
      Long trainingId, Long departmentId, String category, Long employeeId) {
    var scope = new ArrayList<String>();
    scope.add("培训时间：" + (start == null ? "不限开始日期" : start) + " 至 " + (end == null ? "不限结束日期" : end));
    if (inviteStart != null || inviteEnd != null)
      scope.add("邀请学员培训时间：" + (inviteStart == null ? "不限开始日期" : inviteStart) + " 至 "
          + (inviteEnd == null ? "不限结束日期" : inviteEnd) + "（按学员成功推送时间，北京时间）");
    scope.add("培训：" + optionName(repository.trainingOptions(owner), trainingId, "全部培训"));
    scope.add("分配时部门：" + optionName(repository.departmentOptions(owner), departmentId, "全部部门"));
    var categories = Map.of("UNCATEGORIZED", "未分类", "ONBOARDING", "入职培训", "SAFETY", "安全培训", "POLICY", "制度培训");
    scope.add("课程分类：" + (category == null || category.isBlank() ? "全部分类" : categories.getOrDefault(category, category)));
    if (employeeId != null) {
      var learners = repository.learnerOptions(owner);
      String name = optionName(learners, employeeId, "全部学员");
      var learner = learners.stream().filter(r -> ((Number) r.get("id")).longValue() == employeeId).findFirst().orElseThrow();
      scope.add("学员：" + name + " · 当前部门：" + Objects.toString(learner.get("departmentName"), "未分配部门"));
      scope.add("手机号：" + Objects.toString(learner.get("phone"), "未填写"));
    } else scope.add("学员：全部学员");
    var data = loadDetails(owner, start, end, inviteStart, inviteEnd, trainingId, departmentId, category, "trainings", "ALL", 1, 10, false, employeeId);
    return new Report(data, List.copyOf(scope), employeeId != null);
  }

  private static String optionName(List<Map<String,Object>> options, Long id, String fallback) {
    if (id == null) return fallback;
    return options.stream().filter(row -> ((Number) row.get("id")).longValue() == id)
        .map(row -> Objects.toString(row.get("name"), "未命名"))
        .findFirst().orElseThrow(() -> new BusinessException(ErrorCode.BAD_REQUEST, "筛选项已失效，请刷新后重新选择"));
  }

  @Transactional(readOnly = true)
  public Result load(
      long owner,
      LocalDate start,
      LocalDate end,
      Long trainingId,
      Long departmentId,
      String category,
      String tab,
      String status,
      int page,
      int pageSize) {
    return load(owner, start, end, null, null, trainingId, departmentId, category, tab, status, page, pageSize);
  }

  @Transactional(readOnly = true)
  public Result load(long owner, LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd,
      Long trainingId, Long departmentId, String category, String tab, String status, int page, int pageSize) {
    return loadDetails(owner, start, end, inviteStart, inviteEnd, trainingId, departmentId, category, tab, status, page, pageSize, true, null);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportLogs(long owner, LocalDate start, LocalDate end,
      Long trainingId, Long departmentId, String category, String status) {
    return exportLogs(owner, start, end, null, null, trainingId, departmentId, category, status);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportLogs(long owner, LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd,
      Long trainingId, Long departmentId, String category, String status) {
    return loadDetails(owner, start, end, inviteStart, inviteEnd, trainingId, departmentId, category, "logs", status, 1, 10, false, null).rows();
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportRoster(long owner, LocalDate start, LocalDate end,
      Long trainingId, Long departmentId, String category, String status) {
    return exportRoster(owner, start, end, null, null, trainingId, departmentId, category, status);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportRoster(long owner, LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd,
      Long trainingId, Long departmentId, String category, String status) {
    return loadDetails(owner, start, end, inviteStart, inviteEnd, trainingId, departmentId, category, "incomplete", status, 1, 10, false, null).rows();
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportFailedExams(long owner, LocalDate start, LocalDate end,
      LocalDate inviteStart, LocalDate inviteEnd, Long trainingId, Long departmentId, String category, Long employeeId) {
    return loadDetails(owner, start, end, inviteStart, inviteEnd, trainingId, departmentId, category,
        "failedExams", "ALL", 1, 10, false, employeeId).rows();
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> overdueRows(long owner, LocalDate start, LocalDate end,
      Long trainingId, Long departmentId, String category) {
    return overdueRows(owner, start, end, null, null, trainingId, departmentId, category, null);
  }

  @Transactional(readOnly = true)
  public Result load(long owner, LocalDate start, LocalDate end, Long trainingId, Long departmentId, String category, String tab, String status, int page, int pageSize, Long employeeId) {
    return loadDetails(owner, start, end, null, null, trainingId, departmentId, category, tab, status, page, pageSize, true, employeeId);
  }

  @Transactional(readOnly = true)
  public Result load(long owner, LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd,
      Long trainingId, Long departmentId, String category, String tab, String status, int page, int pageSize, Long employeeId) {
    return loadDetails(owner, start, end, inviteStart, inviteEnd, trainingId, departmentId, category, tab, status, page, pageSize, true, employeeId);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportLogs(long owner, LocalDate start, LocalDate end, Long trainingId, Long departmentId, String category, String status, Long employeeId) {
    return exportLogs(owner, start, end, null, null, trainingId, departmentId, category, status, employeeId);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportLogs(long owner, LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd,
      Long trainingId, Long departmentId, String category, String status, Long employeeId) {
    return loadDetails(owner, start, end, inviteStart, inviteEnd, trainingId, departmentId, category, "logs", status, 1, 10, false, employeeId).rows();
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportRoster(long owner, LocalDate start, LocalDate end, Long trainingId, Long departmentId, String category, String status, Long employeeId) {
    return exportRoster(owner, start, end, null, null, trainingId, departmentId, category, status, employeeId);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportRoster(long owner, LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd,
      Long trainingId, Long departmentId, String category, String status, Long employeeId) {
    return loadDetails(owner, start, end, inviteStart, inviteEnd, trainingId, departmentId, category, "incomplete", status, 1, 10, false, employeeId).rows();
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> overdueRows(long owner, LocalDate start, LocalDate end,
      Long trainingId, Long departmentId, String category, Long employeeId) {
    return overdueRows(owner, start, end, null, null, trainingId, departmentId, category, employeeId);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> overdueRows(long owner, LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd,
      Long trainingId, Long departmentId, String category, Long employeeId) {
    return loadDetails(owner, start, end, inviteStart, inviteEnd, trainingId, departmentId, category, "learners", "OVERDUE", 1, 10, false, employeeId).rows();
  }

  public Map<Long,String> learnerEmails(long owner, Set<Long> ids) {
    Map<Long,String> emails = new HashMap<>();
    for (var row : repository.learnerEmails(owner, ids)) {
      emails.put(((Number) row.get("id")).longValue(), Objects.toString(row.get("email"), "").trim());
    }
    return emails;
  }

  @Transactional(readOnly = true)
  public Result load(long owner, LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd,
      Long trainingId, Long departmentId, String category, String tab, String status, int page, int pageSize,
      Long employeeId, Integer completionPage) {
    return loadDetails(owner, start, end, inviteStart, inviteEnd, trainingId, departmentId, category,
        tab, status, page, pageSize, true, employeeId, completionPage);
  }

  private Result loadDetails(long owner, LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd, Long trainingId,
      Long departmentId, String category, String tab, String status, int page, int pageSize,
      boolean paginate, Long employeeId) {
    return loadDetails(owner, start, end, inviteStart, inviteEnd, trainingId, departmentId, category,
        tab, status, page, pageSize, paginate, employeeId, null);
  }

  private Result loadDetails(long owner, LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd, Long trainingId,
      Long departmentId, String category, String tab, String status, int page, int pageSize,
      boolean paginate, Long employeeId, Integer completionPage) {
    if (completionPage != null && (completionPage < 1 || completionPage > 1000000 || !"learnerHours".equals(tab)))
      fail("学员培训完成情况分页参数无效");
    if (start != null && end != null && start.isAfter(end)) fail("开始日期不能晚于结束日期");
    var filters = InvitationTime.filters(inviteStart, inviteEnd);
    if (page < 1 || page > 1000000 || !Set.of(10, 20, 50).contains(pageSize)) fail("分页参数无效");
    if (!Set.of("trainings", "learnerHours", "learners", "incomplete", "failedExams", "exams", "logs").contains(tab))
      fail("明细类型无效");
    if (("failedExams".equals(tab) && !"ALL".equals(status))
        || !Set.of("ALL", "COMPLETED", "NOT_STARTED", "IN_PROGRESS", "OVERDUE").contains(status))
      fail("状态无效");
    if ((trainingId != null && trainingId <= 0) || (departmentId != null && departmentId <= 0))
      fail("筛选参数无效");
    if (employeeId != null && employeeId <= 0) fail("学员筛选参数无效");
    if (employeeId != null) filters.put("employeeId", employeeId);
    if (start != null) filters.put("start", databaseDay(start));
    if (end != null) filters.put("end", databaseDay(end.plusDays(1)));
    if (trainingId != null) filters.put("trainingId", trainingId);
    if (departmentId != null) filters.put("departmentId", departmentId);
    if (category != null && !category.isBlank()) filters.put("category", category);
    if ("failedExams".equals(tab) || ("learners".equals(tab) && "OVERDUE".equals(status)))
      filters.put("includeResultVisibility", true);
    if ("failedExams".equals(tab)) filters.put("includeExamDetails", true);
    if ("incomplete".equals(tab) || "logs".equals(tab)) filters.put("includePushTime", true);
    var trainings = repository.trainings(owner, filters);
    var rows = new ArrayList<Map<String, Object>>();
    var now = LocalDateTime.now(ZoneOffset.UTC);
    for (var source : repository.rows(owner, filters)) rows.add(decorate(source, now));
    long completed = count(rows, "completed"),
        passed = count(rows, "examPassed"),
        overdue = count(rows, "overdue");
    long notStarted = rows.stream().filter(r -> "NOT_STARTED".equals(r.get("status"))).count();
    long examAssigned = rows.stream().filter(r -> r.get("assessmentId") != null).count();
    var overview =
        new Overview(
            trainings.size(),
            rows.size(),
            completed,
            notStarted,
            rows.size() - completed - notStarted,
            hours(rows.stream().mapToDouble(r -> number(r, "studiedSeconds")).sum()),
            examAssigned,
            passed,
            rows.stream().filter(DashboardService::failedExam).count(),
            overdue,
            rows.stream().filter(r -> number(r, "missingDuration") > 0).count(),
            rate(completed, rows.size()),
            rate(passed, examAssigned));
    var departmentGroups = new LinkedHashMap<Long, List<Map<String, Object>>>();
    for (var row : rows)
      departmentGroups
          .computeIfAbsent((long) number(row, "departmentId"), key -> new ArrayList<>())
          .add(row);
    var departments = new ArrayList<Map<String, Object>>();
    for (var entry : departmentGroups.entrySet()) {
      var group = entry.getValue();
      var item = new LinkedHashMap<String, Object>();
      item.put("id", entry.getKey());
      item.put("name", group.get(0).get("departmentName"));
      item.put("assigned", group.size());
      item.put("completed", count(group, "completed"));
      item.put("rate", rate(count(group, "completed"), group.size()));
      departments.add(item);
    }
    departments.sort(Comparator.comparingDouble(r -> -(double) r.get("rate")));
    var trend = trend(rows);
    CompletionPage completion = null;
    List<Map<String, Object>> detail;
    if ("trainings".equals(tab)) {
      detail = new ArrayList<>();
      var grouped = new HashMap<Long, List<Map<String, Object>>>();
      for (var row : rows)
        grouped
            .computeIfAbsent((long) number(row, "trainingId"), key -> new ArrayList<>())
            .add(row);
      for (var training : trainings) {
        var group = grouped.getOrDefault(((Number) training.get("id")).longValue(), List.of());
        var item = new LinkedHashMap<String, Object>(training);
        item.put("assigned", group.size());
        item.put("completed", count(group, "completed"));
        item.put("completionRate", rate(count(group, "completed"), group.size()));
        item.put(
            "studiedHours",
            hours(group.stream().mapToDouble(r -> number(r, "studiedSeconds")).sum()));
        item.put("overdue", count(group, "overdue"));
        detail.add(item);
      }
    } else if ("learnerHours".equals(tab)) {
      var byEmployee = new LinkedHashMap<Long, List<Map<String, Object>>>();
      for (var row : rows)
        byEmployee.computeIfAbsent(((Number) row.get("employeeId")).longValue(), key -> new ArrayList<>()).add(row);
      detail = new ArrayList<>();
      if (completionPage != null) completion = completionPage(byEmployee, completionPage, pageSize);
      for (var entry : byEmployee.entrySet()) {
        var assignments = entry.getValue();
        var employee = new LinkedHashMap<String, Object>();
        employee.put("id", entry.getKey());
        employee.put("name", assignments.get(0).get("name"));
        employee.put("phone", assignments.get(0).get("phone"));
        employee.put("assigned", assignments.size());
        employee.put("studiedHours", hours(assignments.stream().mapToDouble(row -> number(row, "studiedSeconds")).sum()));
        detail.add(employee);
      }
    } else {
      detail =
          rows.stream()
              .filter(
                  row ->
                      switch (tab) {
                        case "incomplete" -> !Boolean.TRUE.equals(row.get("completed"));
                        case "failedExams" -> failedExam(row);
                        case "exams" -> row.get("assessmentId") != null;
                        case "logs" -> row.get("sessionId") != null;
                        default -> true;
                      })
              .filter(
                  row ->
                      "ALL".equals(status)
                          || ("OVERDUE".equals(status)
                              ? Boolean.TRUE.equals(row.get("overdue"))
                              : status.equals(row.get("status"))))
              .toList();
    }
    int total = detail.size();
    int actualPage = Math.min(page, Math.max(1, (total + pageSize - 1) / pageSize));
    int offset = (actualPage - 1) * pageSize;
    var pageRows = List.copyOf(paginate ? detail.subList(offset, Math.min(total, offset + pageSize)) : detail);
    if (filters.containsKey("includePushTime")) pageRows.forEach(InvitationTime::normalize);
    return new Result(
        overview,
        departments,
        trend,
        pageRows,
        total,
        actualPage,
        pageSize,
        Instant.now().toString(), completion);
  }

  // 先按完整培训名单统计，再只为当前页组装名称清单，避免重复查询。
  private static CompletionPage completionPage(Map<Long, List<Map<String, Object>>> groups, int page, int size) {
    var learners = new ArrayList<PendingLearner>();
    int maxAssigned = 0;
    for (var entry : groups.entrySet()) {
      var rows = entry.getValue();
      int pending = rows.size() - (int) count(rows, "completed");
      if (pending == 0) continue;
      learners.add(new PendingLearner(entry.getKey(), pending));
      maxAssigned = Math.max(maxAssigned, rows.size());
    }
    learners.sort(Comparator.comparingInt(PendingLearner::pending).reversed().thenComparingLong(PendingLearner::id));
    int total = learners.size();
    int actual = Math.min(page, Math.max(1, (total + size - 1) / size));
    int offset = (actual - 1) * size;
    var result = new ArrayList<LearnerCompletion>();
    for (var learner : learners.subList(offset, Math.min(total, offset + size))) {
      var assignments = groups.get(learner.id());
      var first = assignments.get(0);
      var completed = new ArrayList<TrainingRef>();
      var pending = new ArrayList<TrainingRef>();
      for (var row : assignments) {
        var ref = new TrainingRef(((Number) row.get("trainingId")).longValue(), (String) row.get("trainingName"));
        (Boolean.TRUE.equals(row.get("completed")) ? completed : pending).add(ref);
      }
      result.add(new LearnerCompletion(learner.id(), (String) first.get("name"),
          (String) first.get("departmentName"), completed, pending));
    }
    return new CompletionPage(result, total, actual, size, maxAssigned);
  }

  private static boolean overallComplete(Map<String,Object> row, String learning) {
    return "COMPLETED".equals(learning) && (row.get("assessmentId") == null || row.get("firstSubmittedAt") != null
        || "SUBMITTED".equals(row.get("attemptStatus")) || "PENDING_REVIEW".equals(row.get("attemptStatus")));
  }

  // 与考试状态列共用最近一次作答的判定，不按应考减通过推算。
  private static boolean failedExam(Map<String, Object> row) {
    return "FAILED".equals(row.get("examStatus"));
  }

  static boolean passedExam(Map<String,Object> row) {
    return "SUBMITTED".equals(row.get("attemptStatus")) && flag(row.get("passed"));
  }

  static String learningStatus(Map<String,Object> row) {
    return
        LearnerTaskStatus.learning(
            row.get("sessionId") != null,
            (long) number(row, "totalUnits"),
            (long) number(row, "completedUnits"),
            row.get("confirmedAt") != null);
  }

  private Map<String, Object> decorate(Map<String, Object> source, LocalDateTime now) {
    var row = new LinkedHashMap<String, Object>(source);
    if (row.containsKey("resultVisible")) row.put("resultVisible", flag(row.get("resultVisible")));
    if (row.containsKey("examEntryOpen")) row.put("examEntryOpen", flag(row.get("examEntryOpen")));
    String learning = learningStatus(row);
    boolean learned = "COMPLETED".equals(learning), passed = passedExam(row);
    boolean pendingReview = "PENDING_REVIEW".equals(row.get("attemptStatus"));
    boolean complete = overallComplete(row, learning);
    var reasons =
        TrainingReminderRules.reasons(
            date(row.get("trainingEnd")),
            learned,
            row.get("assessmentId") == null ? null : date(row.get("examEnd")),
            passed || pendingReview,
            now);
    row.put("learningStatus", learning);
    row.put("examPassed", passed);
    row.put("completed", complete);
    row.put("overdue", !reasons.isEmpty());
    row.put("overdueReasons", reasons);
    row.put(
        "status",
        complete
            ? "COMPLETED"
            : row.get("sessionId") == null && row.get("attemptId") == null
                ? "NOT_STARTED"
                : "IN_PROGRESS");
    row.put(
        "examStatus",
        row.get("assessmentId") == null
            ? "NONE"
            : row.get("attemptId") == null
                ? "NOT_STARTED"
                : pendingReview ? "PENDING_REVIEW"
                : "SUBMITTED".equals(row.get("attemptStatus"))
                    ? passed ? "PASSED" : "FAILED"
                    : "IN_PROGRESS");
    row.put(
        "progress",
        number(row, "totalUnits") == 0
            ? (learned ? 100 : 0)
            : Math.min(
                100, Math.round(number(row, "completedUnits") * 100 / number(row, "totalUnits"))));
    var completedAt = later(date(row.get("videoCompletedAt")), date(row.get("readingCompletedAt")));
    if (number(row, "totalUnits") == 0) completedAt = date(row.get("confirmedAt"));
    if (row.get("assessmentId") != null)
      completedAt = later(completedAt, date(row.getOrDefault("firstSubmittedAt", row.get("submittedAt"))));
    row.put(
        "completedAt",
        complete && completedAt != null ? completedAt.toInstant(ZoneOffset.UTC).toString() : null);
    row.put("studiedHours", hours(number(row, "studiedSeconds")));
    if (!"SUBMITTED".equals(row.get("attemptStatus"))) row.put("score", null);
    return row;
  }

  private List<Map<String, Object>> trend(List<Map<String, Object>> rows) {
    var days = new LinkedHashMap<LocalDate, Long>();
    var today = LocalDate.now(DISPLAY_ZONE);
    for (int i = 29; i >= 0; i--) days.put(today.minusDays(i), 0L);
    for (var row : rows)
      if (row.get("completedAt") instanceof String value) {
        var day = Instant.parse(value).atZone(DISPLAY_ZONE).toLocalDate();
        if (days.containsKey(day)) days.put(day, days.get(day) + 1);
      }
    var result = new ArrayList<Map<String, Object>>();
    days.forEach((day, value) -> result.add(Map.of("date", day.toString(), "count", value)));
    return result;
  }

  private static LocalDateTime databaseDay(LocalDate day) {
    // JDBC session uses +08:00; compare both DATETIME and TIMESTAMP in database local time.
    return day.atStartOfDay();
  }

  private static long count(List<Map<String, Object>> rows, String key) {
    return rows.stream().filter(row -> Boolean.TRUE.equals(row.get(key))).count();
  }

  private static Double rate(long numerator, long denominator) {
    return denominator == 0 ? null : Math.round(numerator * 1000.0 / denominator) / 10.0;
  }

  private static double hours(double seconds) {
    return seconds / 3600.0;
  }

  private static double number(Map<String, Object> row, String key) {
    return row.get(key) instanceof Number n ? n.doubleValue() : 0;
  }

  private static boolean flag(Object value) {
    return Boolean.TRUE.equals(value) || "1".equals(String.valueOf(value));
  }

  private static LocalDateTime date(Object value) {
    if (value instanceof java.sql.Timestamp t)
      return LocalDateTime.ofInstant(t.toInstant(), ZoneOffset.UTC);
    // MySQL DATETIME is a Shanghai wall-clock value; TIMESTAMP above already carries an instant.
    return value instanceof LocalDateTime t
        ? t.atZone(DISPLAY_ZONE).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime() : null;
  }

  private static LocalDateTime later(LocalDateTime a, LocalDateTime b) {
    return a == null ? b : b == null || a.isAfter(b) ? a : b;
  }

  private static void fail(String message) {
    throw new BusinessException(ErrorCode.BAD_REQUEST, message);
  }
}
