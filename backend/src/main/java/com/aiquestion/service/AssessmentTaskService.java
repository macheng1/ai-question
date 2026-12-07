package com.aiquestion.service;

import com.aiquestion.common.*;
import com.aiquestion.domain.AssessmentTask;
import com.aiquestion.repository.AssessmentTaskRepository;
import com.aiquestion.repository.TestPaperRepository;
import com.aiquestion.security.ManagementAccess;
import java.time.LocalDateTime;
import java.util.Map;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
/**
 * 后端业务组件。
 *
 * @author aiquestion
 */
public class AssessmentTaskService {
  private final AssessmentTaskRepository repository;
  private final TestPaperRepository paperRepository;
  @org.springframework.beans.factory.annotation.Autowired private AssessmentRosterService roster;

  public AssessmentTaskService(AssessmentTaskRepository r, TestPaperRepository p) {
    repository = r;
    paperRepository = p;
  }

  public PageResult<AssessmentTask> page(PageQuery q, LocalDateTime startAt, LocalDateTime endAt) {
    return PageResult.of(
        repository.findPage(q, startAt, endAt), repository.count(q, startAt, endAt), q);
  }

  public AssessmentTask get(Long id) {
    var t = repository.findById(id);
    if (t == null || !ManagementAccess.userId().equals(t.getCreatedBy())) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "考试任务不存在");
    }
    if (roster != null) t.setCandidateScope(roster.hasTraining(id) ? "TRAINING" : "ALL");
    return t;
  }

  /** 定时同步过期考试落库；查询展示层已按 end_at 实时计算 ENDED，避免在读写请求里触发全表 UPDATE。 */
  @Scheduled(fixedDelayString = "${aiquestion.assessment.status-sync-delay-ms:30000}")
  public void syncExpiredStatuses() {
    repository.markExpiredAsEnded();
  }

  @org.springframework.transaction.annotation.Transactional
  public AssessmentTask create(
      String name,
      Long paperId,
      LocalDateTime start,
      LocalDateTime end,
      Integer duration,
      Boolean retake,
      Integer max,
      Boolean sq,
      Boolean so,
      Boolean show) {
    var paper = paperRepository.findById(paperId);
    if (paper == null || !ManagementAccess.userId().equals(paper.getCreatedBy())) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "试卷不存在");
    }
    validateTime(start, end);
    var t = new AssessmentTask();
    t.setCreatedBy(ManagementAccess.userId());
    apply(t, name, paperId, start, end, duration, retake, max, sq, so, show);
    t.setStatus(statusForTime(start, end));
    repository.insert(t);
    return get(t.getId());
  }

  @org.springframework.transaction.annotation.Transactional
  public AssessmentTask update(
      Long id,
      String name,
      LocalDateTime start,
      LocalDateTime end,
      Integer duration,
      Boolean retake,
      Integer max,
      Boolean sq,
      Boolean so,
      Boolean show) {
    roster.lockTask(id);
    var t = get(id);
    validateTime(start, end);
    apply(t, name, t.getPaperId(), start, end, duration, retake, max, sq, so, show);
    if (!"DISABLED".equals(t.getStatus())) {
      t.setStatus(statusForTime(start, end));
    }
    repository.update(t);
    return get(id);
  }

  private void apply(
      AssessmentTask t,
      String name,
      Long paperId,
      LocalDateTime start,
      LocalDateTime end,
      Integer duration,
      Boolean retake,
      Integer max,
      Boolean sq,
      Boolean so,
      Boolean show) {
    t.setName(name);
    t.setPaperId(paperId);
    t.setStartAt(start);
    t.setEndAt(end);
    t.setDurationMinutes(duration == null ? 30 : duration);
    t.setCandidateScope("ALL");
    t.setAllowRetake(Boolean.TRUE.equals(retake));
    t.setMaxAttempts(max == null ? 1 : Math.max(1, max));
    t.setShuffleQuestions(Boolean.TRUE.equals(sq));
    t.setShuffleOptions(Boolean.TRUE.equals(so));
    t.setShowResultImmediately(show == null || show);
  }

  private void validateTime(LocalDateTime start, LocalDateTime end) {
    if (start == null || end == null || !end.isAfter(start)) {
      throw new BusinessException(ErrorCode.BAD_REQUEST, "结束时间必须晚于开始时间");
    }
  }

  private String statusForTime(LocalDateTime start, LocalDateTime end) {
    LocalDateTime now = com.aiquestion.common.BusinessTime.now();
    if (!now.isBefore(end)) {
      return "ENDED";
    }
    if (now.isBefore(start)) {
      return "PUBLISHED";
    }
    return "STARTED";
  }

  @org.springframework.transaction.annotation.Transactional(
      isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
  public AssessmentTask updateStatus(Long id, String status) {
    if (roster != null) roster.lockTask(id);
    get(id);
    if (status == null || !status.matches("DRAFT|PUBLISHED|STARTED|ENDED|DISABLED")) {
      throw new BusinessException(ErrorCode.BAD_REQUEST, "考试任务状态不合法");
    }
    repository.updateStatus(id, status);
    return get(id);
  }

  public Map<String, Object> statistics(Long id, boolean includeRetake) {
    get(id);
    return repository.statistics(id, includeRetake);
  }

  public java.util.List<Map<String, Object>> records(Long id, boolean includeRetake) {
    get(id);
    return repository.records(id, includeRetake);
  }

  public Map<String, Object> statisticsDetail(Long id, boolean includeRetake) {
    var task = get(id);
    var result = new java.util.LinkedHashMap<String, Object>();
    result.put("task", task);
    result.put("overview", repository.statisticsOverview(id, includeRetake));
    result.put("scoreDistribution", repository.scoreDistribution(id, includeRetake));
    result.put("passDistribution", repository.passDistribution(id, includeRetake));
    result.put("submissionTrend", repository.submissionTrend(id, includeRetake));
    result.put("typeScore", repository.typeScore(id, includeRetake));
    result.put("difficultQuestions", repository.difficultQuestions(id, includeRetake));
    return result;
  }

  public java.util.List<Map<String, Object>> roster(Long id) {
    get(id);
    return roster.roster(id);
  }

  @org.springframework.transaction.annotation.Transactional(
      isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
  public void delete(Long id) {
    if (roster != null) roster.lockTask(id);
    get(id);
    if (repository.countTrainingReferences(id) > 0)
      throw new BusinessException(ErrorCode.BAD_REQUEST, "该考试已关联培训，请先解除关联");
    if (repository.deleteById(id) == 0) {
      throw new BusinessException(ErrorCode.NOT_FOUND, "考试任务不存在");
    }
  }
}
