package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/** Allowlisted business filters. Values are intersected, never interpreted as SQL. */
public record MaintenanceFilters(String trainingName, String trainingStatus, String category,
    String requirementType, String employeeName, String phone, String employeeNo,
    String employeeStatus, String learnerType, String createdFrom, String createdTo) {
  @JsonAnySetter public void unknown(String key, Object value) { bad("不支持的筛选参数：" + key); }
  public MaintenanceFilters validated(String kind) {
    var f = new MaintenanceFilters(clean(trainingName), clean(trainingStatus), clean(category),
        clean(requirementType), clean(employeeName), clean(phone), clean(employeeNo),
        clean(employeeStatus), clean(learnerType), clean(createdFrom), clean(createdTo));
    boolean training = "TRAININGS".equals(kind);
    boolean people = "EMPLOYEES".equals(kind) || "DEPARTMENT".equals(kind);
    if ((!training && Stream.of(f.trainingName,f.trainingStatus,f.category,f.requirementType).anyMatch(x->x!=null))
        || (!people && Stream.of(f.employeeName,f.phone,f.employeeNo,f.employeeStatus,f.learnerType).anyMatch(x->x!=null))
        || (!training && !people && f.active())) bad("筛选参数与清理类型不匹配");
    oneOf(f.trainingStatus, Set.of("NOT_STARTED","ONGOING","ENDED","UNSET"));
    oneOf(f.category, Set.of("UNCATEGORIZED","ONBOARDING","SAFETY","POLICY"));
    oneOf(f.requirementType, Set.of("REQUIRED","ELECTIVE"));
    oneOf(f.employeeStatus, Set.of("ACTIVE","INACTIVE"));
    oneOf(f.learnerType, Set.of("INTERNAL","EXTERNAL"));
    LocalDate from=date(f.createdFrom), to=date(f.createdTo);
    if (from!=null && to!=null && from.isAfter(to)) bad("创建日期的开始不能晚于结束");
    return f;
  }
  public boolean active() {
    return Stream.of(trainingName,trainingStatus,category,requirementType,employeeName,phone,
        employeeNo,employeeStatus,learnerType,createdFrom,createdTo).anyMatch(x->x!=null);
  }
  public boolean matches(Map<String,Object> row, boolean training, LocalDateTime now) {
    if (training) {
      if (!contains(row.get("name"),trainingName) || !equal(row.get("category"),category)
          || !equal(row.get("requirement_type"),requirementType) || !equal(status(row,now),trainingStatus)) return false;
    } else if (!contains(row.get("name"),employeeName) || !equal(row.get("phone"),phone)
        || !equal(row.get("employee_no"),employeeNo) || !equal(row.get("status"),employeeStatus)
        || !equal(row.get("learner_type"),learnerType)) return false;
    if (createdFrom==null && createdTo==null) return true;
    var created=time(row.get("created_at"));
    if (created==null) return false;
    var day=created.toLocalDate();
    return (createdFrom==null || !day.isBefore(date(createdFrom))) && (createdTo==null || !day.isAfter(date(createdTo)));
  }
  private static String status(Map<String,Object> row, LocalDateTime now) {
    var end=time(row.get("end_at")); var start=time(row.get("start_at"));
    if (end!=null && !now.isBefore(end)) return "ENDED";
    if (start!=null && now.isBefore(start)) return "NOT_STARTED";
    return start!=null || end!=null ? "ONGOING" : "UNSET";
  }
  private static LocalDateTime time(Object value) {
    if (value==null) return null;
    if (value instanceof Timestamp t) return t.toLocalDateTime();
    if (value instanceof LocalDateTime t) return t;
    throw new IllegalStateException("Unsupported maintenance date type: " + value.getClass().getName());
  }
  private static String clean(String value) {
    if (value==null || value.isBlank()) return null;
    if (value.length()>160) bad("筛选文字不能超过 160 个字符");
    return value.trim();
  }
  private static LocalDate date(String value) {
    if (value==null) return null;
    try { if (!value.matches("\\d{4}-\\d{2}-\\d{2}")) throw new IllegalArgumentException(); return LocalDate.parse(value); }
    catch (RuntimeException e) { bad("日期请使用有效的 YYYY-MM-DD 格式"); return null; }
  }
  private static void oneOf(String value, Set<String> allowed) { if (value!=null && !allowed.contains(value)) bad("不支持的筛选值："+value); }
  private static boolean contains(Object value,String filter) { return filter==null || value!=null && value.toString().toLowerCase(Locale.ROOT).contains(filter.toLowerCase(Locale.ROOT)); }
  private static boolean equal(Object value,String filter) { return filter==null || value!=null && filter.equals(value.toString()); }
  private static void bad(String message) { throw new BusinessException(ErrorCode.BAD_REQUEST,message); }
}
