package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.repository.NotificationRepository;
import com.aiquestion.repository.NotificationRepository.Summary;
import com.aiquestion.repository.NotificationRepository.UnreadBatch;
import com.aiquestion.repository.NotificationRepository.Window;
import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationService {
  private static final int READ_BATCH_SIZE = 500;
  private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");

  public record Unread(long unreadCount) {}
  public record Today(Summary summary, List<String> unreadIds, long unreadCount) {}
  public record Day(@JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate date, Summary summary,
                    List<String> unreadIds) {}
  public record DailyPage(List<Day> rows, long total, int page, int pageSize, long unreadCount,
                          long batchCount, long unreadBatchCount,
                          @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate today) {}
  public record UnreadSnapshot(long batchCount, List<String> ids) {}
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

  private static Window dateRange(LocalDate first, LocalDate last) {
    return new Window(first.atStartOfDay(BEIJING).toInstant(), last.plusDays(1).atStartOfDay(BEIJING).toInstant());
  }

  private Window todayWindow() {
    var today = LocalDate.now(clock);
    return dateRange(today, today);
  }

  private static LocalDate pushDay(Summary summary) {
    return summary.pushedAt().atZone(BEIJING).toLocalDate();
  }

  // 先按日期分页，再一次性取回本页未读批次，避免拆分同日推送或逐天查库。
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public DailyPage daily(long owner, long admin, int page, int pageSize) {
    validatePage(page, pageSize);
    var stats = repository.dailyStats(owner, admin);
    var today = LocalDate.now(clock);
    if (stats.total() == 0) return new DailyPage(List.of(), 0, 1, pageSize, 0, 0, 0, today);
    int current = currentPage(page, pageSize, stats.total());
    var summaries = repository.dailySummaries(owner, (current - 1L) * pageSize, pageSize);
    var range = dateRange(pushDay(summaries.get(summaries.size() - 1)), pushDay(summaries.get(0)));
    var unread = repository.unreadBatchesByDay(owner, admin, range).stream().collect(
        Collectors.groupingBy(UnreadBatch::pushDay, Collectors.mapping(UnreadBatch::id, Collectors.toList())));
    var rows = summaries.stream().map(summary -> {
      var day = pushDay(summary);
      return new Day(day, summary, unread.getOrDefault(day, List.of()));
    }).toList();
    return new DailyPage(rows, stats.total(), current, pageSize, stats.unreadCount(),
        stats.batchCount(), stats.unreadBatchCount(), today);
  }

  public Unread dailyUnreadCount(long owner, long admin) {
    return new Unread(repository.dailyUnreadCount(owner, admin));
  }

  // 已读旧批次与新增推送可能让未读数保持不变。终态批次总数只增不减，必须与未读 ID 取自同一快照。
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public UnreadSnapshot dailyUnreadIds(long owner, long admin) {
    return new UnreadSnapshot(repository.total(owner), unreadIds(owner, admin));
  }

  @Transactional
  public Unread markDailyRead(long owner, long admin, LocalDate date, List<Long> ids) {
    markSelection(owner, admin, ids, date == null ? null : dateRange(date, date));
    return dailyUnreadCount(owner, admin);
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

  private static void validatePage(int page, int pageSize) {
    if (page < 1 || pageSize < 1 || pageSize > 100)
      throw new BusinessException(ErrorCode.BAD_REQUEST, "分页参数无效");
  }

  private static int currentPage(int page, int pageSize, long total) {
    return (int) Math.min(page, total == 0 ? 1 : (total - 1) / pageSize + 1);
  }

  @Transactional(readOnly = true)
  public Page list(long owner, long admin, int page, int pageSize) {
    validatePage(page, pageSize);
    long total = repository.total(owner);
    int current = currentPage(page, pageSize, total);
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
