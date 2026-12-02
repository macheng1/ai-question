package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;
import com.aiquestion.common.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MaintenanceFiltersTest {
  MaintenanceFilters filters(String json) throws Exception { return new ObjectMapper().readValue(json, MaintenanceFilters.class); }
  @Test void unknownNestedFilterIsRejected() {
    var mapper=new ObjectMapper().disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    assertThrows(com.fasterxml.jackson.core.JsonProcessingException.class,()->mapper.readValue("{\"trainingStatu\":\"ENDED\"}",MaintenanceFilters.class));
  }
  @Test void validatesScopeEnumsAndDateOrder() throws Exception {
    var badDate=filters("{\"createdFrom\":\"2026-03-02\",\"createdTo\":\"2026-03-01\"}");
    assertThrows(BusinessException.class,()->badDate.validated("TRAININGS"));
    var invalid=filters("{\"employeeStatus\":\"ANYTHING\"}");
    assertThrows(BusinessException.class,()->invalid.validated("EMPLOYEES"));
    var wrong=filters("{\"trainingName\":\"测试\"}");
    assertThrows(BusinessException.class,()->wrong.validated("EMPLOYEES"));
    assertThrows(BusinessException.class,()->wrong.validated("ENTERPRISE"));
  }
  @Test void datesIncludeEntireLastDayAndNullDatesDoNotMatch() throws Exception {
    var f=filters("{\"createdFrom\":\"2026-03-01\",\"createdTo\":\"2026-03-02\"}").validated("TRAININGS");
    assertTrue(f.matches(Map.of("created_at",LocalDateTime.parse("2026-03-02T23:59:59")),true,LocalDateTime.now()));
    assertFalse(f.matches(Map.of("created_at",LocalDateTime.parse("2026-03-03T00:00:00")),true,LocalDateTime.now()));
    assertFalse(f.matches(Map.of(),true,LocalDateTime.now()));
  }
  @Test void statusBoundariesFollowTrainingPageAndAllFiltersIntersect() throws Exception {
    var now=LocalDateTime.parse("2026-03-02T12:00:00");
    var f=filters("{\"trainingName\":\" 测试 \",\"trainingStatus\":\"ENDED\"}").validated("TRAININGS");
    assertTrue(f.matches(Map.of("name","测试培训","end_at",now),true,now));
    assertFalse(f.matches(Map.of("name","正式培训","end_at",now),true,now));
    assertFalse(f.matches(Map.of("name","测试培训","end_at",now.plusSeconds(1)),true,now));
    var unset=filters("{\"trainingStatus\":\"UNSET\"}").validated("TRAININGS");
    assertTrue(unset.matches(Map.of(),true,now));
  }
}
