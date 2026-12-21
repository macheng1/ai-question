package com.aiquestion.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** 按培训与考试的截止时间判断逾期；满意度反馈不参与完成判定。 */
public final class TrainingReminderRules {
  private static final String EXAM_OVERDUE = "考试逾期未通过";

  private TrainingReminderRules() {}

  // 管理员仍使用原始逾期原因，学员邮件遵循成绩公布设置。
  static List<String> learnerReasons(List<?> reasons, boolean resultVisible) {
    return reasons.stream()
        .map(reason -> !resultVisible && EXAM_OVERDUE.equals(reason) ? "考试已截止" : String.valueOf(reason))
        .toList();
  }

  public static List<String> reasons(
      LocalDateTime trainingEnd,
      boolean learned,
      LocalDateTime examEnd,
      boolean passed,
      LocalDateTime now) {
    var reasons = new ArrayList<String>();
    if (trainingEnd != null && now.isAfter(trainingEnd) && !learned) reasons.add("培训逾期未完成");
    if (examEnd != null && now.isAfter(examEnd) && !passed) reasons.add(EXAM_OVERDUE);
    return List.copyOf(reasons);
  }
}
