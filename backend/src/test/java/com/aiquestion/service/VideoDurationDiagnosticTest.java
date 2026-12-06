package com.aiquestion.service;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import com.aiquestion.repository.CandidateLearningRepository;
class VideoDurationDiagnosticTest {
 @Test void delayedFinalSaveCreditsLastTwentySeconds() {
  var repository=mock(CandidateLearningRepository.class);
  var audience=mock(TrainingAudienceService.class);
  var clock=mock(LearningClock.class);
  when(repository.findAuthorizedVideo(7L,7L,"token",1L,false)).thenReturn(List.of(new HashMap<>(Map.of("verified_duration_seconds",660d,"session_id",2L,"employee_id",3L))));
  var saved=new HashMap<String,Object>();
  saved.put("position_seconds",640d);saved.put("baseline_position",0d);saved.put("elapsed",660d);
  saved.put("recent_elapsed",20d);saved.put("studied_seconds",640d);saved.put("last_play_position",640d);saved.put("completed",false);
  when(repository.lockVideoProgress(2L,1L)).thenReturn(List.of(saved));
  when(clock.creditVideo(eq(2L),eq(1L),anyDouble(),anyDouble())).thenAnswer(i->i.getArgument(2));
  var service=new CandidateLearningService(repository,mock(AssessmentRosterService.class),clock,mock(MaterialLearningService.class),audience,mock(TrainingVideoStorage.class));
  var result=service.progress(-7L,1L,"token",660d,660d,true,"diagnostic-final");
  assertEquals(true,result.get("completed"));
  verify(clock).creditVideo(2L,1L,20d,20d);
  verify(repository).updateVideoProgress(660d,true,660d,660d,"diagnostic-final",true,2L,1L);
 }
}
