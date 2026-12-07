package com.aiquestion.repository;

import java.util.*;
import java.math.BigDecimal;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** Persistence operations for TrainingLogService. SQL is defined in the matching mapper XML. */
@Mapper
public interface TrainingLogRepository {
  List<Long> countTrainingUnits(@Param("videoTrainingId") Long videoTrainingId, @Param("materialTrainingId") Long materialTrainingId);
  List<Map<String, Object>> findCandidateCompletion(@Param("trainingId") Long trainingId, @Param("employeeId") Long employeeId);
  List<Map<String, Object>> findLearningSessions(@Param("trainingId") Long trainingId);
  List<Map<String, Object>> findTrainingVideos(@Param("trainingId") Long trainingId);
  List<Map<String, Object>> findVideoProgressBySessions(@Param("trainingId") Long trainingId, @Param("sessionIds") List<Long> sessionIds);
  List<Map<String, Object>> findTrainingMaterialPages(@Param("trainingId") Long trainingId);
  List<Map<String, Object>> findMaterialProgressBySessions(@Param("trainingId") Long trainingId, @Param("sessionIds") List<Long> sessionIds);
  List<Map<String, Object>> findCandidateAttemptsByEmployees(@Param("taskId") Long taskId, @Param("employeeIds") List<Long> employeeIds);
  List<Map<String, Object>> findVideoLogs(@Param("trainingId") Long trainingId, @Param("sessionTrainingId") Long sessionTrainingId);
  List<Map<String, Object>> findMaterialLogs(@Param("trainingId") Long trainingId, @Param("sessionTrainingId") Long sessionTrainingId);
  List<Map<String, Object>> findCandidateAttempts(@Param("taskId") Long taskId, @Param("employeeId") Long employeeId);
}
