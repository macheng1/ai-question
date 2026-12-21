package com.aiquestion.repository;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface NotificationRepository {
  record Item(String id, String batchCode, @JsonFormat(shape = JsonFormat.Shape.STRING) Instant pushedAt,
              int total, int created, int updated, int unchanged, int failed, String status, boolean read) {}

  long unreadCount(@Param("owner") long owner, @Param("admin") long admin);

  List<String> unreadIds(@Param("owner") long owner, @Param("admin") long admin);

  long total(@Param("owner") long owner);

  List<Item> list(@Param("owner") long owner, @Param("admin") long admin,
                  @Param("offset") long offset, @Param("pageSize") int pageSize);

  boolean exists(@Param("owner") long owner, @Param("id") long id);

  int markRead(@Param("owner") long owner, @Param("admin") long admin, @Param("id") long id);

  int markAllRead(@Param("owner") long owner, @Param("admin") long admin, @Param("ids") List<Long> ids);
}
