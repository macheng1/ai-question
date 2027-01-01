package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.BusinessTime;
import com.aiquestion.repository.TrainingCorrectionRepository;
import com.aiquestion.repository.TrainingExamTransferRepository;
import com.aiquestion.repository.TrainingRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TrainingExamTransferServiceTest {
    private final TrainingExamTransferRepository transfers = mock(TrainingExamTransferRepository.class);
    private final TrainingCorrectionRepository operations = mock(TrainingCorrectionRepository.class);
    private final TrainingRepository trainings = mock(TrainingRepository.class);
    private final PublicExamService exams = mock(PublicExamService.class);
    private final TrainingExamTransferService service = new TrainingExamTransferService(transfers, operations, trainings,
            mock(TrainingAudienceService.class), mock(AssessmentRosterService.class), exams, new ObjectMapper());
    private final TrainingExamTransferService.Selection selection = new TrainingExamTransferService.Selection(4, 11);

    @BeforeEach
    void setupTransfer() {
        var now = BusinessTime.now().truncatedTo(ChronoUnit.SECONDS);
        var source = Map.<String,Object>of("created_by", 1L, "version", 2, "name", "原培训", "publication_status", "PUBLISHED", "assessment_id", 8L);
        var target = Map.<String,Object>of("created_by", 1L, "version", 1, "name", "新培训", "publication_status", "PUBLISHED",
                "start_at", now.minusDays(1), "end_at", now.plusDays(1));
        when(trainings.findById(eq(4L), anyBoolean())).thenReturn(List.of(source));
        when(trainings.findById(eq(11L), anyBoolean())).thenReturn(List.of(target));
        when(trainings.countAssessmentReferences(8L)).thenReturn(List.of(1));
        when(transfers.exam(8, 1)).thenReturn(Map.of("name", "培训考试", "paper_id", 3L, "training_managed", true));
        when(transfers.targetEmployees(11)).thenReturn(List.of(20L));
        when(transfers.historicalEmployees(8, 1)).thenReturn(List.of(10L));
        when(transfers.attempts(8, 4)).thenReturn(List.of(Map.of("id", 19L, "employee_id", 10L, "status", "PENDING_REVIEW")));
        doAnswer(call -> {
            when(transfers.lockOperation(1, call.getArgument(0))).thenReturn(Map.of(
                    "request_json", call.getArgument(7), "impact_json", call.getArgument(8), "expires_at", call.getArgument(9)));
            return null;
        }).when(operations).insert(anyString(), eq(1L), eq(4L), anyString(), eq(2), eq("EXAM_MOVE"), anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    void previewBlocksActiveAttempts() {
        when(transfers.attempts(8, 4)).thenReturn(List.of(Map.of("id", 19L, "employee_id", 10L, "status", "IN_PROGRESS")));
        var preview = service.preview(1, selection);
        assertNull(preview.id());
        assertEquals(1, preview.impact().activeAttempts());
        assertEquals(19L, preview.impact().blockingAttempts().get(0).attemptId());
        assertFalse(preview.impact().blockers().isEmpty());
        verifyNoInteractions(operations);
    }

    @Test
    void executionRejectsChangedRosterAndIncorrectConfirmation() {
        var preview = service.preview(1, selection);
        assertThrows(BusinessException.class, () -> service.execute(1, preview.id(), "迁移"));
        // Same size but a different learner must also invalidate confirmation.
        when(transfers.targetEmployees(11)).thenReturn(List.of(21L));
        assertThrows(BusinessException.class, () -> service.execute(1, preview.id(), preview.confirmation()));
        verify(transfers, never()).detach(anyLong(), anyLong(), anyLong());
    }

    @Test
    void reusesExamAndPreservesPendingReview() {
        var preview = service.preview(1, selection);
        assertEquals(1, preview.impact().pendingReview());
        assertEquals(1, preview.impact().addedEmployees());
        when(transfers.detach(1, 4, 8)).thenReturn(1);
        when(transfers.attach(1, 11, 8, null)).thenReturn(1);
        when(transfers.addHistoricalAudience(1, 4, 11, 8)).thenReturn(1);

        var result = service.execute(1, preview.id(), preview.confirmation());

        assertEquals(preview.impact(), result.impact());
        var order = inOrder(transfers, operations);
        order.verify(transfers).detach(1, 4, 8);
        order.verify(transfers).attach(1, 11, 8, null);
        order.verify(transfers).keepSourceSessions(4, 8);
        order.verify(transfers).linkTargetSessions(11, 8);
        order.verify(transfers).addHistoricalAudience(1, 4, 11, 8);
        order.verify(transfers).schedule(eq(1L), eq(8L), anyLong(), anyLong(), eq("STARTED"));
        order.verify(operations).complete(eq(preview.id()), anyString());
    }

    @Test
    void previewAndExecutionBlockWhileHrCallbackIsQueued() {
        var callback = Map.<String,Object>of("id", 90L, "employee_id", 10L, "status", "PROCESSING");
        when(transfers.callbacks(1, 4, 11, 8, false)).thenReturn(List.of(callback), List.of());
        var blocked = service.preview(1, selection);
        assertNull(blocked.id());
        assertEquals(List.of(new TrainingExamTransferService.CallbackBlocker(90, 10, "PROCESSING")), blocked.impact().blockingCallbacks());

        var ready = service.preview(1, selection);
        when(transfers.callbacks(1, 4, 11, 8, true)).thenReturn(List.of(callback));
        assertThrows(BusinessException.class, () -> service.execute(1, ready.id(), ready.confirmation()));
        verify(transfers, never()).detach(anyLong(), anyLong(), anyLong());
    }

    @Test
    void settlementGradesOnlyExpiredOpenAttempts() {
        when(transfers.attempts(8, 4)).thenReturn(List.of(
                Map.of("id", 19L, "status", "IN_PROGRESS", "expired", true),
                Map.of("id", 20L, "status", "IN_PROGRESS", "expired", false),
                Map.of("id", 21L, "status", "SUBMITTED", "expired", false)));
        assertEquals(1, service.settleExpiredAttempts(1, 4, 8));
        verify(exams).finishOpenTaskAttempts(List.of(19L));
        verifyNoMoreInteractions(exams);
    }
}
