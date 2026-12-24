package com.aiquestion.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.common.GlobalExceptionHandler;
import com.aiquestion.repository.NotificationRepository;
import com.aiquestion.repository.NotificationRepository.Window;
import com.aiquestion.security.AccountIdentity;
import com.aiquestion.security.AccountType;
import com.aiquestion.security.ManagementAccess;
import com.aiquestion.service.AccountService;
import com.aiquestion.service.NotificationService;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class NotificationControllerTest {
  private static final String URL = "/management/notifications";
  private static final String ADMIN = "Bearer admin";
  private final AccountService accounts = mock(AccountService.class);
  private final NotificationRepository repository = mock(NotificationRepository.class);
  private final NotificationService service = new NotificationService(repository);
  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new NotificationController(service))
      .addInterceptors(new ManagementAccess(accounts))
      .setControllerAdvice(new GlobalExceptionHandler()).build();

  @BeforeEach void administrator() {
    when(accounts.requireAdministrator(ADMIN)).thenReturn(new AccountIdentity(7L, AccountType.ADMIN, 7L));
  }

  @Test void loginAndAdministratorAreRequiredForBothReadsAndWrites() throws Exception {
    when(accounts.requireAdministrator(null)).thenThrow(new BusinessException(ErrorCode.UNAUTHORIZED));
    when(accounts.requireAdministrator("Bearer learner")).thenThrow(new BusinessException(ErrorCode.FORBIDDEN));
    for (var request : List.of(get(URL), get(URL + "/unread-count"), get(URL + "/unread-ids"),
        post(URL + "/9/read"), post(URL + "/read-all"), get(URL + "/today"),
        get(URL + "/today/unread-count"), post(URL + "/today/read"), get(URL + "/daily"),
        get(URL + "/daily/unread-count"), get(URL + "/daily/unread-ids"), post(URL + "/daily/read"))) {
      mvc.perform(request).andExpect(status().isUnauthorized());
      mvc.perform(request.header("Authorization", "Bearer learner")).andExpect(status().isForbidden());
    }
    verifyNoInteractions(repository);
  }

  @Test void dailyHistoryUsesBeijingDatesAndKeepsBatchIdsAsStrings() throws Exception {
    var pushedAt = Instant.parse("2026-12-23T16:10:00Z");
    var day = LocalDate.of(2026, 12, 24);
    var window = new Window(Instant.parse("2026-12-23T16:00:00Z"), Instant.parse("2026-12-24T16:00:00Z"));
    when(repository.dailyStats(7L, 7L)).thenReturn(new NotificationRepository.DailyStats(11, 2, 15, 3));
    when(repository.dailySummaries(7L, 10L, 10)).thenReturn(
        List.of(new NotificationRepository.Summary(10, 7, 0, 2, 1, pushedAt)));
    when(repository.unreadBatchesByDay(7L, 7L, window)).thenReturn(
        List.of(new NotificationRepository.UnreadBatch(day, "9007199254740993")));
    mvc.perform(get(URL + "/daily").header("Authorization", ADMIN).param("page", "99").param("enterpriseId", "99"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(11))
        .andExpect(jsonPath("$.data.page").value(2)).andExpect(jsonPath("$.data.pageSize").value(10))
        .andExpect(jsonPath("$.data.today").isString()).andExpect(jsonPath("$.data.batchCount").value(15))
        .andExpect(jsonPath("$.data.unreadCount").value(2)).andExpect(jsonPath("$.data.unreadBatchCount").value(3))
        .andExpect(jsonPath("$.data.rows[0].date").value("2026-12-24"))
        .andExpect(jsonPath("$.data.rows[0].summary.total").value(10))
        .andExpect(jsonPath("$.data.rows[0].summary.pushedAt").value(pushedAt.toString()))
        .andExpect(jsonPath("$.data.rows[0].unreadIds[0]").value("9007199254740993"));
    when(repository.dailyUnreadCount(7L, 7L)).thenReturn(2L, 1L, 0L);
    mvc.perform(get(URL + "/daily/unread-count").header("Authorization", ADMIN))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.unreadCount").value(2));
    mvc.perform(post(URL + "/daily/read").header("Authorization", ADMIN).param("adminId", "99")
        .contentType("application/json").content("""
            {"date":"2026-12-24","ids":["9007199254740993"]}
            """))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.unreadCount").value(1));
    verify(repository).markAllRead(7L, 7L, List.of(9007199254740993L), window);
    mvc.perform(post(URL + "/daily/read").header("Authorization", ADMIN)
        .contentType("application/json").content("""
            {"ids":["1","2"]}
            """))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.unreadCount").value(0));
    verify(repository).markAllRead(7L, 7L, List.of(1L, 2L), null);
  }

  @Test void dailyUnreadSnapshotUsesTheSignedInEnterpriseAndLeavesTheLegacyArrayUnchanged() throws Exception {
    when(repository.total(7L)).thenReturn(15L);
    when(repository.unreadIds(7L, 7L, null)).thenReturn(List.of("1", "9007199254740993"));
    mvc.perform(get(URL + "/daily/unread-ids").header("Authorization", ADMIN)
            .param("enterpriseId", "99").param("adminId", "99"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.batchCount").value(15))
        .andExpect(jsonPath("$.data.ids[0]").value("1"))
        .andExpect(jsonPath("$.data.ids[1]").value("9007199254740993"));
    mvc.perform(get(URL + "/unread-ids").header("Authorization", ADMIN))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data").isArray())
        .andExpect(jsonPath("$.data[1]").value("9007199254740993"));
    verify(repository).total(7L);
    verify(repository, times(2)).unreadIds(7L, 7L, null);
    verifyNoMoreInteractions(repository);
  }

  @Test void todayShowsOneNotificationAndMarksOnlyTheDisplayedSnapshot() throws Exception {
    var pushedAt = Instant.parse("2026-12-24T09:30:00Z");
    var summary = new NotificationRepository.Summary(10, 7, 0, 2, 1, pushedAt);
    var ids = List.of("8", "9007199254740993");
    when(repository.summary(eq(7L), any(Window.class))).thenReturn(summary);
    when(repository.unreadIds(eq(7L), eq(7L), any(Window.class))).thenReturn(ids);
    when(repository.hasUnread(eq(7L), eq(7L), any(Window.class))).thenReturn(true, false);
    mvc.perform(get(URL + "/today/unread-count").header("Authorization", ADMIN))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.unreadCount").value(1));
    mvc.perform(get(URL + "/today").header("Authorization", ADMIN).param("enterpriseId", "99"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.summary.total").value(10))
        .andExpect(jsonPath("$.data.summary.failed").value(1))
        .andExpect(jsonPath("$.data.summary.pushedAt").value(pushedAt.toString()))
        .andExpect(jsonPath("$.data.unreadCount").value(1))
        .andExpect(jsonPath("$.data.unreadIds[1]").value(ids.get(1)));
    mvc.perform(post(URL + "/today/read").header("Authorization", ADMIN).param("adminId", "99")
        .contentType("application/json").content("{\"ids\":[\"8\",\"9007199254740993\"]}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.unreadCount").value(0));
    verify(repository).markAllRead(eq(7L), eq(7L), eq(List.of(8L, 9007199254740993L)), any(Window.class));
  }

  @Test void listClampsToLastPageAndKeepsUnreadCountAcrossPages() throws Exception {
    var pushedAt = Instant.parse("2026-12-21T09:30:00Z");
    var item = new NotificationRepository.Item("9007199254740993", "NEW20261221-001", pushedAt,
        5, 2, 0, 2, 1, "PARTIAL", true);
    when(repository.total(7L)).thenReturn(21L);
    when(repository.list(7L, 7L, 20L, 10)).thenReturn(List.of(item));
    when(repository.unreadCount(7L, 7L)).thenReturn(8L);
    mvc.perform(get(URL).header("Authorization", ADMIN).param("page", "99").param("enterpriseId", "99"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(21))
        .andExpect(jsonPath("$.data.page").value(3)).andExpect(jsonPath("$.data.pageSize").value(10))
        .andExpect(jsonPath("$.data.unreadCount").value(8))
        .andExpect(jsonPath("$.data.rows[0].id").value(item.id()))
        .andExpect(jsonPath("$.data.rows[0].pushedAt").value(pushedAt.toString()))
        .andExpect(jsonPath("$.data.rows[0].status").value("PARTIAL"))
        .andExpect(jsonPath("$.data.rows[0].failed").value(1))
        .andExpect(jsonPath("$.data.rows[0].read").value(true));
    verify(repository, never()).markAllRead(anyLong(), anyLong(), anyList(), any());
    verify(repository, never()).unreadIds(anyLong(), anyLong(), any());
    verify(repository, never()).markRead(anyLong(), anyLong(), anyLong());
  }

  @Test void emptyListUsesFirstPageAndPassesBothIdentities() {
    var page = service.list(7L, 12L, 3, 20);
    assertEquals(1, page.page());
    assertEquals(0, page.total());
    verify(repository).list(7L, 12L, 0L, 20);
    verify(repository).unreadCount(7L, 12L);
  }

  @Test void invalidPaginationAndIdsNeverReachStorage() throws Exception {
    for (var request : List.of(get(URL).param("page", "0"), get(URL).param("pageSize", "0"),
        get(URL + "/daily").param("page", "0"), get(URL + "/daily").param("pageSize", "101"),
        post(URL + "/daily/read"), post(URL + "/daily/read").contentType("application/json").content("{\"ids\":[]}"),
        post(URL + "/daily/read").contentType("application/json").content("{\"date\":\"2026-02-30\",\"ids\":[1]}"),
        get(URL).param("pageSize", "101"), post(URL + "/0/read"), post(URL + "/read-all"),
        post(URL + "/today/read"), post(URL + "/today/read").contentType("application/json").content("{\"ids\":[0]}"),
        post(URL + "/read-all").contentType("application/json").content("{\"ids\":[]}"),
        post(URL + "/read-all").contentType("application/json").content("{\"ids\":[2,null]}"))) {
      mvc.perform(request.header("Authorization", ADMIN)).andExpect(status().isBadRequest());
    }
    verifyNoInteractions(repository);
  }

  @Test void readingOneOrAllTwiceReturnsCurrentUnreadCount() throws Exception {
    when(repository.unreadCount(7L, 7L)).thenReturn(2L, 1L, 1L, 0L, 1L);
    when(repository.markRead(7L, 7L, 9L)).thenReturn(1, 0);
    when(repository.exists(7L, 9L)).thenReturn(true);
    var selection = List.of(9007199254740993L);
    when(repository.unreadIds(7L, 7L, null)).thenReturn(List.of("9007199254740993"));
    when(repository.markAllRead(7L, 7L, selection, null)).thenReturn(1, 0);
    mvc.perform(get(URL + "/unread-count").header("Authorization", ADMIN))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.unreadCount").value(2));
    for (int i = 0; i < 2; i++) {
      mvc.perform(post(URL + "/9/read").header("Authorization", ADMIN).param("adminId", "99"))
          .andExpect(status().isOk()).andExpect(jsonPath("$.data.unreadCount").value(1));
    }
    mvc.perform(get(URL + "/unread-ids").header("Authorization", ADMIN).param("enterpriseId", "99"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data[0]").value("9007199254740993"));
    for (int i = 0; i < 2; i++) {
      mvc.perform(post(URL + "/read-all").header("Authorization", ADMIN).param("adminId", "99")
          .contentType("application/json").content("{\"ids\":[\"9007199254740993\"]}"))
          .andExpect(status().isOk()).andExpect(jsonPath("$.data.unreadCount").value(i));
    }
    verify(repository, times(2)).markRead(7L, 7L, 9L);
    verify(repository, times(2)).markAllRead(7L, 7L, selection, null);
  }

  @Test void largeSnapshotsAreWrittenInBoundedChunks() {
    var ids = java.util.stream.LongStream.rangeClosed(1L, 501L).boxed().toList();
    service.markAllRead(7L, 12L, ids);
    verify(repository).markAllRead(7L, 12L, ids.subList(0, 500), null);
    verify(repository).markAllRead(7L, 12L, List.of(501L), null);
    verify(repository).unreadCount(7L, 12L);
    verifyNoMoreInteractions(repository);
  }

  @Test void foreignAndProcessingBatchesAreIndistinguishableFromMissing() throws Exception {
    // The repository exposes only terminal batches belonging to the signed-in enterprise.
    mvc.perform(post(URL + "/11/read").header("Authorization", ADMIN).param("enterpriseId", "8"))
        .andExpect(status().isNotFound()).andExpect(jsonPath("$.success").value(false));
    verify(repository).markRead(7L, 7L, 11L);
    verify(repository).exists(7L, 11L);
    verifyNoMoreInteractions(repository);
  }
}
