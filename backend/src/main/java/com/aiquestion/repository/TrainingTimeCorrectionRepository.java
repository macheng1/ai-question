package com.aiquestion.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface TrainingTimeCorrectionRepository {
    Map<String, Object> schedule(@Param("id") long id, @Param("owner") long owner);
    List<Map<String, Object>> linkedTrainings(@Param("exam") long exam);
    boolean hasHistory(@Param("id") long id, @Param("exam") Long exam, @Param("allExam") boolean allExam);
    List<Long> openAttemptStarts(@Param("exam") long exam);
    int updateTraining(@Param("id") long id, @Param("owner") long owner,
                       @Param("start") LocalDateTime start, @Param("end") LocalDateTime end);
    int updateExam(@Param("id") long id, @Param("owner") long owner, @Param("startMillis") long startMillis,
                   @Param("endMillis") long endMillis, @Param("status") String status);
}
