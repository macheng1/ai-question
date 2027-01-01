package com.aiquestion.repository;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface EmployeeRestoreRepository {
  List<Map<String,Object>> batches(@Param("owner") long owner, @Param("offset") long offset);
  List<Long> restored(@Param("operation") String operation);
  List<String> archivedTables(@Param("operation") String operation);
  String archive(@Param("operation") String operation, @Param("table") String table, @Param("batch") int batch);
  List<Map<String,Object>> columns(@Param("table") String table);
  int department(@Param("owner") long owner, @Param("id") long id);
  Long userScopedTraining(@Param("owner") long owner, @Param("id") long id);
  Long userScopedExam(@Param("owner") long owner, @Param("id") long id);
  int insertRow(@Param("table") String table, @Param("row") Map<String,Object> row);
  int restoreCredit(@Param("owner") long owner, @Param("row") Map<String,Object> row);
  int receipt(@Param("operation") String operation, @Param("employee") long employee);
}
