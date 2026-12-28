package com.aiquestion.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.aiquestion.common.GlobalExceptionHandler;
import com.aiquestion.integration.TrainingReminderMailer;
import com.aiquestion.repository.DashboardExamHistoryRepository;
import com.aiquestion.repository.DashboardRepository;
import com.aiquestion.service.DashboardExamHistoryService;
import com.aiquestion.service.DashboardService;
import com.aiquestion.service.RosterMailService;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 从 HTTP 参数到查询条件，预计入职日期和成功推送时间不能相互替代。 */
class DashboardEffectiveDateHttpTest {
  private static final String BASE = "/management/dashboard";
  private static final LocalDate FROM = LocalDate.of(2026, 12, 18);
  private static final LocalDate TO = FROM.plusDays(2);
  private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
  private final DashboardRepository repo = mock(DashboardRepository.class);
  private final DashboardExamHistoryRepository attempts = mock(DashboardExamHistoryRepository.class);
  private final TrainingReminderMailer mailer = mock(TrainingReminderMailer.class);
  private final DashboardService dashboard = new DashboardService(repo);
  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
          new DashboardController(dashboard),
          new DashboardExamHistoryController(new DashboardExamHistoryService(attempts)),
          new OverdueRosterController(new RosterMailService(dashboard, mailer)))
      .setControllerAdvice(new GlobalExceptionHandler())
      .defaultRequest(get("/").requestAttr("managementUserId", 4L)).build();

  private static MockHttpServletRequestBuilder dated(MockHttpServletRequestBuilder request) {
    return request.param("effectiveStart", FROM.toString()).param("effectiveEnd", TO.toString());
  }

  private static boolean matchesRange(Map<String, Object> filters) {
    return FROM.equals(filters.get("effectiveStart")) && TO.equals(filters.get("effectiveEnd"))
        && !filters.containsKey("inviteStart") && !filters.containsKey("inviteEnd");
  }

  private void verifyScope() {
    verify(repo).trainings(eq(4L), argThat(DashboardEffectiveDateHttpTest::matchesRange));
    verify(repo).rows(eq(4L), argThat(DashboardEffectiveDateHttpTest::matchesRange));
    clearInvocations(repo);
  }

  @Test void overviewDrilldownsAndSelectAllUseTheSameInclusiveDateRange() throws Exception {
    for (String tab : List.of("trainings", "people", "pendingPeople", "learners", "learnerHours",
        "incomplete", "failedExams", "exams", "logs")) {
      mvc.perform(dated(get(BASE).param("tab", tab))).andExpect(status().isOk());
      verifyScope();
    }
    for (String tab : List.of("trainings", "people", "pendingPeople")) {
      mvc.perform(dated(get(BASE + "/summary/keys").param("tab", tab))).andExpect(status().isOk());
      verifyScope();
    }
    for (String scope : List.of("incomplete", "failedExams", "overdue")) {
      mvc.perform(dated(get(BASE + "/" + scope + "/keys"))).andExpect(status().isOk());
      verifyScope();
    }
  }

  @Test void historyAppliesTheRangeToBothCountAndPage() throws Exception {
    when(attempts.count(eq(4L), anyMap())).thenReturn(1L);
    mvc.perform(dated(get(BASE + "/exam-history").param("employeeId", "7")))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1));
    verify(attempts).count(eq(4L), argThat(f -> matchesRange(f) && Long.valueOf(7).equals(f.get("employeeId"))));
    verify(attempts).list(eq(4L), argThat(DashboardEffectiveDateHttpTest::matchesRange), eq(0), eq(10));
  }

  @Test void worksheetsAndReportRetainTheAppliedRange() throws Exception {
    for (String scope : List.of("logs", "incomplete", "failedExams")) {
      mvc.perform(dated(get(BASE + "/" + scope + "/export")))
          .andExpect(status().isOk()).andExpect(content().contentType(XLSX));
      verifyScope();
    }
    for (String tab : List.of("trainings", "people", "pendingPeople", "learners")) {
      mvc.perform(dated(post(BASE + "/summary/export").param("tab", tab).contentType(MediaType.APPLICATION_JSON)))
          .andExpect(status().isOk()).andExpect(content().contentType(XLSX));
      verifyScope();
    }
    byte[] bytes = mvc.perform(dated(get(BASE + "/report/export")))
        .andExpect(status().isOk()).andExpect(content().contentType(MediaType.APPLICATION_PDF))
        .andReturn().getResponse().getContentAsByteArray();
    verifyScope();
    try (var pdf = Loader.loadPDF(bytes)) {
      String text = new PDFTextStripper().getText(pdf).replaceAll("\\s", "");
      assertTrue(text.contains("预计入职"));
      assertTrue(text.contains(FROM.toString()) && text.contains(TO.toString()));
      assertFalse(text.contains("邀请学员培训时间"));
    }
  }

  @Test void notificationsAndForwardedAttachmentsRecheckDatesFromTheSelectionBody() throws Exception {
    when(repo.rows(eq(4L), anyMap())).thenReturn(List.of(Map.of("trainingId", 9L,
        "trainingName", "入职培训", "employeeId", 7L, "name", "学员", "departmentName", "研发部")));
    when(repo.learnerEmails(4L, Set.of(7L))).thenReturn(List.of(Map.of("id", 7L, "email", "learner@example.org")));
    String selection = """
        {"effectiveStart":"%s","effectiveEnd":"%s","records":["9-7"],
         "pendingLearnerStatus":"NOT_STARTED","recipients":["admin@example.org"]}
        """.formatted(FROM, TO);
    for (String action : List.of("notify", "email")) {
      mvc.perform(post(BASE + "/incomplete/" + action).contentType(MediaType.APPLICATION_JSON).content(selection))
          .andExpect(status().isOk());
      verifyScope();
    }
    verify(mailer).sendLearnerIncomplete(eq("learner@example.org"), anyList());
    verify(mailer).sendIncompleteRoster(eq(List.of("admin@example.org")), any(byte[].class), eq(1));
    verifyNoMoreInteractions(mailer);
  }

  @Test void noDateDoesNotFilterAndLegacyPushTimeStillUsesAnExclusiveNextDay() throws Exception {
    mvc.perform(get(BASE)).andExpect(status().isOk());
    verify(repo).rows(eq(4L), argThat(f -> !f.containsKey("effectiveStart") && !f.containsKey("effectiveEnd")
        && !f.containsKey("inviteStart") && !f.containsKey("inviteEnd")));
    clearInvocations(repo);
    mvc.perform(get(BASE).param("inviteStart", FROM.toString()).param("inviteEnd", FROM.toString()))
        .andExpect(status().isOk());
    verify(repo).rows(eq(4L), argThat(f -> FROM.atStartOfDay().equals(f.get("inviteStart"))
        && FROM.plusDays(1).atStartOfDay().equals(f.get("inviteEnd"))
        && !f.containsKey("effectiveStart") && !f.containsKey("effectiveEnd")));
  }

  @Test void reversedDatesAreRejectedBeforeQueryingOrSending() throws Exception {
    for (String suffix : List.of("", "/exam-history", "/logs/export", "/incomplete/keys")) {
      mvc.perform(get(BASE + suffix).param("employeeId", "7")
              .param("effectiveStart", TO.toString()).param("effectiveEnd", FROM.toString()))
          .andExpect(status().isBadRequest());
    }
    mvc.perform(post(BASE + "/incomplete/notify").contentType(MediaType.APPLICATION_JSON)
        .content("""
            {"effectiveStart":"%s","effectiveEnd":"%s","records":["9-7"]}
            """.formatted(TO, FROM))).andExpect(status().isBadRequest());
    verifyNoInteractions(repo, attempts, mailer);
  }
}
