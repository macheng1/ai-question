package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.repository.DashboardExamHistoryRepository;
import com.aiquestion.repository.DashboardExamHistoryRepository.Attempt;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DashboardExamHistoryService {
  private final DashboardExamHistoryRepository repository;

  public DashboardExamHistoryService(DashboardExamHistoryRepository repository) {
    this.repository = repository;
  }

  public record Page(List<Attempt> rows, long total, int page, int pageSize) {}

  @Transactional(readOnly = true)
  public Page history(long owner, long employeeId, LocalDate start, LocalDate end, LocalDate inviteStart,
      LocalDate inviteEnd, Long trainingId, Long departmentId, String category, int page, int pageSize) {
    return history(owner, DashboardFilters.of(start, end, inviteStart, inviteEnd, trainingId, departmentId, category, employeeId),
        page, pageSize);
  }

  @Transactional(readOnly = true)
  public Page history(long owner, DashboardFilters scope, int page, int pageSize) {
    if (scope.employeeId() == null)
      throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择学员");
    if (page < 1 || page > 1000000 || !Set.of(10, 20, 50).contains(pageSize))
      throw new BusinessException(ErrorCode.BAD_REQUEST, "分页参数无效");
    var filters = scope.toMap();

    long total = repository.count(owner, filters);
    if (total == 0) return new Page(List.of(), 0, 1, pageSize);
    int current = (int) Math.min(page, 1 + (total - 1) / pageSize);
    return new Page(repository.list(owner, filters, (current - 1) * pageSize, pageSize), total, current, pageSize);
  }
}
