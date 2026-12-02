package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;
import com.aiquestion.common.BusinessException;
import java.util.List;
import org.junit.jupiter.api.Test;

class MaintenanceRequestTest {
  @Test void scopeMustBeExplicitAndCannotSilentlyBecomeEnterpriseReset() {
    assertThrows(BusinessException.class, () -> new MaintenanceService.Selection(null, null, null).validated());
    assertThrows(BusinessException.class, () -> new MaintenanceService.Selection("TRAININGS", List.of(), null).validated());
    assertThrows(BusinessException.class, () -> new MaintenanceService.Selection("DEPARTMENT", null, null).validated());
    assertThrows(BusinessException.class, () -> new MaintenanceService.Selection("ENTERPRISE", List.of(1L), null).validated());
  }
  @Test void unknownFiltersCannotBeSilentlyIgnored() {
    var json = new com.fasterxml.jackson.databind.ObjectMapper()
        .disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    assertThrows(com.fasterxml.jackson.core.JsonProcessingException.class,
        () -> json.readValue("{\"kind\":\"ENTERPRISE\",\"employeeId\":3}", MaintenanceService.Selection.class));
  }
  @Test void parameterizedEmployeesAreExplicitAndModeIsValidated() {
    assertThrows(BusinessException.class, () -> new MaintenanceService.Selection("EMPLOYEES", List.of(), null, List.of(), "RECORDS_ONLY").validated());
    assertThrows(BusinessException.class, () -> new MaintenanceService.Selection("EMPLOYEES", List.of(), null, List.of(2L), "UNKNOWN").validated());
    assertThrows(BusinessException.class, () -> new MaintenanceService.Selection("ENTERPRISE", List.of(), null, List.of(2L), null).validated());
    var selection = new MaintenanceService.Selection("EMPLOYEES", List.of(), 3L, List.of(2L, 2L), "RECORDS_ONLY").validated();
    assertEquals(List.of(2L), selection.employeeIds());
    assertEquals("RECORDS_ONLY", selection.employeeMode());
  }
  @Test void idsArePositiveDistinctAndBounded() {
    assertThrows(BusinessException.class, () -> new MaintenanceService.Selection("TRAININGS", List.of(-1L), null).validated());
    assertEquals(List.of(2L, 3L), new MaintenanceService.Selection("TRAININGS", List.of(3L, 2L, 3L), null).validated().trainingIds());
    assertEquals("ENTERPRISE", new MaintenanceService.Selection("ENTERPRISE", List.of(), null).validated().kind());
  }
}
