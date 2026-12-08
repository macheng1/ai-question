package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aiquestion.repository.LearningClockRepository;
import java.util.*;
import org.junit.jupiter.api.Test;

class LearningClockTest {

  private LearningClockRepository repository(Object videoKey, double carry, double clockElapsed) {
    var repository = mock(LearningClockRepository.class);
    when(repository.findSessionEmployeeId(2L)).thenReturn(List.of(3L));
    var row = new HashMap<String, Object>();
    row.put("video_key", videoKey);
    row.put("video_carry_seconds", carry);
    row.put("elapsed", clockElapsed);
    row.put("observed_at_ms", 25000L);
    when(repository.lockClock(3L)).thenReturn(List.of(row));
    return repository;
  }

  // Resume after pause: the zero-progress refresh arrived late, so the next report covers more
  // playback than the server window. The verifiable part must still count instead of zero.
  @Test void slowResumeRefreshStillCreditsVerifiableTime() {
    var repository = repository("2:1", 0, 1.5);
    var clock = new LearningClock(repository);
    assertEquals(1.5, clock.creditVideo(2L, 1L, 4, 1.5), 0.001);
    verify(repository).updateVideoClock(3L, "2:1", 0, 25000L);
  }

  @Test void seekNeverEarnsMoreThanServerTime() {
    var repository = repository("2:1", 0, 0.2);
    var clock = new LearningClock(repository);
    assertEquals(0.2, clock.creditVideo(2L, 1L, 86, 600), 0.001);
  }

  @Test void sharedClockStillLimitsOtherSources() {
    var repository = repository("2:9", 50, 0.5);
    var clock = new LearningClock(repository);
    // Another video's carry is not usable and the employee clock caps the window.
    assertEquals(0.5, clock.creditVideo(2L, 1L, 2, 10), 0.001);
    verify(repository).updateVideoClock(3L, "2:1", 0, 25000L);
  }

  @Test void sameVideoCarryCoversDelayAndKeepsRemainder() {
    var repository = repository("2:1", 3, 1);
    var clock = new LearningClock(repository);
    assertEquals(2, clock.creditVideo(2L, 1L, 2, 1), 0.001);
    verify(repository).updateVideoClock(3L, "2:1", 2, 25000L);
  }

  @Test void zeroProgressResetsCarryWithoutCredit() {
    var repository = repository("2:1", 30, 600);
    var clock = new LearningClock(repository);
    assertEquals(0, clock.creditVideo(2L, 1L, 0, 600), 0.001);
    assertEquals(0, clock.creditVideo(2L, 1L, Double.NaN, 600), 0.001);
    verify(repository, times(2)).updateVideoClock(3L, "2:1", 0, 25000L);
  }
  @Test void validationUsesOnlyTheActiveVideoAndRequiresInitialization() {
    var clock=new LearningClock(repository("2:9",120,600));
    assertThrows(com.aiquestion.common.BusinessException.class,()->clock.validateVideoAdvance(2,1,100,600,null));
    assertThrows(com.aiquestion.common.BusinessException.class,()->clock.validateVideoAdvance(2,1,100,600,120d));
    assertEquals(0,clock.validateVideoAdvance(2,1,0,600,null));
  }

  @Test void validationBalanceAbsorbsJitterWithoutGrantingPerRequestBonus() {
    var clock=new LearningClock(repository("2:1",0,4));
    double balance=clock.validateVideoAdvance(2,1,2,4,0d);
    assertEquals(2,balance);
    var fast=new LearningClock(repository("2:1",2,0));
    balance=fast.validateVideoAdvance(2,1,4,0,balance);
    assertEquals(-2,balance);
    double debt=balance;
    assertThrows(com.aiquestion.common.BusinessException.class,()->fast.validateVideoAdvance(2,1,2,0,debt));
    assertEquals(-2,fast.validateVideoAdvance(2,1,0,0,debt));
    assertEquals(-2,new LearningClock(repository("2:1",0,2)).validateVideoAdvance(2,1,2,2,debt));
  }

  @Test void validationWindowAndBalanceAreBoundedAndPauseDropsOnlyPositiveCredit() {
    var clock=new LearningClock(repository("2:1",0,600));
    assertThrows(com.aiquestion.common.BusinessException.class,()->clock.validateVideoAdvance(2,1,600,600,0d));
    assertEquals(118,clock.validateVideoAdvance(2,1,2,600,0d));
    assertEquals(120,clock.validateVideoAdvance(2,1,2,600,120d));
    assertEquals(0,clock.validateVideoAdvance(2,1,0,600,120d));
    assertEquals(-1,clock.validateVideoAdvance(2,1,0,600,-1d));
  }
}
