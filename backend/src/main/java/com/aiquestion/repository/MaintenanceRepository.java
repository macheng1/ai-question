package com.aiquestion.repository;

import com.aiquestion.service.MaintenanceService.Scope;
import com.aiquestion.service.MaintenanceTable;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface MaintenanceRepository {
  Map<String,Object> account(@Param("owner") long owner);
  List<Map<String,Object>> trainings(@Param("owner") long owner);
  List<Map<String,Object>> departments(@Param("owner") long owner);
  List<Map<String,Object>> employees(@Param("owner") long owner);
  List<Map<String,Object>> afterPass(@Param("owner") long owner, @Param("afterId") long afterId, @Param("ids") List<Long> ids);
  Long lockOwnedExam(@Param("owner") long owner, @Param("task") long task);
  int refreshAttemptCounts(@Param("ids") List<Long> ids);
  List<Long> examIds(@Param("owner") long owner);
  Long examOwner(@Param("exam") long exam);
  int examReferencedElsewhere(@Param("exam") long exam, @Param("ids") List<Long> ids);
  int legacyCount(@Param("owner") long owner, @Param("phones") List<String> phones);
  int externalReferences(@Param("owner") long owner);
  List<Map<String,Object>> rows(@Param("table") MaintenanceTable table, @Param("s") Scope scope);
  int deleteRows(@Param("table") MaintenanceTable table, @Param("rows") List<Map<String,Object>> rows);
  int updateBinding(@Param("owner") long owner, @Param("employee") long employee, @Param("paper") long paper,
      @Param("trainingIds") String ids, @Param("conflict") boolean conflict);
  int archiveEmployeeRows(@Param("id") String id, @Param("tableName") String tableName,
      @Param("batch") int batch, @Param("rowsJson") String rowsJson);
  int insertOperation(@Param("id") String id, @Param("owner") long owner, @Param("selection") String selection,
      @Param("hash") String hash, @Param("preview") String preview, @Param("expires") long expires);
  Map<String,Object> operation(@Param("owner") long owner, @Param("id") String id);
  List<Map<String,Object>> history(@Param("owner") long owner);
  int completeOperation(@Param("owner") long owner, @Param("id") String id);
}
