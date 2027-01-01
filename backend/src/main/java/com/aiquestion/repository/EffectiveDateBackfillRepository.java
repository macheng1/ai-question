package com.aiquestion.repository;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface EffectiveDateBackfillRepository {
    record Employee(long id, String name, String phone, long departmentId, String departmentName, String currentDate) {}
    record Operation(String plan, int skipped, long expiresAt, boolean applied) {}
    record Change(long employeeId, String effectiveDate) {}

    List<Employee> matches(@Param("owner") long owner, @Param("phones") List<String> phones);
    List<Employee> lockEmployees(@Param("owner") long owner, @Param("ids") List<Long> ids);
    int insert(@Param("owner") long owner, @Param("id") String id, @Param("plan") String plan,
               @Param("skipped") int skipped, @Param("expires") long expires);
    Operation lockOperation(@Param("owner") long owner, @Param("id") String id);
    int updateDates(@Param("owner") long owner, @Param("changes") List<Change> changes);
    int complete(@Param("owner") long owner, @Param("id") String id);
}
