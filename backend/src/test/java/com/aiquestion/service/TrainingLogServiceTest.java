package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.*;
import org.junit.jupiter.api.Test;
import com.aiquestion.repository.TrainingLogRepository;

class TrainingLogServiceTest {
  @Test
  void historicalSecondsContributeOnlyToTotalsAndNeverReplaceCurrentVideoProgress() {
    TrainingLogRepository jdbc = mock(TrainingLogRepository.class);
    Map<String, Object> session = new HashMap<>(Map.of("id", 1L, "recoveredSeconds", 20.5d));
    when(jdbc.findLearningSessions(23L)).thenReturn(List.of(session));
    when(jdbc.findTrainingVideos(23L)).thenReturn(List.of(Map.of("id", 90L, "title", "新视频")));
    when(jdbc.findVideoProgressBySessions(23L, List.of(1L))).thenReturn(List.of(
        Map.of("sessionId", 1L, "videoId", 90L, "optional", true, "studiedSeconds", 3d, "completed", false)));
    TrainingLogService service = new TrainingLogService(jdbc, mock(TrainingService.class));
    var row = service.list(23L, 1L).get(0);
    assertEquals(23.5d, row.get("studiedSeconds"));
    assertEquals(false, row.get("completed"));
    var video = (Map<?, ?>) ((List<?>) row.get("materials")).get(0);
    assertEquals(3d, video.get("studiedSeconds"));
    assertEquals(false, video.get("completed"));
    session.put("completedAt", java.time.LocalDateTime.now());
    var completed = service.list(23L, 1L).get(0);
    assertEquals(true, completed.get("completed"));
    assertEquals(23.5d, completed.get("studiedSeconds"));
  }

  @Test
  void materialFreeTrainingNeedsExplicitCompletionInManagementLog() {
    TrainingLogRepository jdbc = mock(TrainingLogRepository.class);
    TrainingService trainings = mock(TrainingService.class);
    Map<String, Object> session = new HashMap<>();
    session.put("id", 1L);
    session.put("name", "张明");
    session.put("phone", "13900001001");
    when(jdbc.findLearningSessions(23L)).thenReturn(List.of(session));
    TrainingLogService service = new TrainingLogService(jdbc, trainings);
    assertEquals(false, service.list(23L, 1L).get(0).get("completed"));
    session.put("completedAt", java.time.LocalDateTime.now());
    assertEquals(true, service.list(23L, 1L).get(0).get("completed"));
  }
}
