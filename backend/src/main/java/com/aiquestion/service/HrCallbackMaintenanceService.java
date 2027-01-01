package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.repository.PreOnboardingIntegrationRepository;
import com.aiquestion.repository.RepositoryRows;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/** Tenant-scoped inspection and recovery of failed HR callback tasks. */
@Service
public class HrCallbackMaintenanceService {
  private final PreOnboardingIntegrationRepository persistence;
  private final PreOnboardingResultService results;

  public HrCallbackMaintenanceService(PreOnboardingIntegrationRepository persistence, PreOnboardingResultService results) {
    this.persistence = persistence;
    this.results = results;
  }

  public record FailedCallback(long id, long employeeId, String name, String phone, String batchCode,
      String result, int retryCount, Integer lastHttpStatus, String lastError, String failedAt) {}
  public record Page(List<FailedCallback> records, long total, int page, int pageSize) {}
  public record RetryResult(long taskId, String status, String message) {}

  public Page failed(long owner, int page, int pageSize, String keyword) {
    if (page < 1 || pageSize < 1 || pageSize > 100)
      throw new BusinessException(ErrorCode.BAD_REQUEST, "分页参数无效");
    String clean = keyword == null ? null : keyword.trim();
    if (clean != null && clean.isBlank()) clean = null;
    if (clean != null && clean.length() > 100)
      throw new BusinessException(ErrorCode.BAD_REQUEST, "搜索内容不能超过100个字符");
    long offset = (long) (page - 1) * pageSize;
    if (offset > Integer.MAX_VALUE)
      throw new BusinessException(ErrorCode.BAD_REQUEST, "分页参数无效");
    long total = persistence.countFailedCallbacks(owner, clean);
    List<FailedCallback> records = total == 0 ? List.of()
        : persistence.findFailedCallbacks(owner, clean, (int) offset, pageSize).stream()
            .map(HrCallbackMaintenanceService::row).toList();
    return new Page(records, total, page, pageSize);
  }

  public RetryResult retry(long owner, long taskId) {
    if (taskId <= 0) throw new BusinessException(ErrorCode.BAD_REQUEST, "任务编号无效");
    int affected = persistence.resetCallbackForRetry(owner, taskId);
    HrLog.info(owner, "hr.callback manual_retry source=maintenance_page taskId={} recorded={}", taskId, affected);
    if (affected == 0)
      throw new BusinessException(ErrorCode.NOT_FOUND, "失败回传任务不存在或当前不可重试");
    return new RetryResult(taskId, "PENDING", "任务已恢复，将在下一次回传扫描时重试");
  }

  public List<PreOnboardingResultService.QueueResult> queueBatch(long owner, List<Long> employeeIds) {
    if (employeeIds == null || employeeIds.isEmpty() || employeeIds.size() > 100
        || employeeIds.stream().anyMatch(id -> id == null || id <= 0)) {
      throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择 1 至 100 名有效学员");
    }
    var outcomes = new ArrayList<PreOnboardingResultService.QueueResult>();
    for (long employeeId : new LinkedHashSet<>(employeeIds)) {
      try {
        outcomes.add(results.queueFromMaintenance(owner, employeeId));
      } catch (DataAccessException | TransactionException ex) {
        HrLog.warn(owner, "hr.callback manual_queue_failed employeeId={} type={}", employeeId, ex.getClass().getSimpleName());
        outcomes.add(new PreOnboardingResultService.QueueResult(employeeId,
            PreOnboardingResultService.QueueStatus.ERROR, null, List.of("处理失败，请查看维护日志后重试")));
      }
    }
    return List.copyOf(outcomes);
  }

  private static FailedCallback row(Map<String, Object> value) {
    Object http = value.get("lastHttpStatus");
    return new FailedCallback(RepositoryRows.longValue(value, "id"),
        RepositoryRows.longValue(value, "employeeId"), RepositoryRows.string(value, "name"),
        RepositoryRows.string(value, "phone"), RepositoryRows.string(value, "batchCode"),
        RepositoryRows.string(value, "result"), RepositoryRows.intValue(value, "retryCount"),
        http instanceof Number number ? number.intValue() : null,
        RepositoryRows.string(value, "lastError"), time(value.get("failedAt")));
  }

  private static String time(Object value) {
    if (value == null) return null;
    if (value instanceof java.time.LocalDateTime dateTime) return dateTime.toString();
    if (value instanceof java.sql.Timestamp timestamp) return timestamp.toLocalDateTime().toString();
    return value.toString();
  }
}
