package com.aiquestion.repository;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TrainingExamTransferRepository {
    Map<String, Object> exam(@Param("task") long task, @Param("owner") long owner);
    List<Map<String, Object>> attempts(@Param("task") long task, @Param("source") long source);
    List<Long> targetEmployees(@Param("target") long target);
    List<Long> historicalEmployees(@Param("task") long task, @Param("owner") long owner);
    List<Map<String, Object>> sessions(@Param("source") long source, @Param("target") long target, @Param("task") long task);
    List<Map<String, Object>> callbacks(@Param("owner") long owner, @Param("source") long source,
                                       @Param("target") long target, @Param("task") long task, @Param("lock") boolean lock);
    List<Long> paperConflicts(@Param("owner") long owner, @Param("source") long source, @Param("target") long target,
                              @Param("task") long task, @Param("paper") long paper);
    int detach(@Param("owner") long owner, @Param("source") long source, @Param("task") long task);
    int attach(@Param("owner") long owner, @Param("target") long target, @Param("task") long task, @Param("copied") Long copied);
    int schedule(@Param("owner") long owner, @Param("task") long task, @Param("start") long start, @Param("end") long end, @Param("status") String status);
    int keepSourceSessions(@Param("source") long source, @Param("task") long task);
    int linkTargetSessions(@Param("target") long target, @Param("task") long task);
    int addHistoricalAudience(@Param("owner") long owner, @Param("source") long source, @Param("target") long target, @Param("task") long task);
    int syncUserScope(@Param("target") long target);
    int bindLegacyAudience(@Param("owner") long owner, @Param("target") long target, @Param("paper") long paper);
    Map<String, Object> lockOperation(@Param("owner") long owner, @Param("id") String id);
    List<String> history(@Param("owner") long owner);
}
