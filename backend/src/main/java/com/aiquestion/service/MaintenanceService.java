package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.repository.MaintenanceRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Explicit tenant-scoped maintenance. No caller-provided SQL, table names or owner IDs. */
@Service
public class MaintenanceService {
  private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(MaintenanceService.class);
  public record Selection(String kind, List<Long> trainingIds, Long departmentId,
      List<Long> employeeIds, String employeeMode, MaintenanceFilters filters, List<Long> attemptIds) {
    public Selection(String kind, List<Long> trainingIds, Long departmentId, List<Long> employeeIds, String employeeMode, MaintenanceFilters filters) {
      this(kind, trainingIds, departmentId, employeeIds, employeeMode, filters, null);
    }
    public Selection(String kind, List<Long> trainingIds, Long departmentId, List<Long> employeeIds, String employeeMode) {
      this(kind, trainingIds, departmentId, employeeIds, employeeMode, null);
    }
    public Selection(String kind, List<Long> trainingIds, Long departmentId) {
      this(kind, trainingIds, departmentId, List.of(), null);
    }
    @com.fasterxml.jackson.annotation.JsonAnySetter
    public void rejectUnknown(String name, Object value) {
      bad("不支持的清理参数：" + name);
    }
    public Selection validated() {
      if ("AFTER_PASS".equals(kind)) {
        var ids = normalizedIds(attemptIds);
        if (ids.isEmpty() || departmentId != null || filters != null || employeeMode != null ||
            !normalizedIds(trainingIds).isEmpty() || !normalizedIds(employeeIds).isEmpty()) bad("请选择要清理的重考答卷");
        return new Selection(kind, List.of(), null, List.of(), null, null, ids);
      }
      if (attemptIds != null && !attemptIds.isEmpty()) bad("该清理类型不接受答卷编号");
      if (!Set.of("TRAININGS", "DEPARTMENT", "EMPLOYEES", "ENTERPRISE").contains(kind == null ? "" : kind)) bad("请选择清理类型");
      var tids = normalizedIds(trainingIds);
      var eids = normalizedIds(employeeIds);
      var checkedFilters = filters == null ? null : filters.validated(kind);
      boolean filtered = checkedFilters != null && checkedFilters.active();
      boolean people = "DEPARTMENT".equals(kind) || "EMPLOYEES".equals(kind);
      if ("TRAININGS".equals(kind) ? (tids.isEmpty() && !filtered) || departmentId != null : !tids.isEmpty()) bad("清理范围不完整或存在冲突");
      if (!people && (departmentId != null || !eids.isEmpty() || employeeMode != null)) bad("该清理类型不接受人员参数");
      if (departmentId != null && departmentId <= 0) bad("部门编号无效");
      if ("DEPARTMENT".equals(kind) && (departmentId == null || !eids.isEmpty())) bad("部门清理需要明确部门，指定人员请使用学员清理");
      if ("EMPLOYEES".equals(kind) && eids.isEmpty() && !filtered) bad("请明确指定学员编号");
      String mode = people ? (employeeMode == null ? ("EMPLOYEES".equals(kind) ? "RECORDS_ONLY" : "WITH_EMPLOYEES") : employeeMode) : null;
      if (people && !Set.of("RECORDS_ONLY", "WITH_EMPLOYEES").contains(mode)) bad("人员清理模式无效");
      return new Selection(kind, tids, departmentId, eids, mode, filtered ? checkedFilters : null);
    }
    private static List<Long> normalizedIds(List<Long> ids) {
      if (ids == null) return List.of();
      if (ids.size() > 100 || ids.stream().anyMatch(x -> x == null || x <= 0)) bad("编号必须为正整数，每次最多 100 个");
      return ids.stream().distinct().sorted().toList();
    }
  }
  public record Scope(long owner, List<Long> trainingIds, List<Long> employeeIds, List<Long> examIds, boolean enterprise) {}
  public record Item(String label, int count) {}
  public record Target(long id, String name, String phone) {}
  public record Preview(String id, String kind, long expiresAt, Map<String,Object> account,
      List<Target> trainings, List<Target> employees, List<Item> items, List<String> retained, String confirmation, Selection selection, List<Map<String,Object>> retakes) {}
  public record Operation(String id, String status, Preview preview) {}
  public record Options(Map<String,Object> account, List<Map<String,Object>> trainings,
      List<Map<String,Object>> departments, List<Map<String,Object>> employees) {}
  private record Snapshot(Scope scope, LinkedHashMap<MaintenanceTable,List<Map<String,Object>>> rows,
      List<Target> trainings, List<Target> employees, String hash) {}
  // Record reset deliberately keeps enrollment, assignments and external identity mappings.
  private static final Set<MaintenanceTable> PERSON_RECORD_TABLES = EnumSet.of(
      MaintenanceTable.CANDIDATE_LEARNING_SESSION, MaintenanceTable.CANDIDATE_VIDEO_PROGRESS,
      MaintenanceTable.CANDIDATE_MATERIAL_PROGRESS, MaintenanceTable.ASSESSMENT_PARTICIPANT,
      MaintenanceTable.ASSESSMENT_ATTEMPT, MaintenanceTable.ASSESSMENT_ANSWER,
      MaintenanceTable.ASSESSMENT_ATTEMPT_QUESTION, MaintenanceTable.TRAINING_SURVEY_RESPONSE,
      MaintenanceTable.TRAINING_REMINDER_DELIVERY, MaintenanceTable.ASSESSMENT_CANDIDATE_GUARD,
      MaintenanceTable.LEARNING_CLOCK, MaintenanceTable.TRAINING_VIDEO_EXEMPTION, MaintenanceTable.TRAINING_RECOVERY_CREDIT);
  private final MaintenanceRepository repo;
  private final TrainingAudienceService audience;
  private final ObjectMapper json;
  private final TransactionTemplate transaction;
  // Child records first. Keys come only from the locked server snapshot.
  private static final List<MaintenanceTable> DELETE_ORDER = List.of(
      MaintenanceTable.ASSESSMENT_ANSWER, MaintenanceTable.ASSESSMENT_ATTEMPT_QUESTION,
      MaintenanceTable.ASSESSMENT_ATTEMPT, MaintenanceTable.ASSESSMENT_PARTICIPANT,
      MaintenanceTable.CANDIDATE_VIDEO_PROGRESS, MaintenanceTable.CANDIDATE_MATERIAL_PROGRESS,
      MaintenanceTable.TRAINING_RECOVERY_CREDIT,
      MaintenanceTable.CANDIDATE_LEARNING_SESSION, MaintenanceTable.TRAINING_VIDEO_PROGRESS, MaintenanceTable.TRAINING_VIDEO_EXEMPTION,
      MaintenanceTable.TRAINING_SURVEY_RESPONSE, MaintenanceTable.TRAINING_REMINDER_DELIVERY,
      MaintenanceTable.TRAINING_AUDIENCE, MaintenanceTable.ASSESSMENT_ROSTER,
      MaintenanceTable.ASSESSMENT_CANDIDATE_GUARD, MaintenanceTable.TRAINING_SCOPE_TARGET,
      MaintenanceTable.ASSESSMENT_SCOPE_TARGET, MaintenanceTable.LEARNING_CLOCK,
      MaintenanceTable.ORGANIZATION_EXTERNAL_IDENTITY, MaintenanceTable.TRAINING_MATERIAL_PAGE,
      MaintenanceTable.TRAINING_MATERIAL, MaintenanceTable.TRAINING_VIDEO, MaintenanceTable.TRAINING,
      MaintenanceTable.ASSESSMENT_TASK, MaintenanceTable.TEST_PAPER_QUESTION,
      MaintenanceTable.TEST_PAPER_RANDOM_BANK, MaintenanceTable.TEST_PAPER,
      MaintenanceTable.QUESTION_OPTION, MaintenanceTable.QUESTION_ITEM,
      MaintenanceTable.USER_QUESTION_BANK_FAVORITE, MaintenanceTable.QUESTION_BANK,
      MaintenanceTable.QUESTION_BANK_CATEGORY, MaintenanceTable.TRAINING_VIDEO_UPLOAD,
      MaintenanceTable.TRAINING_MATERIAL_UPLOAD, MaintenanceTable.FILE_OBJECT,
      MaintenanceTable.ORGANIZATION_EMPLOYEE, MaintenanceTable.ORGANIZATION_DEPARTMENT);

