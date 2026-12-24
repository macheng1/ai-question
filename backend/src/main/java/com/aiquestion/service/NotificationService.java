package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.repository.NotificationRepository;
import com.aiquestion.repository.NotificationRepository.Window;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationService {
  private static final int READ_BATCH_SIZE = 500;
  private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");

  public record Unread(long unreadCount) {}
  public record Today(NotificationRepository.Summary summary, List<String> unreadIds, long unreadCount) {}
  public record Page(List<NotificationRepository.Item> rows, long total, int page, int pageSize,
                     long unreadCount) {}

  private final NotificationRepository repository;
  private final Clock clock;

  @Autowired
  public NotificationService(NotificationRepository repository) {
    this(repository, Clock.system(BEIJING));
  }

  NotificationService(NotificationRepository repository, Clock clock) {
    this.repository = repository;
    this.clock = clock.withZone(BEIJING);
  }

  private Window todayWindow() {
    var day = LocalDate.now(clock);
    return new Window(day.atStartOfDay(BEIJING).toInstant(), day.plusDays(1).atStartOfDay(BEIJING).toInstant());
  }

  // 汇总和未读批次共用同一数据快照，避免把查询期间新到的批次一并标为已读。
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Today today(long owner, long admin) {
    var window = todayWindow();
    var summary = repository.summary(owner, window);
    if (summary == null) return new Today(null, List.of(), 0);
    var ids = repository.unreadIds(owner, admin, window);
    return new Today(summary, ids, ids.isEmpty() ? 0 : 1);
  }

  public Unread todayUnreadCount(long owner, long admin) {
    return new Unread(repository.hasUnread(owner, admin, todayWindow()) ? 1 : 0);
  }

  @Transactional
  public Unread markTodayRead(long owner, long admin, List<Long> ids) {
    var window = todayWindow();
    markSelection(owner, admin, ids, window);
    return new Unread(repository.hasUnread(owner, admin, window) ? 1 : 0);
  }

  public Unread unreadCount(long owner, long admin) {
    return new Unread(repository.unreadCount(owner, admin));
  }

  public List<String> unreadIds(long owner, long admin) {
    return repository.unreadIds(owner, admin, null);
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
    markSelection(owner, admin, ids, null);
    return unreadCount(owner, admin);
  }

  private void markSelection(long owner, long admin, List<Long> ids, Window window) {
    if (ids == null || ids.isEmpty() || ids.stream().anyMatch(id -> id == null || id <= 0))
      throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择需要标记的通知");
    // 只写入本次选择的批次，重试不能覆盖新到或刚结束处理的批次。
    for (int offset = 0; offset < ids.size(); offset += READ_BATCH_SIZE) {
      repository.markAllRead(owner, admin, ids.subList(offset, Math.min(offset + READ_BATCH_SIZE, ids.size())), window);
    }
  }
}
