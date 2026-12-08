package com.aiquestion.controller;

import com.aiquestion.common.BackendLogContext;
import com.aiquestion.common.BusinessException;
import com.aiquestion.common.VideoLog;
import com.aiquestion.security.*;
import com.aiquestion.service.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class VideoPlaybackControllerTest {
    private final CandidateLearningService learning = mock(CandidateLearningService.class);
    private final VideoPlaybackTickets tickets = mock(VideoPlaybackTickets.class);
    private final TrainingService trainings = mock(TrainingService.class);
    private final AccountService accounts = mock(AccountService.class);
    private final TrainingReviewService review = mock(TrainingReviewService.class);
    private final TrainingVideoStorage storage = mock(TrainingVideoStorage.class);
    private final VideoPlaybackController controller = new VideoPlaybackController(accounts, review, trainings, learning, tickets, storage);
    private final AccountService.Profile employee = new AccountService.Profile(42, "A", "", "", "", "", AccountType.EMPLOYEE, 9);

    @Test void activePlaybackChecksSessionOwnershipAndTask() {
        var session = new VideoPlaybackController.Session("session");
        when(learning.video(-4, 7, "session")).thenReturn(Map.of("employee_id", 99, "training_id", 4));
        assertThrows(BusinessException.class, () -> controller.learning("courses", 4, 7, session, employee));
        verifyNoInteractions(tickets);
        when(learning.video(5, 7, "session")).thenReturn(Map.of("employee_id", 42, "training_id", 4));
        when(tickets.issue(4, 7, VideoPlaybackTickets.Source.EXAM_LEARNING)).thenReturn("ticket");
        assertEquals("ticket", controller.learning("exams", 5, 7, session, employee).data());
    }

    @Test void mediaErrorsAreSearchableByTenantAndPlaybackReference() {
        var report = new VideoPlaybackController.PlayerError("opaque-value", 2, "ERR_CONNECTION_RESET",
                244.72, 2, 2, true, 1796616000000L, null, null);
        var logs = new BackendLogService(100, 30);
        logs.attach();
        BackendLogContext.begin("/video-playback/7/errors");
        try {
            when(tickets.verify(7, "opaque-value")).thenReturn(new VideoPlaybackTickets.Grant(4, VideoPlaybackTickets.Source.COURSE_LEARNING));
            when(trainings.video(4, 7)).thenReturn(Map.of("log_owner_id", 9));
            assertEquals(204, controller.playerError(7, report).getStatusCode().value());
            var rows = logs.read(9, 0, "WARN", "player_error", null, 10).entries();
            assertEquals(1, rows.size());
            String message = rows.get(0).message();
            assertTrue(message.contains("playbackRef=" + VideoLog.id("opaque-value")));
            assertTrue(message.contains("reason=network code=2 detail=ERR_CONNECTION_RESET position=244.72"));
            assertFalse(message.contains("opaque-value"));
            assertTrue(logs.read(10, 0, null, "player_error", null, 10).entries().isEmpty());
        } finally {
            BackendLogContext.clear();
            logs.detach();
        }
    }

    @Test void browserCanReadOnlyTheRequestedRangeWithATicket() throws Exception {
        var row = Map.<String, Object>of("storage_path", "example.mp4");
        when(tickets.verify(7, "ticket")).thenReturn(new VideoPlaybackTickets.Grant(4, VideoPlaybackTickets.Source.COURSE_LEARNING));
        when(trainings.video(4, 7)).thenReturn(row);
        var resource = new ByteArrayResource(new byte[]{0, 1, 2, 3, 4});
        when(storage.content(row)).thenReturn(ResponseEntity.ok().contentType(MediaType.parseMediaType("video/mp4")).body(resource));
        MockMvcBuilders.standaloneSetup(controller).build()
            .perform(get("/video-playback/7").param("ticket", "ticket").header("Range", "bytes=1-3"))
            .andExpect(status().isPartialContent())
            .andExpect(header().string("Accept-Ranges", "bytes"))
            .andExpect(header().string("Content-Range", "bytes 1-3/5"))
            .andExpect(content().bytes(new byte[]{1, 2, 3}));
    }

    @Test void openEndedRangeIsCappedToChunkSizeAndInvalidRangeReturns416() throws Exception {
        var row = Map.<String, Object>of("storage_path", "large.mp4");
        when(tickets.verify(8, "ticket")).thenReturn(new VideoPlaybackTickets.Grant(4, VideoPlaybackTickets.Source.COURSE_LEARNING));
        when(trainings.video(4, 8)).thenReturn(row);
        int total = (int) VideoPlaybackController.MAX_RANGE_CHUNK_BYTES + 1024;
        byte[] payload = new byte[total];
        payload[0] = 7;
        payload[(int) VideoPlaybackController.MAX_RANGE_CHUNK_BYTES - 1] = 9;
        var resource = new ByteArrayResource(payload);
        when(storage.content(row)).thenReturn(ResponseEntity.ok().contentType(MediaType.parseMediaType("video/mp4")).body(resource));
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        long expectedEnd = VideoPlaybackController.MAX_RANGE_CHUNK_BYTES - 1;
        mvc.perform(get("/video-playback/8").param("ticket", "ticket").header("Range", "bytes=0-"))
            .andExpect(status().isPartialContent())
            .andExpect(header().string("Accept-Ranges", "bytes"))
            .andExpect(header().string("Content-Range", "bytes 0-" + expectedEnd + "/" + total))
            .andExpect(header().longValue("Content-Length", VideoPlaybackController.MAX_RANGE_CHUNK_BYTES));
        mvc.perform(get("/video-playback/8").param("ticket", "ticket").header("Range", "bytes=" + total + "-"))
            .andExpect(status().isRequestedRangeNotSatisfiable())
            .andExpect(header().string("Content-Range", "bytes */" + total));
    }

    @Test void persistentStallReportLogsStalledReason() {
        var report = new VideoPlaybackController.PlayerError("opaque-stall", 0, "PLAYBACK_STALLED",
                453.13, 2, 2, true, 1796616000000L, 3.2, false);
        var logs = new BackendLogService(100, 30);
        logs.attach();
        BackendLogContext.begin("/video-playback/7/errors");
        try {
            when(tickets.verify(7, "opaque-stall")).thenReturn(new VideoPlaybackTickets.Grant(4, VideoPlaybackTickets.Source.COURSE_LEARNING));
            when(trainings.video(4, 7)).thenReturn(Map.of("log_owner_id", 9));
            assertEquals(204, controller.playerError(7, report).getStatusCode().value());
            var rows = logs.read(9, 0, "WARN", "player_error", null, 10).entries();
            assertEquals(1, rows.size());
            assertTrue(rows.get(0).message().contains("bufferedAheadSeconds=3.2 paused=false"));
            assertTrue(rows.get(0).message().contains("reason=stalled code=0 detail=PLAYBACK_STALLED position=453.13"));
        } finally {
            BackendLogContext.clear();
            logs.detach();
        }
    }

    @Test void previewAndReviewCheckExistingResourcePermissions() {
        var admin = new AccountIdentity(9, AccountType.ADMIN, 9);
        var learner = new AccountIdentity(42, AccountType.EMPLOYEE, 9);
        when(accounts.requireAdministrator("admin")).thenReturn(admin);
        when(accounts.requireEmployee("learner")).thenReturn(learner);
        when(trainings.get(1, 9)).thenThrow(new IllegalStateException("denied"));
        when(review.video(learner, 1, 2)).thenThrow(new IllegalStateException("denied"));
        assertThrows(IllegalStateException.class, () -> controller.preview(1, 2, "admin"));
        assertThrows(IllegalStateException.class, () -> controller.review(1, 2, "learner"));
        verifyNoInteractions(tickets, storage);
    }
}
