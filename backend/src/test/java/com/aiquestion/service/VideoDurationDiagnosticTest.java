package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

import com.aiquestion.repository.CandidateLearningRepository;
import com.aiquestion.repository.LearningClockRepository;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class VideoDurationDiagnosticTest {
  @Test void delayedFinalSaveCreditsLastTwentySeconds() {
    var repository = mock(CandidateLearningRepository.class);
    var clocks = mock(LearningClockRepository.class);
    when(clocks.findSessionEmployeeId(2L)).thenReturn(List.of(3L));
    when(clocks.lockClock(3L)).thenReturn(List.of(Map.of("video_key", "2:1", "elapsed", 20d, "observed_at_ms", 25000L)));
    when(repository.findAuthorizedVideo(7L, 7L, "token", 1L, false))
        .thenReturn(List.of(Map.of("verified_duration_seconds", 660d, "session_id", 2L, "employee_id", 3L)));
    when(repository.lockVideoProgress(2L, 1L)).thenReturn(List.of(Map.of(
        "position_seconds", 640d, "updated_at_ms", 5000L, "studied_seconds", 640d,
        "last_play_position", 640d, "completed", false, "validation_balance", 0d)));
    var service = new CandidateLearningService(repository, mock(AssessmentRosterService.class),
        new LearningClock(clocks), mock(MaterialLearningService.class),
        mock(TrainingAudienceService.class), mock(TrainingVideoStorage.class));

    var result = service.progress(-7L, 1L, "token", 660d, 660d, true, "diagnostic-final");

    assertEquals(true, result.get("completed"));
    verify(clocks).lockClock(3L);
    verify(clocks).updateVideoClock(3L, "2:1", 0d, 25000L);
    verify(repository).updateVideoProgress(660d, true, 660d, 660d, "diagnostic-final", true, 2L, 1L, 0d, 25000L);
  }
}
