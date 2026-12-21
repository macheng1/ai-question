package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

/** 概览和学员管理共用成功推送的时间范围。数据库会话为东八区，结束日全天计入。 */
final class InvitationTime {
  private InvitationTime() {}

  static Map<String, Object> filters(LocalDate start, LocalDate end) {
    if (start != null && end != null && start.isAfter(end))
      throw new BusinessException(ErrorCode.BAD_REQUEST, "邀请学员培训开始日期不能晚于结束日期");
    var filters = new HashMap<String, Object>();
    if (start != null) filters.put("inviteStart", start.atStartOfDay());
    if (end != null) filters.put("inviteEnd", end.plusDays(1).atStartOfDay());
    return filters;
  }

  static void normalize(Map<String, Object> row) {
    if (row.get("pushedAt") instanceof Number millis)
      row.put("pushedAt", Instant.ofEpochMilli(millis.longValue()).toString());
  }
}
