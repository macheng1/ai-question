package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;
import java.io.ByteArrayInputStream;
import java.util.*;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class DashboardLogExporterTest {
  @Test
  void failedExamSheetPreservesNumericScoresAndDoesNotIncludePhonesOrStudyColumns() throws Exception {
    var item = new HashMap<String, Object>(Map.of("name", "学员", "departmentName", "测试部", "trainingName", "培训",
        "examName", "=1+2", "score", 0, "totalScore", 120, "passScore", 72.5, "attemptCount", 2,
        "examStatus", "FAILED", "phone", "13800000000"));
    item.put("employeeId", 5L);
    item.put("trainingId", 4L);
    item.put("maxAttempts", 2);
    item.put("passed", false);
    try (var book = new XSSFWorkbook(new ByteArrayInputStream(DashboardLogExporter.writeFailedExams(List.of(item))))) {
      var sheet = book.getSheet("考试未通过人员清单");
      assertEquals(1, book.getNumberOfSheets());
      assertEquals(10, sheet.getRow(0).getLastCellNum());
      assertEquals("未通过培训数", sheet.getRow(0).getCell(9).getStringCellValue());
      var row = sheet.getRow(1);
      assertEquals("=1+2", row.getCell(3).getStringCellValue());
      assertEquals(0, row.getCell(4).getNumericCellValue());
      assertEquals(120, row.getCell(5).getNumericCellValue());
      assertEquals(72.5, row.getCell(6).getNumericCellValue());
      assertEquals(2, row.getCell(7).getNumericCellValue());
      assertEquals("未通过", row.getCell(8).getStringCellValue());
      assertEquals(1, row.getCell(9).getNumericCellValue());
    }
  }

  @Test
  void failedExamSummaryUsesLatestScorePerEmployeeAndKeepsEachTrainingInDetails() throws Exception {
    var rows = new ArrayList<Map<String, Object>>();
    for (long id : List.of(3L, 1L, 2L)) {
      var row = new HashMap<String, Object>();
      row.put("employeeId", id == 1 ? 22L : 21L);
      row.put("name", "同名学员");
      row.put("trainingId", id);
      row.put("trainingName", "培训" + id);
      row.put("score", id * 10);
      row.put("attemptId", id);
      row.put("submittedAt", java.time.LocalDateTime.of(2026, 12, 29, 10, 5 - (int) id));
      row.put("attemptCount", 2);
      row.put("maxAttempts", 2);
      row.put("passed", false);
      row.put("examStatus", "FAILED");
      rows.add(row);
    }
    try (var book = new XSSFWorkbook(new ByteArrayInputStream(DashboardLogExporter.writeFailedExams(rows)))) {
      var sheet = book.getSheet("考试未通过人员清单");
      assertEquals(2, sheet.getLastRowNum());
      assertEquals("名单序号", sheet.getRow(0).getCell(10).getStringCellValue());
      var scores = new HashMap<String, Double>();
      var numbers = new HashMap<String, Double>();
      for (int i = 1; i <= 2; i++) {
        var row = sheet.getRow(i);
        String training = row.getCell(2).getStringCellValue();
        scores.put(training, row.getCell(4).getNumericCellValue());
        numbers.put(training, row.getCell(10).getNumericCellValue());
        assertEquals(training.equals("培训2") ? 2 : 1, row.getCell(9).getNumericCellValue());
      }
      assertEquals(Map.of("培训1", 10.0, "培训2", 20.0), scores);
      assertEquals(Set.of(1.0, 2.0), new HashSet<>(numbers.values()));
      var details = book.getSheet("未通过培训明细");
      assertEquals(3, details.getLastRowNum());
      assertEquals("名单序号", details.getRow(0).getCell(9).getStringCellValue());
      var links = new HashMap<String, Double>();
      for (int i = 1; i <= 3; i++) {
        var row = details.getRow(i);
        links.put(row.getCell(2).getStringCellValue(), row.getCell(9).getNumericCellValue());
      }
      assertEquals(Map.of("培训1", numbers.get("培训1"), "培训2", numbers.get("培训2"),
          "培训3", numbers.get("培训2")), links);
    }
  }

  @Test
  void exportsNumbersMissingValuesAndLiteralText() throws Exception {
    var row = new HashMap<String, Object>();
    row.put("name", "=SUM(1,2)");
    row.put("phone", "13900001001");
    row.put("assessmentId", 1L);
    row.put("score", 0);
    row.put("studiedHours", 5 / 3600.0);
    row.put("progress", 25);
    row.put("examStatus", "FAILED");
    row.put("missingDuration", 1);
    row.put("startedAt", "2026-11-11T01:00:00Z");
    try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(DashboardLogExporter.write(List.of(row))))) {
      var sheet = workbook.getSheetAt(0);
      assertEquals(1, sheet.getLastRowNum());
      var headers = new ArrayList<String>();
      sheet.getRow(0).forEach(cell -> headers.add(cell.getStringCellValue()));
      assertEquals(List.of("姓名", "手机号", "部门", "培训名称", "整体状态", "学习进度", "有效学时", "考试状态",
          "逾期情况", "开始学习", "整体完成", "考试分数", "答题次数", "考试用时", "有效学习秒数（可汇总）", "预计入职时间"), headers);
      var data = sheet.getRow(1);
      assertEquals(CellType.STRING, data.getCell(0).getCellType());
      assertEquals("13900001001", data.getCell(1).getStringCellValue());
      assertEquals("25%", new org.apache.poi.ss.usermodel.DataFormatter().formatCellValue(data.getCell(5)));
      assertEquals(5, data.getCell(14).getNumericCellValue());
      assertEquals("5秒 缺失", new org.apache.poi.ss.usermodel.DataFormatter().formatCellValue(data.getCell(6)));
      assertEquals("未通过", data.getCell(7).getStringCellValue());
      assertEquals("—", data.getCell(8).getStringCellValue());
      assertEquals("2026/11/11 09:00:00", data.getCell(9).getStringCellValue());
      assertEquals(0, data.getCell(11).getNumericCellValue());
      assertEquals("—", data.getCell(13).getStringCellValue());
      assertEquals("—", data.getCell(15).getStringCellValue());
    }
  }

  @Test
  void logsAndIncompleteRosterUseCalendarDatesWithoutFallingBackToPushTime() throws Exception {
    var rows = List.<Map<String, Object>>of(
        Map.of("effectiveDate", "2027-01-03", "pushedAt", "2026-12-31T16:02:03Z"),
        Map.of("effectiveDate", java.time.LocalDate.of(2026, 12, 31)),
        Map.of("effectiveDate", java.sql.Date.valueOf("2027-01-01")),
        Map.of("pushedAt", "2026-12-31T15:59:59.999Z"),
        Map.of("effectiveDate", ""),
        Map.of());
    for (var bytes : List.of(DashboardLogExporter.write(rows), DashboardLogExporter.writeRoster(rows))) {
      try (var book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
        var sheet = book.getSheetAt(0);
        int dateColumn = sheet.getSheetName().equals("学习日志") ? 15 : 10;
        assertEquals(dateColumn + 1, sheet.getRow(0).getLastCellNum());
        String[] expected = {"预计入职时间", "2027-01-03", "2026-12-31", "2027-01-01", "—", "—", "—"};
        for (int i = 0; i < expected.length; i++)
          assertEquals(expected[i], sheet.getRow(i).getCell(dateColumn).getStringCellValue());
      }
    }
    try (var book = new XSSFWorkbook(new ByteArrayInputStream(DashboardLogExporter.writeOverdue(rows)))) {
      var sheet = book.getSheetAt(0);
      assertEquals(10, sheet.getRow(0).getLastCellNum());
      assertEquals(10, sheet.getRow(1).getLastCellNum());
    }
  }

  @Test
  void allExportsUseReadableNumericDurations() throws Exception {
    int[] seconds = {0, 30, 90, 3600, 3661, 90061};
    String[] labels = {"0秒", "30秒", "1分30秒", "1小时", "1小时1分1秒", "25小时1分1秒"};
    var rows = new ArrayList<Map<String, Object>>();
    for (int value : seconds) rows.add(Map.of("studiedHours", value / 3600.0));
    for (byte[] bytes : List.of(DashboardLogExporter.write(rows), DashboardLogExporter.writeRoster(rows), DashboardLogExporter.writeOverdue(rows))) {
      try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
        var formatter = new org.apache.poi.ss.usermodel.DataFormatter();
        var sheet = workbook.getSheetAt(0);
        int secondsColumn = sheet.getSheetName().equals("学习日志") ? 14 : 9;
        assertEquals("有效学习秒数（可汇总）", sheet.getRow(0).getCell(secondsColumn).getStringCellValue());
        for (int i = 0; i < seconds.length; i++) {
          var cell = sheet.getRow(i + 1).getCell(6);
          assertEquals(CellType.STRING, cell.getCellType());
          var numeric = sheet.getRow(i + 1).getCell(secondsColumn);
          assertEquals(seconds[i], numeric.getNumericCellValue(), 1e-10);
          assertEquals(labels[i], formatter.formatCellValue(cell));
        }
      }
    }
  }
  @Test
  void examDurationUsesSecondsAndPreservesMissingValues() throws Exception {
    var rows = new ArrayList<Map<String, Object>>();
    rows.add(Map.of());
    for (double seconds : new double[]{0, 0.2, 30, 90, 3661, 90061})
      rows.add(Map.of("durationSeconds", seconds));
    String[] expected = {"—", "0秒", "不足1秒", "30秒", "1分30秒", "1小时1分1秒", "25小时1分1秒"};
    try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(DashboardLogExporter.write(rows)))) {
      var formatter = new org.apache.poi.ss.usermodel.DataFormatter();
      for (int i = 0; i < expected.length; i++)
        assertEquals(expected[i], formatter.formatCellValue(workbook.getSheetAt(0).getRow(i + 1).getCell(13)));
    }
  }
}
