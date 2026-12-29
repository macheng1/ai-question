package com.aiquestion.controller;

import com.aiquestion.service.DashboardFilters;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.aiquestion.common.BusinessException;
import com.aiquestion.integration.TrainingReminderMailer;
import com.aiquestion.service.DashboardService;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class DashboardRosterTest {
  private final DashboardService dashboard = mock(DashboardService.class);
  private final TrainingReminderMailer mailer = mock(TrainingReminderMailer.class);
  private final OverdueRosterController controller = new OverdueRosterController(new com.aiquestion.service.RosterMailService(dashboard, mailer));
  private final org.springframework.test.web.servlet.MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
      .defaultRequest(get("/").requestAttr("managementUserId", 4L)).build();

  private Map<String,Object> row(long t, long e) {
    return Map.of("trainingId", t, "employeeId", e, "name", "学员"+e, "trainingName", "培训"+t);
  }

  @Test void notificationsUseFilteredRosterAndGroupByEmployee() throws Exception {
    var rows = List.of(row(1,7),row(2,7),row(1,8),row(1,9));
    when(dashboard.exportRoster(4, DashboardFilters.of(null, null, null, null, null, 5L, null, null), "ALL")).thenReturn(rows);
    when(dashboard.learnerEmails(4,Set.of(7L,8L,9L))).thenReturn(Map.of(7L,"a@example.com",9L,"b@example.com"));
    when(mailer.sendLearnerIncomplete(eq("b@example.com"), anyList())).thenReturn(new TrainingReminderMailer.Failure("b@example.com","拒收",false));
    mvc.perform(get("/management/dashboard/incomplete/keys").param("departmentId","5"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(4));
    mvc.perform(post("/management/dashboard/incomplete/notify").contentType(MediaType.APPLICATION_JSON)
        .content("""
            {"departmentId":5,"records":["1-7","2-7","1-8","1-9"]}
            """)).andExpect(status().isOk()).andExpect(jsonPath("$.data.sent").value(1))
        .andExpect(jsonPath("$.data.failed").value(1)).andExpect(jsonPath("$.data.missingEmail").value(1))
        .andExpect(jsonPath("$.data.unsentKeys",org.hamcrest.Matchers.containsInAnyOrder("1-8","1-9")));
    verify(mailer).sendLearnerIncomplete("a@example.com",rows.subList(0,2));
    verify(mailer,never()).sendLearnerOverdue(anyString(),anyList());
  }

  private Map<String,Object> exam(long training, long employee, boolean visible) {
    var item = new HashMap<>(row(training, employee));
    item.put("resultVisible", visible);
    item.put("attemptCount", 2);
    item.put("maxAttempts", 2);
    item.put("score", 48);
    item.put("passed", false);
    item.put("examStatus", "FAILED");
    item.put("attemptId", training);
    return item;
  }

  @Test void failedExamsRespectFiltersAndSendOneMessagePerLearner() throws Exception {
    var rows = List.of(exam(1,7,true),exam(2,7,true),exam(1,8,true));
    var from = java.time.LocalDate.of(2026,12,1);
    when(dashboard.exportFailedExams(4, DashboardFilters.of(null, null, from, null, null, 5L, null, null))).thenReturn(rows);
    when(dashboard.learnerEmails(4,Set.of(7L,8L))).thenReturn(Map.of(7L,"a@example.com"));
    mvc.perform(get("/management/dashboard/failedExams/keys").param("departmentId","5").param("inviteStart","2026-12-01"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data", org.hamcrest.Matchers.contains("1-7","2-7","1-8")));
    mvc.perform(post("/management/dashboard/failedExams/notify").contentType(MediaType.APPLICATION_JSON)
        .content("""
            {"departmentId":5,"inviteStart":"2026-12-01","records":["1-7","2-7","1-8","2-7"]}
            """)).andExpect(status().isOk()).andExpect(jsonPath("$.data.sent").value(1))
        .andExpect(jsonPath("$.data.missingEmail").value(1))
        .andExpect(jsonPath("$.data.unsentKeys",org.hamcrest.Matchers.contains("1-8")));
    verify(mailer).sendLearnerFailedExams("a@example.com",rows.subList(0,2));
    verifyNoMoreInteractions(mailer);
  }

  @Test void notificationChecksVisibilityPerExamBeforeGroupingAndRetrying() throws Exception {
    var rows = List.of(exam(1,7,true),exam(2,7,false),exam(1,8,false),exam(2,9,true),exam(1,9,false));
    when(dashboard.exportFailedExams(4, DashboardFilters.of(null, null, null, null, null, null, null, null))).thenReturn(rows);
    when(dashboard.learnerEmails(4,Set.of(7L,9L))).thenReturn(Map.of(7L,"a@example.com"));
    mvc.perform(post("/management/dashboard/failedExams/notify").contentType(MediaType.APPLICATION_JSON)
        .content("""
            {"records":["1-7","2-7","1-8","2-9","1-9"]}
            """)).andExpect(status().isOk()).andExpect(jsonPath("$.data.sent").value(1))
        .andExpect(jsonPath("$.data.skippedUnpublished").value(3))
        .andExpect(jsonPath("$.data.missingEmail").value(1))
        .andExpect(jsonPath("$.data.unsentKeys",org.hamcrest.Matchers.contains("2-9")));
    verify(mailer).sendLearnerFailedExams("a@example.com", List.of(rows.get(0)));
    verifyNoMoreInteractions(mailer);
  }

  @Test void unpublishedAndMissingVisibilityStayInAdminListButDoNotSend() throws Exception {
    var rows = List.of(exam(1,7,false),row(2,7));
    when(dashboard.exportFailedExams(4, DashboardFilters.of(null, null, null, null, null, null, null, null))).thenReturn(rows);
    mvc.perform(get("/management/dashboard/failedExams/keys"))
        .andExpect(jsonPath("$.data", org.hamcrest.Matchers.contains("1-7","2-7")));
    mvc.perform(post("/management/dashboard/failedExams/notify").contentType(MediaType.APPLICATION_JSON)
        .content("""
            {"records":["1-7","2-7"]}
            """)).andExpect(status().isOk()).andExpect(jsonPath("$.data.sent").value(0))
        .andExpect(jsonPath("$.data.skippedUnpublished").value(2))
        .andExpect(jsonPath("$.data.unsentKeys").isEmpty())
        .andExpect(jsonPath("$.data.failures").isEmpty());
    verify(dashboard,never()).learnerEmails(anyLong(),anySet());
    verifyNoInteractions(mailer);
  }

  @Test void failedExamsRejectStaleNotificationsAndForwardOnlySelectedRows() throws Exception {
    when(dashboard.exportFailedExams(4, DashboardFilters.of(null, null, null, null, null, null, null, null)))
        .thenReturn(List.of(row(1,7),row(2,8)));
    for (String action : List.of("notify", "email")) {
      var ex = assertThrows(jakarta.servlet.ServletException.class, () -> mvc.perform(
          post("/management/dashboard/failedExams/" + action).contentType(MediaType.APPLICATION_JSON)
              .content("""
                  {"records":["1-7","2-7"],"recipients":["a@example.com"]}
                  """)));
      assertInstanceOf(BusinessException.class, ex.getCause());
    }
    verifyNoInteractions(mailer);
    mvc.perform(post("/management/dashboard/failedExams/email").contentType(MediaType.APPLICATION_JSON)
        .content("""
            {"records":["2-8"],"recipients":["a@example.com"]}
            """)).andExpect(status().isOk());
    var file = org.mockito.ArgumentCaptor.forClass(byte[].class);
    verify(mailer).sendFailedExamsRoster(eq(List.of("a@example.com")),file.capture(),eq(1));
    try (var book = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(file.getValue()))) {
      assertEquals(1,book.getSheetAt(0).getLastRowNum());
      assertEquals("学员8",book.getSheetAt(0).getRow(1).getCell(0).getStringCellValue());
    }
  }

  @Test void failedExamForwardCountsPeopleAndOnlyIncludesTheSelectedTrainings() throws Exception {
    when(dashboard.exportFailedExams(4, DashboardFilters.of(null, null, null, null, null, null, null, null)))
        .thenReturn(List.of(exam(1,7,true), exam(2,7,true), exam(3,7,true), exam(4,8,true)));
    mvc.perform(post("/management/dashboard/failedExams/email").contentType(MediaType.APPLICATION_JSON)
        .content("""
            {"records":["1-7","2-7","2-7"],"recipients":["a@example.com"]}
            """)).andExpect(status().isOk());
    var file = org.mockito.ArgumentCaptor.forClass(byte[].class);
    verify(mailer).sendFailedExamsRoster(eq(List.of("a@example.com")),file.capture(),eq(1));
    try (var book = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(file.getValue()))) {
      var summary = book.getSheetAt(0);
      assertEquals(1, summary.getLastRowNum());
      assertEquals("学员7", summary.getRow(1).getCell(0).getStringCellValue());
      assertEquals("培训2", summary.getRow(1).getCell(2).getStringCellValue());
      assertEquals(2, summary.getRow(1).getCell(9).getNumericCellValue());
      var details = book.getSheet("未通过培训明细");
      assertEquals(2, details.getLastRowNum());
      assertEquals(Set.of("培训1", "培训2"), Set.of(details.getRow(1).getCell(2).getStringCellValue(),
          details.getRow(2).getCell(2).getStringCellValue()));
    }
  }

  @Test void overdueLearnerMailMasksUnpublishedResultsWithoutChangingAdminReasons() throws Exception {
    var hidden = exam(1,7,false);
    var visible = exam(2,7,true);
    var reasons = List.of("培训逾期未完成", "考试逾期未通过");
    hidden.put("overdueReasons", reasons);
    visible.put("overdueReasons", reasons);
    when(dashboard.overdueRows(4, DashboardFilters.of(null, null, null, null, null, null, null, null))).thenReturn(List.of(hidden,visible));
    when(dashboard.learnerEmails(4,Set.of(7L))).thenReturn(Map.of(7L,"a@example.com"));
    mvc.perform(post("/management/dashboard/overdue/notify").contentType(MediaType.APPLICATION_JSON)
        .content("""
            {"records":["1-7","2-7"]}
            """)).andExpect(status().isOk()).andExpect(jsonPath("$.data.sent").value(1));
    verify(mailer).sendLearnerOverdue(eq("a@example.com"), argThat(rows ->
        List.of("培训逾期未完成", "考试已截止").equals(rows.get(0).get("overdueReasons"))
            && reasons.equals(rows.get(1).get("overdueReasons"))));
    assertEquals(reasons, hidden.get("overdueReasons"));
  }

  @Test void timeoutIsNotSelectedForRetry() throws Exception {
    when(dashboard.exportRoster(4, DashboardFilters.of(null, null, null, null, null, null, null, null), "ALL")).thenReturn(List.of(row(1,7)));
    when(dashboard.learnerEmails(4,Set.of(7L))).thenReturn(Map.of(7L,"a@example.com"));
    when(mailer.sendLearnerIncomplete(anyString(),anyList())).thenReturn(new TrainingReminderMailer.Failure("a@example.com","待确认",true));
    mvc.perform(post("/management/dashboard/incomplete/notify").contentType(MediaType.APPLICATION_JSON)
        .content("{\"records\":[\"1-7\"]}")).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.unknown").value(1)).andExpect(jsonPath("$.data.failed").value(0))
        .andExpect(jsonPath("$.data.sent").value(0)).andExpect(jsonPath("$.data.unsentKeys").isEmpty());
  }

  @Test void staleSelectionCannotSend() {
    var ex = assertThrows(jakarta.servlet.ServletException.class, () -> mvc.perform(
        post("/management/dashboard/incomplete/notify").contentType(MediaType.APPLICATION_JSON)
            .content("{\"records\":[\"1-7\"]}")));
    assertInstanceOf(BusinessException.class,ex.getCause());
    verifyNoInteractions(mailer);
  }

  @Test void forwardsOnlySelectedRecordsAndPreservesOverdueRoute() throws Exception {
    var selected = new HashMap<>(row(2,7));
    selected.put("effectiveDate","2027-01-05");
    selected.put("pushedAt","2026-12-01T00:00:00Z");
    when(dashboard.exportRoster(4, DashboardFilters.of(null, null, null, null, null, null, null, null), "ALL")).thenReturn(List.of(row(1,7),selected));
    mvc.perform(post("/management/dashboard/incomplete/email").contentType(MediaType.APPLICATION_JSON)
        .content("""
            {"records":["2-7"],"recipients":["a@example.com"]}
            """)).andExpect(status().isOk());
    var file = org.mockito.ArgumentCaptor.forClass(byte[].class);
    verify(mailer).sendIncompleteRoster(eq(List.of("a@example.com")),file.capture(),eq(1));
    try (var book = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(file.getValue()))) {
      assertEquals(1,book.getSheetAt(0).getLastRowNum());
      assertEquals("培训2",book.getSheetAt(0).getRow(1).getCell(3).getStringCellValue());
      assertEquals("预计入职时间",book.getSheetAt(0).getRow(0).getCell(10).getStringCellValue());
      assertEquals("2027-01-05",book.getSheetAt(0).getRow(1).getCell(10).getStringCellValue());
    }
    when(dashboard.overdueRows(4, DashboardFilters.of(null, null, null, null, null, null, null, null))).thenReturn(List.of(row(3,7)));
    when(dashboard.learnerEmails(4,Set.of(7L))).thenReturn(Map.of(7L,"a@example.com"));
    mvc.perform(post("/management/dashboard/overdue/notify").contentType(MediaType.APPLICATION_JSON)
        .content("{\"records\":[\"3-7\"]}")).andExpect(status().isOk());
    verify(mailer).sendLearnerOverdue("a@example.com",List.of(row(3,7)));
  }
}
