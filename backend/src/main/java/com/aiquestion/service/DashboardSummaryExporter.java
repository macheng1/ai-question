package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 概览清单导出。勾选项只能在本次查询已授权的完整结果内筛选。 */
public final class DashboardSummaryExporter {
  private static final Map<String, String> STATUS = Map.of(
      "NOT_STARTED", "未开始", "IN_PROGRESS", "进行中", "ENDED", "已结束", "COMPLETED", "已完成");

  private DashboardSummaryExporter() {}

  public static String title(String tab) {
    return switch (tab) {
      case "trainings" -> "培训清单";
      case "people" -> "应完成人员清单";
      case "pendingPeople" -> "待完成人员清单";
      case "learners" -> "学习日志";
      default -> throw new BusinessException(ErrorCode.BAD_REQUEST, "清单类型无效");
    };
  }

  public static byte[] write(String tab, List<Map<String, Object>> rows, Set<Long> ids) throws IOException {
    String title = title(tab);
    if (ids != null) {
      if ("learners".equals(tab) || ids.isEmpty() || ids.stream().anyMatch(id -> id == null || id <= 0))
        throw new BusinessException(ErrorCode.BAD_REQUEST, "导出选择无效");
      String key = "trainings".equals(tab) ? "id" : "employeeId";
      rows = rows.stream().filter(row -> row.get(key) instanceof Number id && ids.contains(id.longValue())).toList();
      if (rows.size() != ids.size())
        throw new BusinessException(ErrorCode.BAD_REQUEST, "部分选择已失效，请刷新后重新选择");
    }
    if ("learners".equals(tab)) return DashboardLogExporter.write(rows);
    if ("trainings".equals(tab)) {
      String[] headers = {"培训名称", "培训状态", "培训人数", "已完成培训人数", "未完成培训人数"};
      return DashboardLogExporter.workbook(rows, title, headers, false, row -> new Object[] {
          row.get("name"), STATUS.getOrDefault(text(row.get("trainingStatus")), "—"),
          row.get("assigned"), row.get("completed"), row.get("pending")});
    }
    String[] headers = {"姓名", "手机号", "部门", "邮箱", "推送时间", "应参与培训数", "已完成培训数",
        "正在进行培训数", "未开始培训数", "待完成培训数", "培训状态"};
    return DashboardLogExporter.workbook(rows, title, headers, false, row -> new Object[] {
        row.get("name"), text(row.get("phone")), text(row.get("departmentName")), text(row.get("email")),
        DashboardLogExporter.time(row.get("pushedAt")), row.get("assigned"), row.get("completed"),
        row.get("inProgress"), row.get("notStarted"), row.get("pending"), STATUS.getOrDefault(text(row.get("status")), "—")});
  }

  private static String text(Object value) {
    String text = Objects.toString(value, "");
    return text.isBlank() ? "—" : text;
  }
}
