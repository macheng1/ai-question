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
      Double passRate,
      long assignedPeople,
      long completedPeople,
      long pendingPeople,
      long notStartedPeople,
      long inProgressPeople,
      long failedPeople) {}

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
    return report(owner, DashboardFilters.of(start, end, inviteStart, inviteEnd, trainingId, departmentId, category, employeeId));
  }

  @Transactional(readOnly = true)
  public Report report(long owner, DashboardFilters query) {
    var scope = new ArrayList<String>();
    scope.add("培训时间：" + (query.start() == null ? "不限开始日期" : query.start()) + " 至 " + (query.end() == null ? "不限结束日期" : query.end()));
    if (query.effectiveStart() != null || query.effectiveEnd() != null)
      scope.add("预计入职时间：" + (query.effectiveStart() == null ? "不限开始日期" : query.effectiveStart()) + " 至 "
          + (query.effectiveEnd() == null ? "不限结束日期" : query.effectiveEnd()));
    if (query.inviteStart() != null || query.inviteEnd() != null)
      scope.add("邀请学员培训时间：" + (query.inviteStart() == null ? "不限开始日期" : query.inviteStart()) + " 至 "
          + (query.inviteEnd() == null ? "不限结束日期" : query.inviteEnd()) + "（按学员成功推送时间，北京时间）");
    scope.add("培训：" + optionName(repository.trainingOptions(owner), query.trainingId(), "全部培训"));
    scope.add("分配时部门：" + optionName(repository.departmentOptions(owner), query.departmentId(), "全部部门"));
    var categories = Map.of("UNCATEGORIZED", "未分类", "ONBOARDING", "入职培训", "SAFETY", "安全培训", "POLICY", "制度培训");
    scope.add("课程分类：" + (query.category() == null || query.category().isBlank() ? "全部分类" : categories.getOrDefault(query.category(), query.category())));
    if (query.employeeId() != null) {
      var learners = repository.learnerOptions(owner);
      String name = optionName(learners, query.employeeId(), "全部学员");
      var learner = learners.stream().filter(r -> ((Number) r.get("id")).longValue() == query.employeeId()).findFirst().orElseThrow();
      scope.add("学员：" + name + " · 当前部门：" + Objects.toString(learner.get("departmentName"), "未分配部门"));
      scope.add("手机号：" + Objects.toString(learner.get("phone"), "未填写"));
    } else scope.add("学员：全部学员");
    var data = loadDetails(owner, query, "trainings", "ALL", 1, 10, false, null, null);
    return new Report(data, List.copyOf(scope), query.employeeId() != null);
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
    return load(owner, DashboardFilters.of(start, end, null, null, trainingId, departmentId, category, null),
        tab, status, page, pageSize, null);
  }

  @Transactional(readOnly = true)
  public Result load(long owner, LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd,
      Long trainingId, Long departmentId, String category, String tab, String status, int page, int pageSize) {
    return load(owner, DashboardFilters.of(start, end, inviteStart, inviteEnd, trainingId, departmentId, category, null),
        tab, status, page, pageSize, null);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportLogs(long owner, LocalDate start, LocalDate end,
      Long trainingId, Long departmentId, String category, String status) {
    return exportLogs(owner, DashboardFilters.of(start, end, null, null, trainingId, departmentId, category, null), status);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportLogs(long owner, LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd,
      Long trainingId, Long departmentId, String category, String status) {
    return exportLogs(owner, DashboardFilters.of(start, end, inviteStart, inviteEnd, trainingId, departmentId, category, null), status);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportRoster(long owner, LocalDate start, LocalDate end,
      Long trainingId, Long departmentId, String category, String status) {
    return exportRoster(owner, DashboardFilters.of(start, end, null, null, trainingId, departmentId, category, null), status);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportRoster(long owner, LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd,
      Long trainingId, Long departmentId, String category, String status) {
    return exportRoster(owner, DashboardFilters.of(start, end, inviteStart, inviteEnd, trainingId, departmentId, category, null), status);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportFailedExams(long owner, LocalDate start, LocalDate end,
      LocalDate inviteStart, LocalDate inviteEnd, Long trainingId, Long departmentId, String category, Long employeeId) {
    return exportFailedExams(owner, DashboardFilters.of(start, end, inviteStart, inviteEnd, trainingId, departmentId, category, employeeId));
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportSummary(long owner, LocalDate start, LocalDate end,
      LocalDate inviteStart, LocalDate inviteEnd, Long trainingId, Long departmentId, String category,
      String tab, String status, Long employeeId) {
    return exportSummary(owner, DashboardFilters.of(start, end, inviteStart, inviteEnd, trainingId, departmentId, category, employeeId), tab, status);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> overdueRows(long owner, LocalDate start, LocalDate end,
      Long trainingId, Long departmentId, String category) {
    return overdueRows(owner, DashboardFilters.of(start, end, null, null, trainingId, departmentId, category, null));
  }

  @Transactional(readOnly = true)
  public Result load(long owner, LocalDate start, LocalDate end, Long trainingId, Long departmentId, String category, String tab, String status, int page, int pageSize, Long employeeId) {
    return load(owner, DashboardFilters.of(start, end, null, null, trainingId, departmentId, category, employeeId),
        tab, status, page, pageSize, null);
  }

  @Transactional(readOnly = true)
  public Result load(long owner, LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd,
      Long trainingId, Long departmentId, String category, String tab, String status, int page, int pageSize, Long employeeId) {
    return load(owner, DashboardFilters.of(start, end, inviteStart, inviteEnd, trainingId, departmentId, category, employeeId),
        tab, status, page, pageSize, null);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportLogs(long owner, LocalDate start, LocalDate end, Long trainingId, Long departmentId, String category, String status, Long employeeId) {
    return exportLogs(owner, DashboardFilters.of(start, end, null, null, trainingId, departmentId, category, employeeId), status);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportLogs(long owner, LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd,
      Long trainingId, Long departmentId, String category, String status, Long employeeId) {
    return exportLogs(owner, DashboardFilters.of(start, end, inviteStart, inviteEnd, trainingId, departmentId, category, employeeId), status);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportRoster(long owner, LocalDate start, LocalDate end, Long trainingId, Long departmentId, String category, String status, Long employeeId) {
    return exportRoster(owner, DashboardFilters.of(start, end, null, null, trainingId, departmentId, category, employeeId), status);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportRoster(long owner, LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd,
      Long trainingId, Long departmentId, String category, String status, Long employeeId) {
    return exportRoster(owner, DashboardFilters.of(start, end, inviteStart, inviteEnd, trainingId, departmentId, category, employeeId), status);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> overdueRows(long owner, LocalDate start, LocalDate end,
      Long trainingId, Long departmentId, String category, Long employeeId) {
    return overdueRows(owner, DashboardFilters.of(start, end, null, null, trainingId, departmentId, category, employeeId));
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> overdueRows(long owner, LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd,
      Long trainingId, Long departmentId, String category, Long employeeId) {
    return overdueRows(owner, DashboardFilters.of(start, end, inviteStart, inviteEnd, trainingId, departmentId, category, employeeId));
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
    return load(owner, DashboardFilters.of(start, end, inviteStart, inviteEnd, trainingId, departmentId, category, employeeId),
        tab, status, page, pageSize, completionPage);
  }

  @Transactional(readOnly = true)
  public Result load(long owner, DashboardFilters filters, String tab, String status, int page, int pageSize,
      Integer completionPage) {
    return loadDetails(owner, filters, tab, status, page, pageSize, true, completionPage, null);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportSummary(long owner, DashboardFilters filters, String tab, String status) {
    if (!Set.of("trainings", "people", "pendingPeople", "learners").contains(tab)) fail("导出类型无效");
    return exportRows(owner, filters, tab, status);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportLogs(long owner, DashboardFilters filters, String status) {
    return exportRows(owner, filters, "logs", status);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportRoster(long owner, DashboardFilters filters, String status) {
    return exportRows(owner, filters, "incomplete", status);
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> exportFailedExams(long owner, DashboardFilters filters) {
    return exportRows(owner, filters, "failedExams", "ALL");
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> overdueRows(long owner, DashboardFilters filters) {
    return exportRows(owner, filters, "learners", "OVERDUE");
  }

  private List<Map<String, Object>> exportRows(long owner, DashboardFilters filters, String tab, String status) {
    return loadDetails(owner, filters, tab, status, 1, 10, false, null, null).rows();
  }

  // 按人员状态勾选后，发信前用同一份最新名单复核人员状态和每场培训。
  @Transactional(readOnly = true)
  public List<Map<String, Object>> pendingAssignments(long owner, DashboardFilters filters, String learnerStatus) {
    if (!"NOT_STARTED".equals(learnerStatus) && !"IN_PROGRESS".equals(learnerStatus)) fail("人员状态无效");
    return loadDetails(owner, filters, "incomplete", "ALL", 1, 10, false, null, learnerStatus).rows();
  }

  private Result loadDetails(long owner, DashboardFilters query, String tab, String status, int page, int pageSize,
      boolean paginate, Integer completionPage, String pendingLearnerStatus) {
    if (completionPage != null && (completionPage < 1 || completionPage > 1000000 || !"learnerHours".equals(tab)))
      fail("学员培训完成情况分页参数无效");
    var filters = query.toMap();
    if (page < 1 || page > 1000000 || !Set.of(10, 20, 50).contains(pageSize)) fail("分页参数无效");
    boolean people = "people".equals(tab) || "pendingPeople".equals(tab);
    if (!people && !Set.of("trainings", "learnerHours", "learners", "incomplete", "failedExams", "exams", "logs").contains(tab))
      fail("明细类型无效");
    boolean validStatus = switch (status) {
      case "ALL" -> true;
      case "COMPLETED", "NOT_STARTED", "IN_PROGRESS" -> !"failedExams".equals(tab);
      case "PENDING" -> "learners".equals(tab);
      case "OVERDUE" -> !people && !"failedExams".equals(tab);
      default -> false;
    };
    if (!validStatus) fail("状态无效");
    if ("failedExams".equals(tab) || ("learners".equals(tab) && "OVERDUE".equals(status)))
      filters.put("includeResultVisibility", true);
    if ("failedExams".equals(tab)) filters.put("includeExamDetails", true);
    if (people) filters.put("includeEmail", true);
    if (people || "learners".equals(tab) || "incomplete".equals(tab) || "logs".equals(tab)) {
      filters.put("includePushTime", true);
      filters.put("includeEffectiveDate", true);
    }
    var trainings = repository.trainings(owner, filters);
    var rows = new ArrayList<Map<String, Object>>();
    var byEmployee = new LinkedHashMap<Long, LearnerGroup>();
    var now = LocalDateTime.now(ZoneOffset.UTC);
    for (var source : repository.rows(owner, filters)) {
      var row = decorate(source, now);
      rows.add(row);
      long id = ((Number) row.get("employeeId")).longValue();
      byEmployee.computeIfAbsent(id, key -> new LearnerGroup()).add(row);
    }
    long completed = count(rows, "completed"),
        passed = count(rows, "examPassed"),
        overdue = count(rows, "overdue");
    long notStarted = rows.stream().filter(r -> "NOT_STARTED".equals(r.get("status"))).count();
    long examAssigned = rows.stream().filter(r -> r.get("assessmentId") != null).count();
    long completedPeople = byEmployee.values().stream().filter(group -> group.pending() == 0).count();
    long pendingPeople = byEmployee.size() - completedPeople;
    long notStartedPeople = byEmployee.values().stream().filter(group -> group.notStarted == group.rows.size()).count();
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
            rate(passed, examAssigned),
            byEmployee.size(),
            completedPeople,
            pendingPeople,
            notStartedPeople,
            pendingPeople - notStartedPeople,
            byEmployee.values().stream().filter(group -> group.failed).count());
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
        long done = count(group, "completed");
        item.put("completed", done);
        item.put("pending", group.size() - done);
        item.put("completionRate", rate(done, group.size()));
        item.put(
            "studiedHours",
            hours(group.stream().mapToDouble(r -> number(r, "studiedSeconds")).sum()));
        item.put("overdue", count(group, "overdue"));
        detail.add(item);
      }
    } else if (people) {
      boolean pendingOnly = "pendingPeople".equals(tab);
      detail = new ArrayList<>();
      for (var group : byEmployee.values()) {
        if (pendingOnly && group.pending() == 0) continue;
        if ("ALL".equals(status) || status.equals(group.status())) detail.add(group.summary(pendingOnly));
      }
    } else if ("learnerHours".equals(tab)) {
      detail = new ArrayList<>();
      if (completionPage != null) completion = completionPage(byEmployee, completionPage, pageSize);
      for (var entry : byEmployee.entrySet()) {
        var assignments = entry.getValue().rows;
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
                        case "incomplete" -> !Boolean.TRUE.equals(row.get("completed"))
                            && (pendingLearnerStatus == null || pendingLearnerStatus.equals(
                                byEmployee.get(((Number) row.get("employeeId")).longValue()).status()));
                        case "failedExams" -> failedExam(row);
                        case "exams" -> row.get("assessmentId") != null;
                        case "logs" -> row.get("sessionId") != null;
                        default -> true;
                      })
              .filter(row -> switch (status) {
                case "ALL" -> true;
                case "OVERDUE" -> Boolean.TRUE.equals(row.get("overdue"));
                case "PENDING" -> !Boolean.TRUE.equals(row.get("completed"));
                default -> status.equals(row.get("status"));
              })
              .toList();
    }
    // 页面按学员分页。导出和发信先保留所有符合条件的「培训-学员」记录，便于逐场校验和筛选。
    if (paginate && "failedExams".equals(tab)) detail = failedLearners(detail);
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

  // 按完整筛选范围汇总后再筛选人员状态。已完成一场、其余未开始的学员也属于进行中。
  private static final class LearnerGroup {
    private final List<Map<String, Object>> rows = new ArrayList<>();
    private int completed;
    private int notStarted;
    private boolean failed;

    void add(Map<String, Object> row) {
      rows.add(row);
      if (Boolean.TRUE.equals(row.get("completed"))) completed++;
      if ("NOT_STARTED".equals(row.get("status"))) notStarted++;
      if (failedExam(row)) failed = true;
    }

    int pending() {
      return rows.size() - completed;
    }

    String status() {
      if (pending() == 0) return "COMPLETED";
      return notStarted == rows.size() ? "NOT_STARTED" : "IN_PROGRESS";
    }

    Map<String, Object> summary(boolean includePendingIds) {
      // 查询按培训 ID 倒序。跨部门调动时展示范围内最新一场的分配快照。
      var first = rows.get(0);
      var summary = new LinkedHashMap<String, Object>();
      for (var key : List.of("employeeId", "name", "phone", "email", "departmentName", "pushedAt", "effectiveDate"))
        summary.put(key, first.get(key));
      summary.put("assigned", rows.size());
      summary.put("completed", completed);
      summary.put("pending", pending());
      summary.put("inProgress", pending() - notStarted);
      summary.put("notStarted", notStarted);
      summary.put("status", status());
      if (includePendingIds) {
        summary.put("pendingTrainingIds", rows.stream()
            .filter(row -> !Boolean.TRUE.equals(row.get("completed")))
            .map(row -> ((Number) row.get("trainingId")).longValue()).toList());
      }
      return summary;
    }
  }

  // 先按完整培训名单统计，再只为当前页组装名称清单，避免重复查询。
  private static CompletionPage completionPage(Map<Long, LearnerGroup> groups, int page, int size) {
    var learners = new ArrayList<PendingLearner>();
    int maxAssigned = 0;
    for (var entry : groups.entrySet()) {
      var group = entry.getValue();
      int pending = group.pending();
      if (pending == 0) continue;
      learners.add(new PendingLearner(entry.getKey(), pending));
      maxAssigned = Math.max(maxAssigned, group.rows.size());
    }
    learners.sort(Comparator.comparingInt(PendingLearner::pending).reversed().thenComparingLong(PendingLearner::id));
    int total = learners.size();
    int actual = Math.min(page, Math.max(1, (total + size - 1) / size));
    int offset = (actual - 1) * size;
    var result = new ArrayList<LearnerCompletion>();
    for (var learner : learners.subList(offset, Math.min(total, offset + size))) {
      var assignments = groups.get(learner.id()).rows;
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

  // 仅限制未通过名单及其统计。还有重考次数时，学习日志仍须显示本次真实成绩。
  private static boolean failedExam(Map<String, Object> row) {
    return "FAILED".equals(row.get("examStatus")) && row.get("passed") != null && row.get("score") != null
        && row.get("maxAttempts") instanceof Number limit && limit.intValue() > 0
        && number(row, "attemptCount") >= limit.intValue();
  }

  private static final Comparator<Map<String, Object>> LATEST_FAILURE = Comparator
      .comparing((Map<String, Object> row) -> date(row.get("submittedAt")), Comparator.nullsLast(Comparator.reverseOrder()))
      .thenComparing(row -> row.get("attemptId") instanceof Number id ? id.longValue() : 0L, Comparator.reverseOrder());

  // 每场培训只取最后一次作答。多场均符合条件时，列表和导出首页用最近交卷的那一场。
  static List<Map<String, Object>> failedLearners(List<Map<String, Object>> eligibleRows) {
    var byEmployee = new LinkedHashMap<Long, List<Map<String, Object>>>();
    for (var row : eligibleRows) {
      long employeeId = ((Number) row.get("employeeId")).longValue();
      byEmployee.computeIfAbsent(employeeId, key -> new ArrayList<>()).add(row);
    }
    var learners = new ArrayList<Map<String, Object>>(byEmployee.size());
    for (var exams : byEmployee.values()) {
      exams.sort(LATEST_FAILURE);
      var learner = new LinkedHashMap<>(exams.get(0));
      learner.put("failedExamDetails", exams.stream().map(DashboardService::failureDetail).toList());
      learners.add(learner);
    }
    return learners;
  }

  private static Map<String, Object> failureDetail(Map<String, Object> row) {
    var detail = new LinkedHashMap<String, Object>();
    for (var key : List.of("employeeId", "trainingId", "trainingName", "assessmentId", "examName", "attemptId",
        "submittedAt", "attemptCount", "maxAttempts", "score", "totalScore", "passScore", "examStatus", "resultVisible"))
      detail.put(key, row.get(key));
    return detail;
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