  public MaintenanceService(MaintenanceRepository repo, TrainingAudienceService audience,
      ObjectMapper json, PlatformTransactionManager manager) {
    this.repo = repo; this.audience = audience;
    this.json = json.copy().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    transaction = new TransactionTemplate(manager);
    transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    transaction.setTimeout(60);
  }

  public Options options(long owner) {
    var account = repo.account(owner);
    if (account == null) throw new BusinessException(ErrorCode.UNAUTHORIZED);
    return new Options(account, repo.trainings(owner), repo.departments(owner), repo.employees(owner));
  }

  public Preview preview(long owner, Selection request) {
    if (request == null) bad("请选择清理范围");
    Selection selection = request.validated();
    return transaction.execute(status -> {
      audience.lockAllocationOwner(owner);
      String id = UUID.randomUUID().toString();
      long expires = System.currentTimeMillis() + 600_000;
      if ("AFTER_PASS".equals(selection.kind)) {
        var records = selectedRetakes(owner, selection);
        var result = new Preview(id, selection.kind, expires, repo.account(owner), List.of(), List.of(),
            List.of(new Item("重考答卷（含作答明细和试题快照）", records.size())),
            List.of("首次通过的成绩、此前答卷及其他未选答卷", "学员、学习记录和考试分配"), "确认清理", selection, records);
        repo.insertOperation(id, owner, encode(selection), sha256Json(records), encode(result), expires);
        return result;
      }
      var snapshot = snapshot(owner, selection);
      var items = snapshot.rows.entrySet().stream().filter(e -> !e.getValue().isEmpty())
          .map(e -> new Item(e.getKey().label, e.getValue().size())).toList();
      var retained = new ArrayList<>(List.of("当前企业管理员账号及现有密码", "操作审计和维护记录", "服务器及 EDS 中的物理文件", "其他企业数据、平台公共题库和全局历史记录"));
      if ("RECORDS_ONLY".equals(selection.employeeMode)) retained.add("所选学员、部门、培训名单、考试名单及人员分配关系");
      if (!snapshot.scope.enterprise) retained.add("部门、题库、试卷及未选中的培训；共享考试不会随培训删除");
      var result = new Preview(id, selection.kind, expires, repo.account(owner), snapshot.trainings,
          snapshot.employees, items, retained, "确认清理", selection, null);
      repo.insertOperation(id, owner, encode(selection), snapshot.hash, encode(result), expires);
      return result;
    });
  }

