package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.repository.NotificationRepository;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationService {
  private static final int READ_BATCH_SIZE = 500;

  public record Unread(long unreadCount) {}
  public record Page(List<NotificationRepository.Item> rows, long total, int page, int pageSize,
                     long unreadCount) {}

  private final NotificationRepository repository;

  public NotificationService(NotificationRepository repository) {
    this.repository = repository;
  }

  public Unread unreadCount(long owner, long admin) {
    return new Unread(repository.unreadCount(owner, admin));
  }

  public List<String> unreadIds(long owner, long admin) {
    return repository.unreadIds(owner, admin);
  }

  @Transactional(readOnly = true)
  public Page list(long owner, long admin, int page, int pageSize) {
    if (page < 1 || pageSize < 1 || pageSize > 100)
      throw new BusinessException(ErrorCode.BAD_REQUEST, "分页参数无效");
    long total = repository.total(owner);
    int current = (int) Math.min(page, total == 0 ? 1 : (total - 1) / pageSize + 1);
    var rows = repository.list(owner, admin, (current - 1L) * pageSize, pageSize);
    return new Page(rows, total, current, pageSize, repository.unreadCount(owner, admin));
  }

  @Transactional
  public Unread markRead(long owner, long admin, long id) {
    if (id <= 0) throw new BusinessException(ErrorCode.BAD_REQUEST, "通知编号无效");
    if (repository.markRead(owner, admin, id) == 0 && !repository.exists(owner, id))
      throw new BusinessException(ErrorCode.NOT_FOUND, "通知不存在");
    return unreadCount(owner, admin);
  }

  @Transactional
  public Unread markAllRead(long owner, long admin, List<Long> ids) {
    if (ids == null || ids.isEmpty() || ids.stream().anyMatch(id -> id == null || id <= 0))
      throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择需要标记的通知");
    // 限定首次点击时跨页取得的未读批次，重试不能覆盖新到或刚结束处理的批次。
    for (int offset = 0; offset < ids.size(); offset += READ_BATCH_SIZE) {
      repository.markAllRead(owner, admin, ids.subList(offset, Math.min(offset + READ_BATCH_SIZE, ids.size())));
    }
    return unreadCount(owner, admin);
  }
}
