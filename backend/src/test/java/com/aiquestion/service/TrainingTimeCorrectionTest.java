package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.BusinessTime;
import com.aiquestion.repository.DashboardRepository;
import com.aiquestion.repository.TrainingTimeCorrectionRepository;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TrainingTimeCorrectionTest {
    private final TrainingTimeCorrectionRepository schedules = mock(TrainingTimeCorrectionRepository.class);
    private final DashboardRepository dashboard = mock(DashboardRepository.class);
    private final TrainingTimeCorrection service = new TrainingTimeCorrection(schedules, dashboard);
    private final LocalDateTime now = BusinessTime.now().truncatedTo(ChronoUnit.SECONDS);
    private final LocalDateTime start = now.minusDays(2);
    private final LocalDateTime end = now.plusDays(2);
    private final Map<String,Object> row = new LinkedHashMap<>();

    @BeforeEach void training() {
        row.putAll(Map.of("id", 1L, "name", "电工培训", "startAt", start, "endAt", end));
        when(schedules.schedule(1, 2)).thenReturn(row);
    }

    private static long epoch(LocalDateTime date) {
        return date.atZone(BusinessTime.ZONE).toInstant().toEpochMilli();
    }

    private void exam() {
        row.putAll(Map.of("assessmentId", 3L, "ownedExamId", 3L, "examStartMillis", epoch(start),
            "examEndMillis", epoch(end), "examStatus", "STARTED", "durationMinutes", 60));
        when(schedules.linkedTrainings(3)).thenReturn(List.of(link(1), link(4)));
    }

    private Map<String,Object> link(long id) {
        return Map.of("id", id, "name", "培训" + id, "ownerId", 2L, "endAt", end);
    }

    @Test void rejectsInvalidAndSubmillisecondIntervalsAndNoOp() {
        assertThrows(BusinessException.class, () -> service.apply(1,2,start,null,false));
        assertThrows(BusinessException.class, () -> service.apply(1,2,start,start.plusNanos(1),false));
        assertThrows(BusinessException.class, () -> service.apply(1,2,start,end,false));
        assertThrows(BusinessException.class, () -> service.apply(1,2,start,end,true));
        assertThrows(BusinessException.class, () -> service.apply(1,2,start,end.withYear(2040),true));
        assertThrows(BusinessException.class, () -> service.apply(1,2,start.withYear(999),end,false));
        verify(schedules, never()).updateTraining(anyLong(),anyLong(),any(),any());
    }

    @Test void rejectsFutureStartWithHistoricalActivity() {
        when(schedules.hasHistory(1,null,true)).thenReturn(true);
        assertThrows(BusinessException.class, () -> service.apply(1,2,now.plusHours(1),end,false));
        verify(schedules, never()).updateTraining(anyLong(),anyLong(),any(),any());
    }

    @Test void pastDeadlinePreviewMatchesExecutionAndKeepsExamSchedule() {
        exam();
        when(dashboard.rows(2,Map.of("trainingId",1L))).thenReturn(List.of(
            Map.of("sessionId",12L,"totalUnits",2L,"completedUnits",1L),
            Map.of("sessionId",13L,"confirmedAt",now,"attemptStatus","PENDING_REVIEW")));
        var cutoff = now.minusHours(1);
        var preview = service.preview(1,2,start,cutoff,false);
        assertEquals(true,preview.get("pastDeadline"));
        assertEquals(0,preview.get("overdueBefore"));
        assertEquals(1,preview.get("overdueAfter"));
        assertEquals(1,preview.get("newlyOverdue"));
        assertEquals(1,preview.get("ongoingLearners"));
        assertEquals(end,((Map<?,?>)preview.get("after")).get("examEndAt"));
        verify(schedules,never()).updateTraining(anyLong(),anyLong(),any(),any());
        assertEquals(preview,service.apply(1,2,start,cutoff,false));
        verify(schedules).updateTraining(1,2,start,cutoff);
        verify(schedules,never()).updateExam(anyLong(),anyLong(),anyLong(),anyLong(),any());
    }

    @Test void synchronizingListsSharedTrainingsAndUsesTheirOwnLearningDeadline() {
        exam();
        when(dashboard.rows(2,Map.of("trainingId",4L))).thenReturn(List.of(
            Map.of("sessionId",12L,"attemptStatus","PENDING_REVIEW"),
            Map.of("sessionId",13L,"confirmedAt",now,"attemptStatus","SUBMITTED","passed",false)));
        var cutoff = now.minusHours(1);
        var impact = service.apply(1,2,start,cutoff,true);
        assertEquals(1,impact.get("newlyOverdue"));
        assertEquals(List.of(Map.of("id",1L,"name","培训1"), Map.of("id",4L,"name","培训4")),
            impact.get("affectedTrainings"));
        verify(schedules).updateExam(3,2,epoch(start),epoch(cutoff),"ENDED");
    }

    @Test void preservesDisabledExamAndRejectsCrossOwnerSync() {
        exam();
        row.put("examStatus","DISABLED");
        service.apply(1,2,start,end.plusDays(1),true);
        verify(schedules).updateExam(3,2,epoch(start),epoch(end.plusDays(1)),"DISABLED");
        when(schedules.linkedTrainings(3)).thenReturn(List.of(link(1),
            Map.of("id",4L,"ownerId",999L,"name","其他企业")));
        assertThrows(BusinessException.class, () -> service.preview(1,2,start,end.plusDays(1),true));
    }

    @Test void protectsRemainingAnswerTimeAndIgnoresExpiredAttemptTimers() {
        exam();
        when(schedules.linkedTrainings(3)).thenReturn(List.of(link(1)));
        when(schedules.openAttemptStarts(3)).thenReturn(List.of(epoch(now.minusMinutes(20)),epoch(now.minusHours(2))));
        assertThrows(BusinessException.class, () -> service.apply(1,2,start,now.plusMinutes(5),true));
        assertThrows(BusinessException.class, () -> service.apply(1,2,start,now.minusMinutes(1),false));
        var impact = service.apply(1,2,start,now.plusHours(1),true);
        assertEquals(1,impact.get("ongoingAttempts"));
        verify(schedules).updateExam(3,2,epoch(start),epoch(now.plusHours(1)),"STARTED");
    }
}
