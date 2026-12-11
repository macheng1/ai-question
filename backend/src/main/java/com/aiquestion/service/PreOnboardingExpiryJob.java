package com.aiquestion.service;

import com.aiquestion.repository.PreOnboardingResultRepository;
import com.aiquestion.repository.RepositoryRows;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 按学员分页补查已分配培训中已截止的考试，服务重启后仍能处理错过的截止时间。 */
@Component
public class PreOnboardingExpiryJob {
  private final PreOnboardingResultRepository persistence;
  private final PreOnboardingResultService results;

  public PreOnboardingExpiryJob(PreOnboardingResultRepository persistence, PreOnboardingResultService results) {
    this.persistence = persistence;
    this.results = results;
  }

  @Scheduled(fixedDelayString = "${integration.pre-onboarding.callback-interval-ms:60000}")
  public void reconcile() {
    long afterEmployee = 0;
    int pageSize = 100;
    while (true) {
      var page = persistence.findExpiredCandidates(afterEmployee, pageSize);
      for (var row : page) {
        afterEmployee = RepositoryRows.longValue(row, "employeeId");
        results.evaluate(afterEmployee, RepositoryRows.longValue(row, "taskId"), "deadline");
      }
      if (page.size() < pageSize) return;
    }
  }
}
