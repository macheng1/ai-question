package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

/** 概览与学员管理共用。预计入职日期为 DATE，旧推送时间按东八区自然日筛选。 */
final class InvitationTime {
  private InvitationTime() {}

  static Map<String, Object> filters(LocalDate start, LocalDate end, LocalDate effectiveStart, LocalDate effectiveEnd) {
    if (start != null && end != null && start.isAfter(end))
      throw new BusinessException(ErrorCode.BAD_REQUEST, "邀请学员培训开始日期不能晚于结束日期");
    if (effectiveStart != null && effectiveEnd != null && effectiveStart.isAfter(effectiveEnd))
      throw new BusinessException(ErrorCode.BAD_REQUEST, "预计入职开始日期不能晚于结束日期");
    var filters = new HashMap<String, Object>();
    if (start != null) filters.put("inviteStart", start.atStartOfDay());
    if (end != null) filters.put("inviteEnd", end.plusDays(1).atStartOfDay());
    if (effectiveStart != null) filters.put("effectiveStart", effectiveStart);
    if (effectiveEnd != null) filters.put("effectiveEnd", effectiveEnd);
    return filters;
  }

  static void normalize(Map<String, Object> row) {
    if (row.get("pushedAt") instanceof Number millis)
      row.put("pushedAt", Instant.ofEpochMilli(millis.longValue()).toString());
  }
}
