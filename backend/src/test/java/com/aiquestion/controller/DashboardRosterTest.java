package com.aiquestion.controller;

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
    when(dashboard.exportRoster(4,null,null,null,null,null,5L,null,"ALL",null)).thenReturn(rows);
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

  @Test void timeoutIsNotSelectedForRetry() throws Exception {
    when(dashboard.exportRoster(4,null,null,null,null,null,null,null,"ALL",null)).thenReturn(List.of(row(1,7)));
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
    when(dashboard.exportRoster(4,null,null,null,null,null,null,null,"ALL",null)).thenReturn(List.of(row(1,7),row(2,7)));
    mvc.perform(post("/management/dashboard/incomplete/email").contentType(MediaType.APPLICATION_JSON)
        .content("""
            {"records":["2-7"],"recipients":["a@example.com"]}
            """)).andExpect(status().isOk());
    var file = org.mockito.ArgumentCaptor.forClass(byte[].class);
    verify(mailer).sendIncompleteRoster(eq(List.of("a@example.com")),file.capture(),eq(1));
    try (var book = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(file.getValue()))) {
      assertEquals(1,book.getSheetAt(0).getLastRowNum());
      assertEquals("培训2",book.getSheetAt(0).getRow(1).getCell(3).getStringCellValue());
    }
    when(dashboard.overdueRows(4,null,null,null,null,null,null,null,null)).thenReturn(List.of(row(3,7)));
    when(dashboard.learnerEmails(4,Set.of(7L))).thenReturn(Map.of(7L,"a@example.com"));
    mvc.perform(post("/management/dashboard/overdue/notify").contentType(MediaType.APPLICATION_JSON)
        .content("{\"records\":[\"3-7\"]}")).andExpect(status().isOk());
    verify(mailer).sendLearnerOverdue("a@example.com",List.of(row(3,7)));
  }
}
