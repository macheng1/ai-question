package com.aiquestion.repository;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface DashboardExamHistoryRepository {
  record Attempt(long trainingId, String trainingName, String examName, long attemptId, int attemptNo,
                 boolean latest, @JsonFormat(shape = JsonFormat.Shape.STRING) Instant startedAt,
                 @JsonFormat(shape = JsonFormat.Shape.STRING) Instant submittedAt,
                 BigDecimal score, BigDecimal totalScore, BigDecimal passScore, String examStatus,
                 boolean resultVisible) {}

  long count(@Param("owner") long owner, @Param("filters") Map<String, Object> filters);

  List<Attempt> list(@Param("owner") long owner, @Param("filters") Map<String, Object> filters,
                     @Param("offset") int offset, @Param("pageSize") int pageSize);
}
