package com.aiquestion.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.sql.Timestamp;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

/** 学习日志导出，统计口径由 DashboardService 统一提供。 */
public final class DashboardLogExporter {
  private DashboardLogExporter() {}

  private static final String[] LOG_HEADERS = {"姓名", "手机号", "部门", "培训名称", "整体状态", "学习进度",
      "有效学时", "考试状态", "逾期情况", "开始学习", "整体完成", "考试分数", "答题次数", "考试用时", "有效学习秒数（可汇总）"};
  private static final String[] ROSTER_HEADERS = {"姓名", "手机号", "部门", "培训名称", "整体状态", "学习进度（%）",
      "有效学时", "考试状态", "逾期情况", "有效学习秒数（可汇总）"};
  private static final Map<String, String> STATUSES = Map.of(
      "NOT_STARTED", "未开始", "IN_PROGRESS", "进行中", "COMPLETED", "已完成",
      "PASSED", "已通过", "FAILED", "未通过", "NONE", "无考试", "PENDING_REVIEW", "待批阅");

  public static byte[] write(List<Map<String, Object>> rows) throws IOException {
    return writeWithEffectiveDate(rows, false, "学习日志");
  }

  public static byte[] writeRoster(List<Map<String, Object>> rows) throws IOException {
    return writeWithEffectiveDate(rows, true, "未完成人员名单");
  }

  public static byte[] writeOverdue(List<Map<String, Object>> rows) throws IOException {
    return workbook(rows, "逾期需跟进人员清单", ROSTER_HEADERS, false, source -> studyValues(source, true));
  }

  public static byte[] writeFailedExams(List<Map<String, Object>> rows) throws IOException {
    return failedExamRoster(rows).content();
  }

  record FailedExamRoster(byte[] content, int learnerCount) {}

  // 在名单筛选和勾选校验之后按人汇总，转发和直接下载沿用同一份人员清单。
  static FailedExamRoster failedExamRoster(List<Map<String, Object>> rows) throws IOException {
    var learners = DashboardService.failedLearners(rows);
    String[] headers = {"姓名", "部门", "培训名称", "考试名称", "考试成绩", "满分", "及格分", "考试次数", "考试状态"};
    boolean hasDetails = rows.size() > learners.size();
    var summaryHeaders = Arrays.copyOf(headers, headers.length + (hasDetails ? 2 : 1));
    summaryHeaders[headers.length] = "未通过培训数";
    if (hasDetails) summaryHeaders[headers.length + 1] = "名单序号";
    var content = workbook(book -> {
      // 同名同部门时也可跨表核对。序号仅在本文件有效，无需导出手机号或内部 ID。
      var numbers = new HashMap<Long, Integer>();
      writeSheet(book, learners, "考试未通过人员清单", summaryHeaders, false, learner -> {
        var values = Arrays.copyOf(failedExamValues(learner), summaryHeaders.length);
        values[headers.length] = ((List<?>) learner.get("failedExamDetails")).size();
        if (hasDetails) {
          int number = numbers.size() + 1;
          numbers.put(((Number) learner.get("employeeId")).longValue(), number);
          values[headers.length + 1] = number;
        }
        return values;
      });
      if (hasDetails) {
        var detailHeaders = Arrays.copyOf(headers, headers.length + 1);
        detailHeaders[headers.length] = "名单序号";
        writeSheet(book, rows, "未通过培训明细", detailHeaders, false, row -> {
          var values = Arrays.copyOf(failedExamValues(row), detailHeaders.length);
          values[headers.length] = numbers.get(((Number) row.get("employeeId")).longValue());
          return values;
        });
      }
    });
    return new FailedExamRoster(content, learners.size());
  }

  private static Object[] failedExamValues(Map<String, Object> row) {
    return new Object[] {row.get("name"), row.get("departmentName"), row.get("trainingName"), row.get("examName"),
        row.get("score"), row.get("totalScore"), row.getOrDefault("passScore", "—"),
        row.get("attemptCount"), label(row.get("examStatus"))};
  }

  private static byte[] writeWithEffectiveDate(List<Map<String, Object>> rows, boolean roster, String sheetName) throws IOException {
    String[] columns = roster ? ROSTER_HEADERS : LOG_HEADERS;
    var headers = Arrays.copyOf(columns, columns.length + 1);
    headers[columns.length] = "预计入职时间";
    return workbook(rows, sheetName, headers, !roster, source -> {
      var values = Arrays.copyOf(studyValues(source, roster), headers.length);
      values[columns.length] = effectiveDate(source);
      return values;
    });
  }