  public Operation execute(long owner, String id, String confirmation) {
    if (!"确认清理".equals(confirmation)) bad("请输入“确认清理”");
    return transaction.execute(status -> {
      audience.lockAllocationOwner(owner);
      var row = repo.operation(owner, id);
      if (row == null) throw new BusinessException(ErrorCode.NOT_FOUND, "清理预览不存在");
      var preview = decode(row.get("preview_json").toString(), Preview.class);
      if ("SUCCEEDED".equals(row.get("status"))) return new Operation(id, "SUCCEEDED", preview);
      if (number(row.get("expires_at")) < System.currentTimeMillis()) bad("预览已过期，请重新预览");
      var selection = decode(row.get("selection_json").toString(), Selection.class).validated();
      if ("AFTER_PASS".equals(selection.kind)) {
        // Serialize with exam starts before checking the live records and rebuilding attempt counts.
        for (long task : preview.retakes.stream().map(r -> number(r.get("taskId"))).distinct().sorted().toList())
          if (repo.lockOwnedExam(owner, task) == null) bad("考试场次已变化，请重新预览");
        var records = selectedRetakes(owner, selection);
        if (!sha256Json(records).equals(row.get("snapshot_hash"))) bad("重考记录已变化，请重新预览");
        if (repo.deleteRows(MaintenanceTable.ASSESSMENT_ATTEMPT, records) != records.size())
          bad("答卷已变化，请重新预览");
        repo.refreshAttemptCounts(records.stream().map(r -> number(r.get("participantId"))).distinct().toList());
        repo.completeOperation(owner, id);
        return new Operation(id, "SUCCEEDED", preview);
      }
      var current = snapshot(owner, selection);
      if (!current.hash.equals(row.get("snapshot_hash"))) bad("人员或关联数据已发生变化，请重新预览后操作");
      if ("WITH_EMPLOYEES".equals(selection.employeeMode)) {
        archiveEmployeeRows(id, current);
      }
      cleanBindings(current);
      for (var table : DELETE_ORDER) {
        var rows = current.rows.get(table);
        for (int i = 0; i < rows.size(); i += 100)
          repo.deleteRows(table, rows.subList(i, Math.min(i + 100, rows.size())));
      }
      repo.completeOperation(owner, id);
      if ("WITH_EMPLOYEES".equals(selection.employeeMode)) {
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
            new org.springframework.transaction.support.TransactionSynchronization() {
              @Override public void afterCommit() {
                LOG.info("employee deletion completed ownerId={} operationId={} employees={} affected={}",
                    owner, id, preview.employees().size(), preview.items());
              }
            });
      }
      return new Operation(id, "SUCCEEDED", preview);
    });
  }

  public List<Map<String,Object>> retakes(long owner, long afterId) {
    if (afterId < 0) bad("答卷编号无效");
    return repo.afterPass(owner, afterId, List.of());
  }

  private List<Map<String,Object>> selectedRetakes(long owner, Selection selection) {
    var records = repo.afterPass(owner, 0, selection.attemptIds);
    if (records.size() != selection.attemptIds.size()) bad("所选答卷已变化或不属于本企业，请重新查询");
    return records;
  }

  public List<Operation> history(long owner) {
    return repo.history(owner).stream().map(r -> new Operation(r.get("id").toString(), r.get("status").toString(),
        decode(r.get("preview_json").toString(), Preview.class))).toList();
  }

  private Snapshot snapshot(long owner, Selection selection) {
    var options = options(owner);
    boolean all = "ENTERPRISE".equals(selection.kind);
    var trainings = options.trainings.stream().filter(r -> all || ("TRAININGS".equals(selection.kind) && (selection.trainingIds.isEmpty() || selection.trainingIds.contains(number(r.get("id")))))).toList();
    if ("TRAININGS".equals(selection.kind) && !selection.trainingIds.isEmpty() && trainings.size() != selection.trainingIds.size()) bad("培训不存在或不属于当前企业");
    if (selection.departmentId != null && options.departments.stream().noneMatch(r -> number(r.get("id")) == selection.departmentId)) bad("部门不存在或不属于当前企业");
    var employees = options.employees.stream().filter(r -> all
        || ("DEPARTMENT".equals(selection.kind) && Objects.equals(r.get("department_id"), selection.departmentId))
        || ("EMPLOYEES".equals(selection.kind) && (selection.employeeIds.isEmpty() || selection.employeeIds.contains(number(r.get("id")))))).toList();
    if ("EMPLOYEES".equals(selection.kind)) {
      if (!selection.employeeIds.isEmpty() && employees.size() != selection.employeeIds.size()) bad("学员不存在或不属于当前企业");
      if (!selection.employeeIds.isEmpty() && selection.departmentId != null && employees.stream().anyMatch(r -> !Objects.equals(r.get("department_id"), selection.departmentId)))
        bad("所选学员不全部属于指定部门，请核对名单");
    }
    if ("EMPLOYEES".equals(selection.kind) && selection.departmentId != null)
      employees = employees.stream().filter(r -> Objects.equals(r.get("department_id"), selection.departmentId)).toList();
    if (selection.filters != null) {
      var now = java.time.LocalDateTime.now();
      trainings = trainings.stream().filter(r -> selection.filters.matches(r, true, now)).toList();
      employees = employees.stream().filter(r -> selection.filters.matches(r, false, now)).toList();
    }
    if (!all && (trainings.size() > 100 || employees.size() > 100)) bad("命中超过 100 个目标，请增加筛选条件或分批指定 ID");
    var tids = trainings.stream().map(r -> number(r.get("id"))).toList();
    var eids = employees.stream().map(r -> number(r.get("id"))).toList();
    var exams = new TreeSet<Long>();
    if (all) {
      if (repo.externalReferences(owner) > 0) bad("存在公共题库或跨企业共享引用，不能整体清空，请先处理共享引用");
      exams.addAll(repo.examIds(owner));
    } else for (var training : trainings) {
      for (String field : List.of("assessment_id", "copied_assessment_id")) {
        if (training.get(field) == null) continue;
        long exam = number(training.get(field));
        if (!Objects.equals(repo.examOwner(exam), owner)) bad("关联考试归属异常，请先核对");
        if (repo.examReferencedElsewhere(exam, tids) == 0) exams.add(exam);
      }
    }
    if (!all && !employees.isEmpty() && repo.legacyCount(owner, employees.stream().map(e -> e.get("phone").toString()).toList()) > 0)
      bad("存在无法准确归属人员的历史记录，请先核对，未执行删除");
    var scope = new Scope(owner, nonempty(tids), nonempty(eids), nonempty(new ArrayList<>(exams)), all);
    var rows = new LinkedHashMap<MaintenanceTable,List<Map<String,Object>>>();
    for (var table : MaintenanceTable.values()) {
      var found = "RECORDS_ONLY".equals(selection.employeeMode) && !PERSON_RECORD_TABLES.contains(table)
          ? List.<Map<String,Object>>of() : repo.rows(table, scope);
      if (found.size() > 50_000) bad("清理范围过大，请分批处理");
      rows.put(table, found);
    }
    // Department membership and names must also remain identical between preview and execution.
    return new Snapshot(scope, rows, targets(trainings), targets(employees),
        sha256Json(List.of(selection, trainings, employees, rows)));
  }

  // Persist the locked before-images in the delete transaction. A retry of a committed
  // operation exits above, and a failed delete rolls back its archive too.
  private void archiveEmployeeRows(String id, Snapshot snapshot) {
    for (var entry : snapshot.rows.entrySet()) {
      var rows = entry.getValue();
      String table = entry.getKey().name().toLowerCase(Locale.ROOT);
      for (int i = 0; i < rows.size(); i += 50) {
        var batch = new ArrayList<Map<String, Object>>();
        for (var row : rows.subList(i, Math.min(i + 50, rows.size()))) {
          var image = new TreeMap<String, Object>(row);
          image.replaceAll((column, value) -> {
            if (value instanceof java.sql.Timestamp time)
              return java.time.LocalDateTime.ofInstant(time.toInstant(), java.time.ZoneOffset.UTC).toString();
            if (value instanceof java.time.temporal.TemporalAccessor || value instanceof java.sql.Date
                || value instanceof java.sql.Time) return value.toString();
            return value;
          });
          batch.add(image);
        }
        repo.archiveEmployeeRows(id, table, i / 50, encode(batch));
      }
    }
  }

  private void cleanBindings(Snapshot snapshot) {
    var toDelete = new ArrayList<Map<String, Object>>();
    for (var row : snapshot.rows.get(MaintenanceTable.LEARNER_PAPER_BINDING)) {
      long employee = number(row.get("employee_id"));
      if (snapshot.scope.enterprise || snapshot.scope.employeeIds.contains(employee)) {
        toDelete.add(row); continue;
      }
      try {
        var ids = json.readValue(row.get("training_ids").toString(), new TypeReference<List<Long>>() {});
        var kept = ids.stream().filter(x -> !snapshot.scope.trainingIds.contains(x)).toList();
        if (kept.isEmpty()) toDelete.add(row);
        else repo.updateBinding(snapshot.scope.owner, employee, number(row.get("paper_id")), encode(kept), kept.size() > 1);
      } catch (java.io.IOException ex) { throw new IllegalStateException("Invalid binding JSON", ex); }
    }
    for (int i = 0; i < toDelete.size(); i += 100) {
      repo.deleteRows(MaintenanceTable.LEARNER_PAPER_BINDING, toDelete.subList(i, Math.min(i + 100, toDelete.size())));
    }
  }
  private static List<Long> nonempty(List<Long> values) { return values.isEmpty() ? List.of(0L) : values; }
  private static long number(Object value) { return ((Number) value).longValue(); }
  private static List<Target> targets(List<Map<String,Object>> rows) {
    return rows.stream().map(r -> new Target(number(r.get("id")), r.get("name").toString(), (String) r.get("phone"))).toList();
  }
  private String encode(Object value) {
    try { return json.writeValueAsString(value); } catch (java.io.IOException ex) { throw new IllegalStateException(ex); }
  }
  private String sha256Json(Object value) {
    try {
      var md = MessageDigest.getInstance("SHA-256");
      try (var out = new java.security.DigestOutputStream(java.io.OutputStream.nullOutputStream(), md)) {
        json.writeValue(out, value);
      }
      return HexFormat.of().formatHex(md.digest());
    } catch (Exception ex) { throw new IllegalStateException(ex); }
  }
  private <T> T decode(String value, Class<T> type) {
    try { return json.readValue(value, type); } catch (java.io.IOException ex) { throw new IllegalStateException(ex); }
  }
  private static String sha256(String value) {
    try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
    catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
  }
  private static void bad(String message) { throw new BusinessException(ErrorCode.BAD_REQUEST, message); }
}
