package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aiquestion.common.BusinessException;
import com.aiquestion.repository.DashboardRepository;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class DashboardServiceTest {
  @Test
  void pendingMailRechecksTheWholeLearnerStateBeforeNotifyAndForward() throws Exception {
    var repo = mock(DashboardRepository.class);
    var mailer = mock(com.aiquestion.integration.TrainingReminderMailer.class);
    var roster = new RosterMailService(new DashboardService(repo), mailer);
    var pending = row();
    pending.remove("sessionId");
    pending.put("completedUnits", 0L);
    pending.put("studiedSeconds", 0);
    var other = row();
    other.put("trainingId", 9L);
    var rows = new ArrayList<>(List.of(pending));
    when(repo.rows(eq(1L), any())).thenReturn(rows);
    var json = new com.fasterxml.jackson.databind.ObjectMapper();
    String selection = """
        {"records":["2-3"],"recipients":["qa@example.org"],"pendingLearnerStatus":"NOT_STARTED"}
        """;
    var waiting = json.readValue(selection, RosterMailService.Selection.class);
    var active = json.readValue(selection.replace("NOT_STARTED", "IN_PROGRESS"), RosterMailService.Selection.class);
    var legacy = json.readValue("{\"records\":[\"2-3\"]}", RosterMailService.Selection.class);
    assertEquals(List.of("2-3"), roster.keys("incomplete", 1, waiting));
    // 同一人另一场已完成，此场虽仍未开始，但学员整体变成进行中。
    rows.add(other);
    assertThrows(BusinessException.class, () -> roster.notifyLearners("incomplete", 1, waiting));
    assertThrows(BusinessException.class, () -> roster.email("incomplete", 1, waiting));
    verifyNoInteractions(mailer);
    assertEquals(List.of("2-3"), roster.keys("incomplete", 1, active));
    assertEquals(List.of("2-3"), roster.keys("incomplete", 1, legacy));
    assertThrows(BusinessException.class, () -> roster.keys("overdue", 1, waiting));
    assertThrows(BusinessException.class, () -> roster.keys("incomplete", 1,
        json.readValue(selection.replace("NOT_STARTED", "INVALID"), RosterMailService.Selection.class)));
    rows.clear();
    rows.add(row());
    assertThrows(BusinessException.class, () -> roster.notifyLearners("incomplete", 1, active));
    verifyNoInteractions(mailer);

    // 状态匹配时沿用原发送链路。同一人已完成的其他场次不进入收件内容。
    rows.add(pending);
    rows.get(0).put("trainingId", 9L);
    when(repo.learnerEmails(1L, Set.of(3L))).thenReturn(List.of(Map.of("id", 3L, "email", "learner@example.org")));
    assertEquals(1, roster.notifyLearners("incomplete", 1, active).sent());
    verify(mailer).sendLearnerIncomplete(eq("learner@example.org"),
        argThat(items -> items.size() == 1 && Long.valueOf(2L).equals(items.get(0).get("trainingId"))));
    roster.email("incomplete", 1, active);
    verify(mailer).sendIncompleteRoster(eq(active.recipients()), any(byte[].class), eq(1));
    verifyNoMoreInteractions(mailer);
  }

  @Test
  void invitationRangeIsIndependentAndSharedByDetailsAndExports() {
    var repo = mock(DashboardRepository.class);
    var service = new DashboardService(repo);
    var day = LocalDate.of(2026, 12, 10);
    service.load(1, null, null, day, day, null, null, null, "learners", "ALL", 1, 10, null);
    service.exportLogs(1, null, null, day, day, null, null, null, "ALL", null);
    service.exportRoster(1, null, null, day, day, null, null, null, "ALL", null);
    service.overdueRows(1, null, null, day, day, null, null, null, null);
    service.report(1, null, null, day, day, null, null, null, null);
    verify(repo, times(5)).rows(eq(1L), argThat(filters ->
        day.atStartOfDay().equals(filters.get("inviteStart"))
        && day.plusDays(1).atStartOfDay().equals(filters.get("inviteEnd"))
        && !filters.containsKey("start") && !filters.containsKey("end")));
    assertThrows(BusinessException.class, () -> service.load(1, null, null, day, day.minusDays(1),
        null, null, null, "learners", "ALL", 1, 10, null));
  }

  @Test
  void peopleAndTrainingDetailsPreserveEffectiveDateAndLegacyPushTime() {
    var repo = mock(DashboardRepository.class);
    var service = new DashboardService(repo);
    var push = Instant.parse("2026-12-10T15:59:59.999Z");
    var item = row();
    item.put("completedUnits", 0L);
    item.put("pushedAt", push.toEpochMilli());
    item.put("effectiveDate", "2027-01-05");
    when(repo.rows(eq(1L), any())).thenReturn(List.of(item));
    for (String tab : List.of("incomplete", "logs", "learners", "people", "pendingPeople")) {
      var result = service.load(1, null, null, null, null, null, tab, "ALL", 1, 10);
      assertEquals(push.toString(), result.rows().get(0).get("pushedAt"));
      assertEquals("2027-01-05", result.rows().get(0).get("effectiveDate"));
    }
    assertEquals(push.toString(), service.exportLogs(1, null, null, null, null, null, "ALL").get(0).get("pushedAt"));
    assertEquals(push.toString(), service.exportRoster(1, null, null, null, null, null, "ALL").get(0).get("pushedAt"));
    service.load(1, null, null, null, null, null, "trainings", "ALL", 1, 10);
    verify(repo, times(7)).rows(eq(1L), argThat(f -> Boolean.TRUE.equals(f.get("includePushTime"))
        && Boolean.TRUE.equals(f.get("includeEffectiveDate"))));
    verify(repo, times(2)).rows(eq(1L), argThat(f -> Boolean.TRUE.equals(f.get("includeEmail"))));
    verify(repo).rows(eq(1L), argThat(f -> !f.containsKey("includePushTime") && !f.containsKey("includeEffectiveDate")));
  }

  @Test
  void dateFilterUsesDatabaseLocalDayBoundaries() {
    var repo = mock(DashboardRepository.class);
    when(repo.rows(eq(1L), any())).thenReturn(List.of());
    when(repo.trainings(eq(1L), any())).thenReturn(List.of());
    new DashboardService(repo).load(1, LocalDate.of(2026, 11, 9), LocalDate.of(2026, 11, 9), null, null, null, "learners", "ALL", 1, 10);
    verify(repo).rows(eq(1L), argThat(filters ->
        LocalDateTime.of(2026, 11, 9, 0, 0).equals(filters.get("start"))
        && LocalDateTime.of(2026, 11, 10, 0, 0).equals(filters.get("end"))));
  }

  @Test
  void shanghaiDatetimeDeadlineIsComparedWithCurrentInstant() {
    var repo = mock(DashboardRepository.class);
    var item = row();
    item.put("completedUnits", 0L);
    item.put("trainingEnd", LocalDateTime.now(ZoneId.of("Asia/Shanghai")).minusHours(1));
    when(repo.rows(eq(1L), any())).thenReturn(List.of(item));
    when(repo.trainings(eq(1L), any())).thenReturn(List.of());
    var result = new DashboardService(repo).load(1, null, null, null, null, null, "learners", "ALL", 1, 10);
    assertEquals(1, result.overview().overdue());
  }

  @Test
  void neverStartedAssignmentsAppearInOverdueListOnlyAfterDeadline() {
    var repo = mock(DashboardRepository.class);
    var expired = row();
    expired.remove("sessionId");
    expired.put("completedUnits", 0L);
    expired.put("studiedSeconds", 0);
    var now = LocalDateTime.now(ZoneId.of("Asia/Shanghai"));
    expired.put("trainingEnd", now.minusDays(1));
    var upcoming = new HashMap<>(expired);
    upcoming.put("trainingId", 9L);
    upcoming.put("trainingEnd", now.plusDays(1));
    when(repo.rows(eq(1L), any())).thenReturn(List.of(expired, upcoming));
    var service = new DashboardService(repo);
    var incomplete = service.load(1, null, null, null, null, null, "incomplete", "ALL", 1, 10);
    var overdue = service.load(1, null, null, null, null, null, "learners", "OVERDUE", 1, 10);
    assertEquals(2, incomplete.total());
    assertEquals(1, incomplete.overview().overdue());
    assertEquals(1, overdue.total());
    assertEquals(2L, overdue.rows().get(0).get("trainingId"));
    assertEquals("NOT_STARTED", overdue.rows().get(0).get("status"));
  }

  @Test
  void emptyDataHasNoInventedRates() {
    var repo = mock(DashboardRepository.class);
    when(repo.rows(eq(1L), any())).thenReturn(List.of());
    when(repo.trainings(eq(1L), any())).thenReturn(List.of());
    var result =
        new DashboardService(repo).load(1, null, null, null, null, null, "trainings", "ALL", 1, 10);
    assertNull(result.overview().completionRate());
    assertNull(result.overview().passRate());
    assertEquals(0, result.overview().assignedPeople());
    assertEquals(0, result.overview().pendingPeople());
    assertEquals(0, result.overview().failedPeople());
    assertEquals(0, result.total());
  }

  @Test
  void rejectsInvalidRangeAndUnboundedPagination() {
    var service = new DashboardService(mock(DashboardRepository.class));
    assertThrows(
        BusinessException.class,
        () ->
            service.load(
                1,
                LocalDate.of(2026, 11, 9),
                LocalDate.of(2026, 11, 1),
                null,
                null,
                null,
                "trainings",
                "ALL",
                1,
                10));
    assertThrows(
        BusinessException.class,
        () -> service.load(1, null, null, null, null, null, "trainings", "ALL", 1, 10000));
  }

  @Test
  void failedSubmissionCompletesTrainingAndRemainsEligibleForOverdueFollowUp() {
    var repo = mock(DashboardRepository.class);
    var row = row();
    row.put("assessmentId", 9L);
    row.put("attemptId", 10L);
    row.put("attemptStatus", "SUBMITTED");
    row.put("passed", false);
    row.put("completedUnits", 0L);
    row.put("trainingEnd", LocalDateTime.of(2020, 1, 1, 0, 0));
    row.put("examEnd", LocalDateTime.of(2020, 1, 1, 0, 0));
    when(repo.rows(eq(1L), any())).thenReturn(List.of(row));
    when(repo.trainings(eq(1L), any()))
        .thenReturn(List.of(Map.of("id", 2L, "name", "培训", "assessmentId", 9L)));
    var result =
        new DashboardService(repo).load(1, null, null, null, null, null, "learners", "ALL", 1, 10);
    assertEquals(1, result.overview().overdue());
    assertEquals(0, result.overview().completed());
    row.put("completedUnits", 1L);
    result =
        new DashboardService(repo).load(1, null, null, null, null, null, "learners", "ALL", 1, 10);
    assertEquals(1, result.overview().completed());
    assertEquals(1, result.overview().overdue());
    assertEquals("FAILED", result.rows().get(0).get("examStatus"));
    row.put("passed", true);
    result =
        new DashboardService(repo).load(1, null, null, null, null, null, "learners", "ALL", 1, 10);
    assertEquals(1, result.overview().completed());
    assertEquals(0, result.overview().overdue());
  }

  @Test
  void failedExamsRequireTheFinalGradedFailureEvenAfterTheDeadline() {
    var repo = mock(DashboardRepository.class);
    var service = new DashboardService(repo);
    var rows = new ArrayList<Map<String, Object>>();
    rows.add(row()); // 无考试
    for (String status : List.of("NOT_STARTED", "IN_PROGRESS", "PENDING_REVIEW", "SUBMITTED", "SUBMITTED")) {
      var item = row();
      item.put("trainingId", 10L + rows.size());
      item.put("assessmentId", 20L + rows.size());
      item.put("maxAttempts", 1);
      item.put("attemptCount", "NOT_STARTED".equals(status) ? 0 : 1);
      if (!"NOT_STARTED".equals(status)) {
        item.put("attemptId", 30L + rows.size());
        item.put("attemptStatus", status);
        item.put("passed", rows.size() == 4);
        item.put("score", rows.size() == 4 ? 100 : 0);
      }
      rows.add(item);
    }
    when(repo.rows(eq(1L), any())).thenReturn(rows);
    var result = service.load(1, null, null, null, null, null, "failedExams", "ALL", 1, 10);
    assertEquals(5, result.overview().examAssigned());
    assertEquals(1, result.overview().passed());
    assertEquals(1, result.overview().failedExams());
    assertEquals(1, result.total());
    assertEquals(0, result.rows().get(0).get("score"));
    assertEquals("COMPLETED", result.rows().get(0).get("status"));
    assertEquals("FAILED", result.rows().get(0).get("examStatus"));
    var retry = rows.get(rows.size() - 1);
    retry.put("firstSubmittedAt", LocalDateTime.of(2026, 10, 1, 9, 0));
    retry.put("examEnd", LocalDateTime.of(2026, 10, 2, 9, 0));
    retry.put("maxAttempts", 5);
    retry.put("attemptCount", 3);
    var log = service.load(1, null, null, null, null, null, "logs", "ALL", 1, 10);
    assertEquals("FAILED", log.rows().get(5).get("examStatus"));
    assertEquals(0, log.overview().failedPeople());
    assertEquals(0, log.overview().failedExams());
    assertEquals(result.overview().passRate(), log.overview().passRate());
    assertEquals(result.overview().completionRate(), log.overview().completionRate());
    assertEquals(1, log.overview().overdue());
    retry.put("attemptCount", 5);
    retry.put("attemptId", 100L);
    for (String status : List.of("IN_PROGRESS", "PENDING_REVIEW", "SUBMITTED")) {
      retry.put("attemptStatus", status);
      retry.put("passed", "SUBMITTED".equals(status));
      var next = service.load(1, null, null, null, null, null, "failedExams", "ALL", 1, 10);
      assertEquals(0, next.total());
      assertEquals(0, next.overview().failedExams());
      assertEquals(result.overview().completed(), next.overview().completed());
    }
    retry.put("passed", false);
    assertEquals(1, service.load(1, null, null, null, null, null, "trainings", "ALL", 1, 10).overview().failedExams());
    retry.put("score", null);
    assertEquals(0, service.load(1, null, null, null, null, null, "failedExams", "ALL", 1, 10).total());
  }

  @Test
  void failedExamsPaginateByEmployeeAndKeepAllEligibleTrainingKeysForExport() {
    var repo = mock(DashboardRepository.class);
    var service = new DashboardService(repo);
    var rows = new ArrayList<Map<String, Object>>();
    for (long id = 1; id <= 14; id++) {
      var item = row();
      item.put("trainingId", id);
      item.put("assessmentId", id);
      item.put("attemptId", id);
      item.put("attemptStatus", "SUBMITTED");
      item.put("attemptCount", 2L);
      item.put("maxAttempts", 2);
      item.put("score", id <= 2 ? 100 : 40 + id);
      item.put("passed", id <= 2);
      item.put("passScore", 80);
      item.put("resultVisible", id % 2);
      item.put("examEntryOpen", id % 2 == 0 ? 1 : 0);
      rows.add(item);
    }
    when(repo.rows(eq(1L), any())).thenReturn(rows);
    var day = LocalDate.of(2026, 12, 11);
    var page = service.load(1, day, day, day, day, null, 4L, "安全", "failedExams", "ALL", 2, 10, 3L);
    var exported = service.exportFailedExams(1, day, day, day, day, null, 4L, "安全", 3L);
    assertEquals(1, page.total());
    assertEquals(1, page.page());
    assertEquals(12, page.overview().failedExams());
    assertEquals(1, page.overview().failedPeople());
    assertEquals(1, page.overview().completedPeople());
    assertEquals(0, page.overview().pendingPeople());
    assertEquals(12, exported.size());
    var latest = page.rows().get(0);
    assertEquals(14L, latest.get("trainingId"));
    assertEquals(54L, latest.get("score"));
    assertEquals(80, latest.get("passScore"));
    assertEquals(12, ((List<?>) latest.get("failedExamDetails")).size());
    assertEquals(List.of(true, false), exported.subList(10, 12).stream().map(r -> r.get("resultVisible")).toList());
    assertEquals(List.of(false, true), exported.subList(10, 12).stream().map(r -> r.get("examEntryOpen")).toList());
    verify(repo, times(2)).rows(eq(1L), argThat(f -> f.get("departmentId").equals(4L)
        && f.get("employeeId").equals(3L) && f.get("category").equals("安全")
        && f.get("start").equals(day.atStartOfDay()) && f.get("inviteEnd").equals(day.plusDays(1).atStartOfDay())
        && Boolean.TRUE.equals(f.get("includeExamDetails"))));
    assertThrows(BusinessException.class, () ->
        service.load(1, null, null, null, null, null, "failedExams", "NOT_STARTED", 1, 10));
  }

  @Test
  void failedRosterGroupsBeforePagingAndRechecksLimitsBeforeSending() {
    var repo = mock(DashboardRepository.class);
    var service = new DashboardService(repo);
    var mailer = mock(com.aiquestion.integration.TrainingReminderMailer.class);
    var roster = new RosterMailService(service, mailer);
    var rows = new ArrayList<Map<String, Object>>();
    for (long id = 1; id <= 12; id++) {
      var item = row();
      item.put("name", "同名学员");
      item.put("employeeId", id == 12 ? 1L : id);
      item.put("trainingId", id);
      item.put("assessmentId", id);
      item.put("attemptId", id);
      item.put("attemptStatus", "SUBMITTED");
      item.put("attemptCount", 3);
      item.put("maxAttempts", 3);
      item.put("score", 40 + id);
      item.put("passed", false);
      item.put("resultVisible", true);
      rows.add(item);
    }
    when(repo.rows(eq(1L), any())).thenReturn(rows);
    var first = service.load(1, null, null, null, null, null, "failedExams", "ALL", 1, 10);
    var second = service.load(1, null, null, null, null, null, "failedExams", "ALL", 2, 10);
    assertEquals(11, first.total());
    assertEquals(11, first.overview().failedPeople());
    assertEquals(12, first.overview().failedExams());
    assertEquals(10, first.rows().size());
    assertEquals(2, ((List<?>) first.rows().get(0).get("failedExamDetails")).size());
    assertEquals(List.of(11L), second.rows().stream().map(r -> r.get("employeeId")).toList());
    var selection = new RosterMailService.Selection(null, null, null, null, null, List.of("1-1", "12-1"), List.of("qa@example.org"));
    assertEquals(12, roster.keys("failedExams", 1, selection).size());
    // 选中后某场考试的上限调高，该场已可重考，整批旧选择须重新确认。
    rows.get(0).put("maxAttempts", 4);
    assertThrows(BusinessException.class, () -> roster.notifyLearners("failedExams", 1, selection));
    assertThrows(BusinessException.class, () -> roster.email("failedExams", 1, selection));
    verifyNoInteractions(mailer);
    assertEquals(11, roster.keys("failedExams", 1, selection).size());
    assertEquals(11, service.report(1, null, null, null, null, null, null).data().overview().failedPeople());
    rows.get(11).put("passed", true);
    assertEquals(10, service.report(1, null, null, null, null, null, null).data().overview().failedPeople());
  }

  @Test
  void retakeInProgressKeepsOriginalCompletionAndStaysOffIncompleteRoster() {
    var repo = mock(DashboardRepository.class);
    var item = row();
    item.put("assessmentId", 9L);
    item.put("attemptStatus", "IN_PROGRESS");
    item.put("firstSubmittedAt", java.sql.Timestamp.from(Instant.parse("2026-10-10T03:00:00Z")));
    when(repo.rows(eq(1L), any())).thenReturn(List.of(item));
    var service = new DashboardService(repo);
    var result = service.load(1, null, null, null, null, null, "learners", "COMPLETED", 1, 10);
    assertEquals(1, result.total());
    assertEquals("2026-10-10T03:00:00Z", result.rows().get(0).get("completedAt"));
    assertEquals(0, service.load(1, null, null, null, null, null, "incomplete", "ALL", 1, 10).total());
  }

  @Test
  void submittedExamAwaitingReviewIsNeitherFailedNorOverdue() {
    var repo = mock(DashboardRepository.class);
    var item = row();
    item.put("assessmentId", 9L);
    item.put("attemptId", 10L);
    item.put("attemptStatus", "PENDING_REVIEW");
    item.put("score", 0);
    item.put("examEnd", LocalDateTime.of(2020, 1, 1, 0, 0));
    when(repo.rows(eq(1L), any())).thenReturn(List.of(item));
    when(repo.trainings(eq(1L), any())).thenReturn(List.of());
    var result = new DashboardService(repo).load(1, null, null, null, null, null, "exams", "ALL", 1, 10);
    assertEquals("PENDING_REVIEW", result.rows().get(0).get("examStatus"));
    assertNull(result.rows().get(0).get("score"));
    assertEquals(1, result.overview().completed());
    assertEquals(0, result.overview().overdue());
  }

  @Test
  void materialFreeTrainingRequiresExplicitCompletionAndUnknownDurationIsFlagged() {
    var repo = mock(DashboardRepository.class);
    var row = row();
    row.put("totalUnits", 0L);
    row.put("missingDuration", 1L);
    when(repo.rows(eq(1L), any())).thenReturn(List.of(row));
    when(repo.trainings(eq(1L), any())).thenReturn(List.of(Map.of("id", 2L, "name", "培训")));
    var result =
        new DashboardService(repo).load(1, null, null, null, null, null, "logs", "ALL", 1, 10);
    assertEquals(0, result.overview().completed());
    assertEquals(1, result.overview().missingDuration());
    row.put("confirmedAt", LocalDateTime.now());
    result = new DashboardService(repo).load(1, null, null, null, null, null, "logs", "ALL", 1, 10);
    assertEquals(1, result.overview().completed());
  }

  @Test
  void pagingAndStatusFilterNeverChangeOverview() {
    var repo = mock(DashboardRepository.class);
    var rows = new ArrayList<Map<String, Object>>();
    for (int i = 0; i < 23; i++) {
      var item = row();
      item.put("employeeId", (long) i);
      rows.add(item);
    }
    when(repo.rows(eq(7L), any())).thenReturn(rows);
    when(repo.trainings(eq(7L), any())).thenReturn(List.of(Map.of("id", 2L, "name", "培训")));
    var service = new DashboardService(repo);
    var result = service.load(7, null, null, null, null, null, "learners", "COMPLETED", 3, 10);
    assertEquals(23, result.total());
    assertEquals(3, result.rows().size());
    assertEquals(23, result.overview().assigned());
    var empty = service.load(7, null, null, null, null, null, "incomplete", "ALL", 1, 10);
    assertEquals(0, empty.total());
    assertEquals(23, empty.overview().completed());
  }

  @Test
  void exportIncludesAllFilteredLogs() {
    var repo = mock(DashboardRepository.class);
    var rows = new ArrayList<Map<String, Object>>();
    for (int i = 0; i < 55; i++) rows.add(row());
    var unfinished = row();
    unfinished.put("completedUnits", 0L);
    rows.add(unfinished);
    var notStarted = row();
    notStarted.remove("sessionId");
    notStarted.put("employeeId", 5L);
    notStarted.put("completedUnits", 0L);
    notStarted.put("studiedSeconds", 0);
    rows.add(notStarted);
    when(repo.rows(eq(7L), any())).thenReturn(rows);
    when(repo.trainings(eq(7L), any())).thenReturn(List.of());
    var service = new DashboardService(repo);
    assertEquals(10, service.load(7, null, null, 2L, 4L, null, "logs", "COMPLETED", 1, 10).rows().size());
    assertEquals(55, service.exportLogs(7, null, null, 2L, 4L, null, "COMPLETED").size());
    assertEquals(56, service.exportLogs(7, null, null, 2L, 4L, null, "ALL").size());
  }

  @Test
  void dashboardCardsAndChartsAgreeForRepeatedAssignmentsAndManualReview() {
    var repo = mock(DashboardRepository.class);
    var today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
    var learned = row();
    learned.put("videoCompletedAt", today.minusDays(2).atTime(12, 0));
    learned.put("submittedAt", today.minusDays(1).atTime(12, 0));
    learned.put("reviewedAt", today.atStartOfDay().plusMinutes(5));
    learned.put("assessmentId", 10L);
    learned.put("attemptStatus", "SUBMITTED");
    learned.put("passed", true);
    var pending = new HashMap<>(learned);
    pending.put("trainingId", 3L);
    pending.put("attemptStatus", "PENDING_REVIEW");
    pending.put("examEnd", today.minusDays(1).atStartOfDay());
    pending.put("studiedSeconds", 1800);
    var overdue = row();
    overdue.remove("sessionId");
    overdue.put("departmentId", 5L);
    overdue.put("assessmentId", 10L);
    overdue.put("trainingEnd", today.minusDays(1).atStartOfDay());
    overdue.put("examEnd", today.minusDays(1).atStartOfDay());
    overdue.put("studiedSeconds", 0);
    overdue.put("employeeId", 7L);
    when(repo.trainings(eq(1L), any())).thenReturn(List.of(Map.of("id", 2L), Map.of("id", 3L)));
    when(repo.rows(eq(1L), any())).thenReturn(List.of(learned, pending, overdue));

    var result = new DashboardService(repo).load(1, null, null, null, null, null, "learners", "ALL", 1, 10);
    var overview = result.overview();
    assertEquals(2, overview.trainingCount());
    assertEquals(3, overview.assigned());
    assertEquals(2, overview.completed());
    assertEquals(66.7, overview.completionRate());
    assertEquals(1.5, overview.studiedHours());
    assertEquals(3, overview.examAssigned());
    assertEquals(1, overview.passed());
    assertEquals(33.3, overview.passRate());
    assertEquals(1, overview.overdue());
    assertEquals(0, overview.inProgress());
    assertEquals(1, overview.notStarted());
    assertEquals(2, result.departments().size());
    assertEquals(4L, result.departments().get(0).get("id"));
    assertEquals(100.0, result.departments().get(0).get("rate"));
    assertEquals(0.0, result.departments().get(1).get("rate"));
    assertEquals(30, result.trend().size());
    assertEquals(Map.of("date", today.toString(), "count", 0L), result.trend().get(29));
    assertEquals(2L, result.trend().get(28).get("count"));
  }

  @Test
  void completionSharesHoursQueryAndMatchesRosterIncludingUnstartedAndFailedSubmissions() {
    var repo = mock(DashboardRepository.class);
    var service = new DashboardService(repo);
    var submitted = row();
    submitted.put("name", "李明");
    submitted.put("assessmentId", 6L);
    submitted.put("attemptStatus", "SUBMITTED");
    submitted.put("passed", false);
    var pending = new HashMap<>(submitted);
    pending.put("trainingId", 8L);
    pending.put("trainingName", "安全培训");
    pending.remove("sessionId");
    pending.remove("attemptStatus");
    pending.put("completedUnits", 0);
    var done = row();
    done.put("employeeId", 18L);
    var rows = new ArrayList<>(List.of(submitted, pending, done));
    for (long id = 20; id < 30; id++) {
      var other = new HashMap<>(pending);
      other.put("employeeId", id);
      rows.add(other);
    }
    var inProgress = row();
    inProgress.put("employeeId", 29L);
    inProgress.put("completedUnits", 0);
    rows.add(inProgress);
    when(repo.rows(eq(1L), any())).thenReturn(rows);
    var hours = service.load(1, null, null, null, null, null, null, null, "learnerHours", "ALL", 2, 10, null, 1);
    verify(repo).rows(eq(1L), any());
    assertEquals(12, hours.total());
    assertEquals(2, hours.page());
    var first = hours.completion();
    assertEquals(11, first.total());
    assertEquals(1, first.page());
    assertEquals(29L, first.rows().get(0).employeeId());
    assertEquals(2, first.rows().get(0).pending().size());
    var mixed = first.rows().get(1);
    assertEquals(3L, mixed.employeeId());
    assertEquals(2L, mixed.completed().get(0).id());
    assertEquals("安全培训", mixed.pending().get(0).name());
    var last = service.load(1, null, null, null, null, null, null, null, "learnerHours", "ALL", 1, 10, null, 99).completion();
    assertEquals(2, last.page());
    assertEquals(1, last.rows().size());
    assertEquals(first.maxAssigned(), last.maxAssigned());
    var roster = service.load(1, null, null, null, null, null, "incomplete", "ALL", 1, 10);
    assertNull(roster.completion());
    assertEquals(roster.total(), first.rows().stream().mapToInt(r -> r.pending().size()).sum()
        + last.rows().get(0).pending().size());
  }

  @Test
  void completionHandlesEmptyAndInvalidPages() {
    var repo = mock(DashboardRepository.class);
    when(repo.rows(eq(1L), any())).thenReturn(List.of(row()));
    var service = new DashboardService(repo);
    var result = service.load(1, null, null, null, null, null, null, null, "learnerHours", "ALL", 1, 10, null, 2);
    assertEquals(0, result.completion().total());
    assertEquals(1, result.completion().page());
    assertThrows(BusinessException.class, () -> service.load(1, null, null, null, null, null, null, null,
        "learnerHours", "ALL", 1, 10, null, 0));
  }

  @Test
  void learnerHoursCombinesAssignmentsBeforePaginationAndSeparatesNamesakes() {
    var repo = mock(DashboardRepository.class);
    var first = row();
    first.put("name", "李明");
    var second = new HashMap<>(first);
    second.put("trainingId", 8L);
    second.put("studiedSeconds", 1800);
    var namesake = new HashMap<>(first);
    namesake.put("employeeId", 17L);
    namesake.put("studiedSeconds", 0);
    when(repo.rows(eq(1L), any())).thenReturn(List.of(first, second, namesake));
    var result = new DashboardService(repo).load(1, null, null, null, null, null, "learnerHours", "ALL", 1, 10);
    assertEquals(2, result.total());
    assertEquals(2, result.rows().get(0).get("assigned"));
    assertEquals(1.5, result.rows().get(0).get("studiedHours"));
    assertEquals(0.0, result.rows().get(1).get("studiedHours"));
  }

  @Test
  void groupedPeopleIncludeAllAssignmentsAndKeepAttendanceStatisticsIntact() {
    var repo = mock(DashboardRepository.class);
    var service = new DashboardService(repo);
    var done = row();
    done.put("name", "李明");
    done.put("email", "learner@example.org");
    done.put("trainingId", 8L);
    var waiting = new HashMap<>(done);
    waiting.remove("sessionId");
    waiting.put("completedUnits", 0L);
    waiting.put("trainingId", 7L);
    waiting.put("departmentName", "原部门");
    var namesake = new HashMap<>(waiting);
    namesake.put("employeeId", 4L);
    var completeLearner = new HashMap<>(done);
    completeLearner.put("employeeId", 5L);
    var ongoing = new HashMap<>(waiting);
    ongoing.put("sessionId", 5L);
    ongoing.put("employeeId", 6L);
    when(repo.rows(eq(1L), any())).thenReturn(List.of(done, completeLearner, waiting, namesake, ongoing));

    var people = service.load(1, null, null, null, null, null, "people", "ALL", 1, 10);
    var overview = people.overview();
    assertEquals(4, people.total());
    assertEquals(people.total(), overview.assignedPeople());
    assertEquals(1, overview.completedPeople());
    assertEquals(3, overview.pendingPeople());
    assertEquals(1, overview.notStartedPeople());
    assertEquals(2, overview.inProgressPeople());
    assertEquals(5, overview.assigned());
    assertEquals(2, overview.completed());
    assertEquals(40.0, overview.completionRate());
    var pending = service.load(1, null, null, null, null, null, "pendingPeople", "ALL", 1, 10);
    assertEquals(overview, pending.overview());
    assertEquals(overview.pendingPeople(), pending.total());
    var mixed = pending.rows().get(0);
    assertEquals("IN_PROGRESS", mixed.get("status"));
    assertEquals("研发部", mixed.get("departmentName"));
    assertEquals("learner@example.org", mixed.get("email"));
    assertEquals(2, mixed.get("assigned"));
    assertEquals(1, mixed.get("completed"));
    assertEquals(1, mixed.get("pending"));
    assertEquals(1, mixed.get("notStarted"));
    assertEquals(0, mixed.get("inProgress"));
    assertEquals(List.of(7L), mixed.get("pendingTrainingIds"));
    assertEquals(1, pending.rows().get(2).get("inProgress"));
    assertEquals(1, service.load(1, null, null, null, null, null, "people", "COMPLETED", 1, 10).total());
    assertEquals(0, service.load(1, null, null, null, null, null, "pendingPeople", "COMPLETED", 1, 10).total());
    assertEquals(1, service.load(1, null, null, null, null, null, "pendingPeople", "NOT_STARTED", 1, 10).total());
  }

  @Test
  void peopleStatusFiltersAndPaginationApplyAfterGroupingAndExportUsesTheWholeScope() {
    var repo = mock(DashboardRepository.class);
    var service = new DashboardService(repo);
    var rows = new ArrayList<Map<String, Object>>();
    for (long employee = 1; employee <= 15; employee++) {
      var first = row();
      first.put("employeeId", employee);
      var second = new HashMap<>(first);
      second.put("trainingId", 1L);
      if (employee > 2) second.put("completedUnits", 0L);
      rows.add(first);
      rows.add(second);
    }
    when(repo.rows(eq(1L), any())).thenReturn(rows);
    var day = LocalDate.of(2026, 12, 12);
    for (String tab : List.of("people", "pendingPeople")) {
      var page = service.load(1, day, day, day, day, null, 4L, "SAFETY", tab, "IN_PROGRESS", 2, 10, null);
      var exported = service.exportSummary(1, day, day, day, day, null, 4L, "SAFETY", tab, "IN_PROGRESS", null);
      assertEquals(13, page.total());
      assertEquals(13, exported.size());
      assertEquals(exported.subList(10, 13), page.rows());
      assertEquals(15, page.overview().assignedPeople());
      assertEquals(13, page.overview().pendingPeople());
    }
    verify(repo, times(4)).rows(eq(1L), argThat(f -> f.get("departmentId").equals(4L)
        && f.get("category").equals("SAFETY") && f.get("start").equals(day.atStartOfDay())
        && f.get("inviteEnd").equals(day.plusDays(1).atStartOfDay())));
    assertThrows(BusinessException.class, () ->
        service.exportSummary(1, null, null, null, null, null, null, null, "failedExams", "ALL", null));
    assertThrows(BusinessException.class, () ->
        service.load(1, null, null, null, null, null, "pendingPeople", "OVERDUE", 1, 10));
  }

  @Test
  void trainingPendingDrilldownIncludesUnstartedLearnersWithoutChangingStudyLogs() {
    var repo = mock(DashboardRepository.class);
    var service = new DashboardService(repo);
    var waiting = row();
    waiting.remove("sessionId");
    waiting.put("employeeId", 8L);
    waiting.put("completedUnits", 0L);
    var ongoing = row();
    ongoing.put("employeeId", 9L);
    ongoing.put("completedUnits", 0L);
    when(repo.rows(eq(1L), any())).thenReturn(List.of(waiting, ongoing, row()));
    when(repo.trainings(eq(1L), any())).thenReturn(List.of(
        Map.of("id", 2L, "trainingStatus", "IN_PROGRESS"), Map.of("id", 1L, "trainingStatus", "ENDED")));
    var trainings = service.exportSummary(1, null, null, null, null, null, null, null, "trainings", "ALL", null);
    assertEquals(2L, trainings.get(0).get("pending"));
    assertEquals("IN_PROGRESS", trainings.get(0).get("trainingStatus"));
    assertEquals(0L, trainings.get(1).get("pending"));
    var pending = service.load(1, null, null, 2L, null, null, "learners", "PENDING", 1, 10);
    assertEquals(2, pending.total());
    assertEquals(List.of("NOT_STARTED", "IN_PROGRESS"), pending.rows().stream().map(r -> r.get("status")).toList());
    assertEquals(pending.rows(), service.exportSummary(1, null, null, null, null, 2L, null, null, "learners", "PENDING", null));
    assertEquals(3, service.load(1, null, null, 2L, null, null, "learners", "ALL", 1, 10).total());
    assertEquals(2, service.load(1, null, null, 2L, null, null, "logs", "ALL", 1, 10).total());
    assertThrows(BusinessException.class, () ->
        service.load(1, null, null, 2L, null, null, "logs", "PENDING", 1, 10));
  }

  @Test
  void rosterExportIncludesEveryMatchingAssignmentAcrossPages() throws Exception {
    var repo = mock(DashboardRepository.class);
    var rows = new ArrayList<Map<String, Object>>();
    rows.add(row());
    var notStarted = row();
    notStarted.remove("sessionId");
    notStarted.put("employeeId", 5L);
    notStarted.put("completedUnits", 0L);
    notStarted.put("studiedSeconds", 0);
    rows.add(notStarted);
    for (int i = 0; i < 12; i++) {
      var pending = row();
      pending.put("completedUnits", 0L);
      rows.add(pending);
    }
    when(repo.rows(eq(1L), any())).thenReturn(rows);
    var service = new DashboardService(repo);
    var page = service.load(1, null, null, 2L, null, null, "incomplete", "ALL", 1, 10);
    assertEquals(13, page.total());
    assertEquals(page.total(), page.overview().assigned() - page.overview().completed());
    assertEquals(page.total(), page.overview().notStarted() + page.overview().inProgress());
    assertEquals("NOT_STARTED", page.rows().get(0).get("status"));
    var logs = service.exportLogs(1, null, null, 2L, null, null, "ALL");
    assertTrue(logs.stream().noneMatch(row -> Long.valueOf(5).equals(row.get("employeeId"))));
    assertEquals(10, page.rows().size());
    var exported = service.exportRoster(1, null, null, 2L, null, null, "ALL");
    try (var book = new org.apache.poi.xssf.usermodel.XSSFWorkbook(
        new java.io.ByteArrayInputStream(DashboardLogExporter.writeRoster(exported)))) {
      var sheet = book.getSheetAt(0);
      assertEquals(13, sheet.getLastRowNum());
      assertEquals("未开始", sheet.getRow(1).getCell(4).getStringCellValue());
      assertEquals("进行中", sheet.getRow(12).getCell(4).getStringCellValue());
    }
    assertTrue(service.exportRoster(1, null, null, 2L, null, null, "COMPLETED").isEmpty());
  }

  private Map<String, Object> row() {
    var row = new HashMap<String, Object>();
    row.put("trainingId", 2L);
    row.put("trainingName", "培训");
    row.put("employeeId", 3L);
    row.put("sessionId", 1L);
    row.put("totalUnits", 1L);
    row.put("completedUnits", 1L);
    row.put("departmentId", 4L);
    row.put("departmentName", "研发部");
    row.put("studiedSeconds", 3600.0);
    return row;
  }
}