  private static Object[] studyValues(Map<String, Object> source, boolean roster) {
    boolean missing = source.get("missingDuration") instanceof Number n && n.longValue() > 0;
    Object reasons = source.get("overdueReasons");
    String overdue = reasons instanceof List<?> list ? String.join("；", list.stream().map(String::valueOf).toList()) : "";
    double hours = number(source.get("studiedHours"));
    String duration = DurationText.hours(hours) + (missing ? " 缺失" : "");
    double seconds = Math.floor(Math.max(0, hours) * 3600 + 1e-7);
    return roster ? new Object[] {source.get("name"), source.get("phone"), source.get("departmentName"),
        source.get("trainingName"), label(source.get("status")), source.get("progress"),
        duration, label(source.get("examStatus")), overdue, seconds} : new Object[] {
        source.get("name"), source.get("phone"), source.get("departmentName"), source.get("trainingName"),
        label(source.get("status")), number(source.get("progress")) / 100, duration, label(source.get("examStatus")),
        overdue.isEmpty() ? "—" : overdue, time(source.get("startedAt")), time(source.get("completedAt")),
        source.get("score") == null ? "—" : source.get("score"), source.get("attemptCount"),
        examDuration(source.get("durationSeconds")), seconds};
  }

  static byte[] workbook(List<Map<String, Object>> rows, String sheetName, String[] headers,
      boolean formatProgress, Function<Map<String, Object>, Object[]> valuesFor) throws IOException {
    return workbook(book -> writeSheet(book, rows, sheetName, headers, formatProgress, valuesFor));
  }

  private static byte[] workbook(Consumer<SXSSFWorkbook> writeSheets) throws IOException {
    var workbook = new SXSSFWorkbook(200);
    workbook.setCompressTempFiles(true);
    try (workbook; var output = new ByteArrayOutputStream()) {
      writeSheets.accept(workbook);
      workbook.write(output);
      return output.toByteArray();
    } finally {
      workbook.dispose();
    }
  }

  private static void writeSheet(SXSSFWorkbook workbook, List<Map<String, Object>> rows, String sheetName,
      String[] headers, boolean formatProgress, Function<Map<String, Object>, Object[]> valuesFor) {
    var sheet = workbook.createSheet(sheetName);
    var headerStyle = workbook.createCellStyle();
    var font = workbook.createFont();
    font.setBold(true);
    headerStyle.setFont(font);
    var header = sheet.createRow(0);
    for (int i = 0; i < headers.length; i++) {
      header.createCell(i).setCellValue(headers[i]);
      header.getCell(i).setCellStyle(headerStyle);
      int width = switch (headers[i]) {
        case "培训名称", "考试名称", "逾期情况" -> 36;
        case "有效学习秒数（可汇总）" -> 26;
        default -> 22;
      };
      sheet.setColumnWidth(i, width * 256);
    }
    var percentStyle = workbook.createCellStyle();
    percentStyle.setDataFormat(workbook.createDataFormat().getFormat("0%"));
    int index = 1;
    for (var source : rows) {
      var values = valuesFor.apply(source);
      var row = sheet.createRow(index++);
      for (int i = 0; i < values.length; i++) {
        var cell = row.createCell(i);
        if (formatProgress && i == 5) cell.setCellStyle(percentStyle);
        if (values[i] instanceof Number number) cell.setCellValue(number.doubleValue());
        else if (values[i] != null) cell.setCellValue(values[i].toString());
      }
    }
    sheet.createFreezePane(0, 1);
    sheet.setAutoFilter(new CellRangeAddress(0, rows.size(), 0, headers.length - 1));
  }

  private static String label(Object value) {
    return value == null ? "" : STATUSES.getOrDefault(value.toString(), value.toString());
  }

  private static double number(Object value) {
    return value instanceof Number n ? n.doubleValue() : 0;
  }


  private static String examDuration(Object seconds) {
    return seconds instanceof Number n ? DurationText.hours(n.doubleValue() / 3600.0) : "—";
  }

  // HR 的预计入职时间是日历日期，保持 yyyy-MM-dd，不做时区换算。
  static String effectiveDate(Map<String, Object> source) {
    String date = Objects.toString(source.get("effectiveDate"), "");
    return date.isBlank() ? "—" : date;
  }

  private static String time(Object value) {
    if (value == null) return "—";
    var zone = ZoneId.of("Asia/Shanghai");
    LocalDateTime date;
    if (value instanceof Timestamp timestamp) date = timestamp.toInstant().atZone(zone).toLocalDateTime();
    else if (value instanceof LocalDateTime local) date = local;
    else date = Instant.parse(value.toString()).atZone(zone).toLocalDateTime();
    return date.format(DateTimeFormatter.ofPattern("yyyy/M/d HH:mm:ss"));
  }
}
