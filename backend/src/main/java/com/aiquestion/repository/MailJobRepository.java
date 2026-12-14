package com.aiquestion.repository;

import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface MailJobRepository {
  int enqueue(@Param("owner") long owner, @Param("id") String id, @Param("trace") String trace,
              @Param("origin") String origin, @Param("payload") String payload, @Param("key") String key, @Param("now") long now);
  Map<String,Object> status(@Param("owner") long owner, @Param("id") String id);
  Map<String,Object> next();
  int claim(@Param("owner") long owner, @Param("id") String id, @Param("now") long now);
  int heartbeat(@Param("owner") long owner, @Param("id") String id, @Param("now") long now);
  int finish(@Param("owner") long owner, @Param("id") String id, @Param("state") String state,
             @Param("outcome") String outcome, @Param("now") long now);
  int interruptStale(@Param("now") long now, @Param("cutoff") long cutoff);
  int purge(@Param("cutoff") long cutoff);
}
