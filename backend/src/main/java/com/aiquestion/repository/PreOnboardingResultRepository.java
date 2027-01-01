package com.aiquestion.repository;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface PreOnboardingResultRepository {
  List<Long> findEmployeeOwner(@Param("employeeId") long employeeId);
  List<Map<String, Object>> findEmployee(@Param("employeeId") long employeeId);
  List<Map<String, Object>> findRequiredExams(@Param("employeeId") long employeeId);
  List<Map<String, Object>> findLatestAttempt(@Param("employeeId") long employeeId, @Param("taskId") long taskId);
  List<Map<String, Object>> findExpiredCandidates(@Param("afterEmployee") long afterEmployee, @Param("limit") int limit);
  int insertCallbackTask(@Param("enterpriseId") long enterpriseId, @Param("employeeId") long employeeId, @Param("batchCode") String batchCode, @Param("requestId") String requestId, @Param("result") String result, @Param("payload") String payload);
  List<Map<String, Object>> findCallbackTask(@Param("employeeId") long employeeId);
  int updateCallbackTask(@Param("employeeId") long employeeId, @Param("requestId") String requestId, @Param("result") String result, @Param("payload") String payload);
  int requeueCallbackTask(@Param("owner") long owner, @Param("employeeId") long employeeId,
      @Param("previousRequestId") String previousRequestId, @Param("batchCode") String batchCode,
      @Param("requestId") String requestId, @Param("result") String result, @Param("payload") String payload);
}
