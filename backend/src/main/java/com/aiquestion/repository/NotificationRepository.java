package com.aiquestion.repository;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface NotificationRepository {
  record Item(String id, String batchCode, @JsonFormat(shape = JsonFormat.Shape.STRING) Instant pushedAt,
              int total, int created, int updated, int unchanged, int failed, String status, boolean read) {}
  record Window(Instant start, Instant end) {}
  record Summary(long total, long created, long updated, long unchanged, long failed,
                 @JsonFormat(shape = JsonFormat.Shape.STRING) Instant pushedAt) {}
  record DailyStats(long total, long unreadCount, long batchCount, long unreadBatchCount) {}
  record UnreadBatch(LocalDate pushDay, String id) {}

  DailyStats dailyStats(@Param("owner") long owner, @Param("admin") long admin);

  long dailyUnreadCount(@Param("owner") long owner, @Param("admin") long admin);

  List<Summary> dailySummaries(@Param("owner") long owner, @Param("offset") long offset,
                               @Param("pageSize") int pageSize);

  List<UnreadBatch> unreadBatchesByDay(@Param("owner") long owner, @Param("admin") long admin,
                                      @Param("window") Window window);

  Summary summary(@Param("owner") long owner, @Param("window") Window window);

  boolean hasUnread(@Param("owner") long owner, @Param("admin") long admin, @Param("window") Window window);

  long unreadCount(@Param("owner") long owner, @Param("admin") long admin);

  List<String> unreadIds(@Param("owner") long owner, @Param("admin") long admin, @Param("window") Window window);

  long total(@Param("owner") long owner);

  List<Item> list(@Param("owner") long owner, @Param("admin") long admin,
                  @Param("offset") long offset, @Param("pageSize") int pageSize);

  boolean exists(@Param("owner") long owner, @Param("id") long id);

  int markRead(@Param("owner") long owner, @Param("admin") long admin, @Param("id") long id);

  int markAllRead(@Param("owner") long owner, @Param("admin") long admin, @Param("ids") List<Long> ids,
                  @Param("window") Window window);
}
