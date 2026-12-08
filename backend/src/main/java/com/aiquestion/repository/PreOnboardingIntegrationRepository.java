package com.aiquestion.repository;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface PreOnboardingIntegrationRepository {
  List<Map<String, Object>> findEnterpriseConfig(@Param("enterpriseId") long enterpriseId);
  List<Map<String, Object>> findBatchByCode(@Param("enterpriseId") long enterpriseId, @Param("batchCode") String batchCode);
  List<Integer> nextMonthlySequence(@Param("enterpriseId") long enterpriseId, @Param("prefix") String prefix);
  int insertBatch(@Param("enterpriseId") long enterpriseId, @Param("sourceSystem") String sourceSystem, @Param("batchCode") String batchCode, @Param("total") int total, @Param("generated") GeneratedId generated);
  int updateBatchCounts(@Param("batchId") long batchId, @Param("created") int created, @Param("updated") int updated, @Param("unchanged") int unchanged, @Param("failed") int failed);
  int completeBatch(@Param("batchId") long batchId, @Param("status") String status);
  List<Map<String, Object>> findExternalIdentity(@Param("enterpriseId") long enterpriseId, @Param("sourceSystem") String sourceSystem, @Param("externalUserId") String externalUserId);
  List<Map<String, Object>> findEmployeeByPhone(@Param("ownerId") long ownerId, @Param("phone") String phone);
  int insertExternalIdentity(@Param("enterpriseId") long enterpriseId, @Param("sourceSystem") String sourceSystem, @Param("externalUserId") String externalUserId, @Param("employeeId") long employeeId);
  int insertBatchItem(@Param("batchId") long batchId, @Param("employeeId") Long employeeId, @Param("externalUserId") String externalUserId, @Param("name") String name, @Param("phone") String phone, @Param("effectiveDate") java.time.LocalDate effectiveDate, @Param("result") String result, @Param("errorCode") String errorCode, @Param("errorMessage") String errorMessage);
  int insertEmployee(@Param("enterpriseId") long enterpriseId, @Param("departmentId") long departmentId, @Param("name") String name, @Param("phone") String phone, @Param("email") String email, @Param("employeeNo") String employeeNo, @Param("status") String status, @Param("dataSource") String dataSource, @Param("generated") GeneratedId generated);
  int updateEmployee(@Param("employeeId") long employeeId, @Param("name") String name, @Param("phone") String phone, @Param("email") String email, @Param("status") String status, @Param("departmentId") long departmentId);
  int insertCallbackTask(@Param("enterpriseId") long enterpriseId, @Param("employeeId") long employeeId, @Param("batchCode") String batchCode, @Param("requestId") String requestId, @Param("result") String result, @Param("payload") String payload);
  int updateCallbackTask(@Param("employeeId") long employeeId, @Param("requestId") String requestId, @Param("result") String result, @Param("payload") String payload);
  List<Map<String, Object>> findPendingCallbacks(@Param("limit") int limit);
  int claimCallback(@Param("id") long id, @Param("requestId") String requestId, @Param("claimToken") String claimToken);
  int markCallbackSent(@Param("id") long id, @Param("requestId") String requestId, @Param("claimToken") String claimToken);
  int markCallbackRetry(@Param("id") long id, @Param("requestId") String requestId, @Param("claimToken") String claimToken, @Param("retryCount") int retryCount, @Param("httpStatus") Integer httpStatus, @Param("error") String error);
  List<Map<String, Object>> findFailedCallbacksForNotification();
  long countFailedCallbacks(@Param("enterpriseId") long enterpriseId, @Param("keyword") String keyword);
  List<Map<String, Object>> findFailedCallbacks(@Param("enterpriseId") long enterpriseId,
      @Param("keyword") String keyword, @Param("offset") int offset, @Param("limit") int limit);
  int markFailureNotified(@Param("id") long id);
  int clearFailureNotification(@Param("id") long id);
  int resetCallbackForRetry(@Param("enterpriseId") long enterpriseId, @Param("id") long id);
}
