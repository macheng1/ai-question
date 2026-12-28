package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import java.time.LocalDate;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;

/** 概览、明细、导出和名单共用查询范围。培训时间、推送时间和预计入职日期各自独立。 */
public record DashboardFilters(
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end,
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate inviteStart,
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate inviteEnd,
    Long trainingId, Long departmentId, String category, Long employeeId,
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate effectiveStart,
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate effectiveEnd) {

  public static DashboardFilters of(LocalDate start, LocalDate end, LocalDate inviteStart, LocalDate inviteEnd,
      Long trainingId, Long departmentId, String category, Long employeeId) {
    return new DashboardFilters(start, end, inviteStart, inviteEnd, trainingId, departmentId, category, employeeId, null, null);
  }

  Map<String, Object> toMap() {
    if (start != null && end != null && start.isAfter(end))
      throw new BusinessException(ErrorCode.BAD_REQUEST, "开始日期不能晚于结束日期");
    if (effectiveStart != null && effectiveEnd != null && effectiveStart.isAfter(effectiveEnd))
      throw new BusinessException(ErrorCode.BAD_REQUEST, "预计入职开始日期不能晚于结束日期");
    if ((trainingId != null && trainingId <= 0) || (departmentId != null && departmentId <= 0))
      throw new BusinessException(ErrorCode.BAD_REQUEST, "筛选参数无效");
    if (employeeId != null && employeeId <= 0)
      throw new BusinessException(ErrorCode.BAD_REQUEST, "学员筛选参数无效");
    var filters = InvitationTime.filters(inviteStart, inviteEnd);
    // 培训时间按北京时间比较至结束日次日零点。预计入职时间是 DATE，直接比较日期并包含结束日。
    if (start != null) filters.put("start", start.atStartOfDay());
    if (end != null) filters.put("end", end.plusDays(1).atStartOfDay());
    if (effectiveStart != null) filters.put("effectiveStart", effectiveStart);
    if (effectiveEnd != null) filters.put("effectiveEnd", effectiveEnd);
    if (employeeId != null) filters.put("employeeId", employeeId);
    if (trainingId != null) filters.put("trainingId", trainingId);
    if (departmentId != null) filters.put("departmentId", departmentId);
    if (category != null && !category.isBlank()) filters.put("category", category);
    return filters;
  }
}
