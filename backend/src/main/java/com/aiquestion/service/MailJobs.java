package com.aiquestion.service;

import com.aiquestion.common.*;
import com.aiquestion.integration.TrainingReminderMailer;
import com.aiquestion.repository.AccountRepository;
import com.aiquestion.repository.MailJobRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.concurrent.*;
import org.slf4j.MDC;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class MailJobs {
  public enum Kind { TRAINING, NOTIFY, FORWARD }
  public record Command(Kind kind, String scope, Long trainingId,
                        TrainingReminderService.SendRequest reminder, RosterMailService.Selection selection) {}
  public record Status(String state, Object result, String error) {}
  private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(MailJobs.class);
  private final MailJobRepository jobs;
  private final AccountRepository accounts;
  private final TrainingReminderMailer mailer;
  private final TrainingReminderService training;
  private final RosterMailService roster;
  private final ObjectMapper json;
  private final ExecutorService workers = Executors.newFixedThreadPool(2);
  private final Semaphore slots = new Semaphore(2);

  public MailJobs(MailJobRepository jobs, AccountRepository accounts, TrainingReminderMailer mailer,
                  TrainingReminderService training, RosterMailService roster, ObjectMapper json) {
    this.jobs = jobs;
    this.accounts = accounts;
    this.mailer = mailer;
    this.training = training;
    this.roster = roster;
    this.json = json;
  }

  // 请求编号和勾选顺序不影响同一批次的识别。保留原始载荷供发送前校验。
  private String activeKey(Command cmd) throws java.io.IOException {
    Object target;
    if (cmd.kind() == Kind.TRAINING) {
      var ids = cmd.reminder().employeeIds();
      if (ids == null || ids.isEmpty() || ids.size() > 50 || ids.stream().anyMatch(Objects::isNull))
        throw new BusinessException(ErrorCode.BAD_REQUEST, "每次请选择 1 至 50 位员工");
      target = List.of(cmd.kind(), cmd.trainingId(), new TreeSet<>(ids));
    } else {
      var selection = cmd.selection();
      var addresses = new TreeSet<String>();
      if (cmd.kind() == Kind.FORWARD && selection.recipients() != null)
        for (String email : selection.recipients())
          if (email != null) addresses.add(email.trim().toLowerCase(Locale.ROOT));
      if (selection.records().stream().anyMatch(Objects::isNull))
        throw new BusinessException(ErrorCode.BAD_REQUEST, "请检查所选名单");
      var parts = new ArrayList<Object>(List.of(cmd.kind(), cmd.scope(), new TreeSet<>(selection.records()), addresses));
      // 仅未完成名单附件的推送时间随邀请日期范围变化，其他任务保留原去重规则。
      if (cmd.kind() == Kind.FORWARD && "incomplete".equals(cmd.scope())
          && (selection.inviteStart() != null || selection.inviteEnd() != null)) {
        parts.add(Objects.toString(selection.inviteStart(), ""));
        parts.add(Objects.toString(selection.inviteEnd(), ""));
      }
      target = parts;
    }
    return cn.hutool.crypto.digest.DigestUtil.sha256Hex(json.writeValueAsBytes(target));
  }

  public Status submit(long owner, String id, Command cmd) throws Exception {
    if (cmd.kind() == null || (cmd.kind() == Kind.TRAINING
        ? cmd.trainingId() == null || cmd.reminder() == null || !id.equals(cmd.reminder().requestId())
        : !RosterMailService.supports(cmd.scope()) || cmd.selection() == null
          || cmd.selection().records() == null || cmd.selection().records().isEmpty()))
      throw new BusinessException(ErrorCode.BAD_REQUEST, "请检查邮件任务和所选名单");
    String origin = cmd.kind() == Kind.FORWARD ? "" : mailer.requireConfigured();
    if (origin.length() > 512) throw new BusinessException(ErrorCode.BAD_REQUEST);
    String key = activeKey(cmd);
    try {
      jobs.enqueue(owner, id, Objects.toString(TraceContext.get(), id), origin,
          json.writeValueAsString(cmd), key, System.currentTimeMillis());
    } catch (DuplicateKeyException duplicate) {
      var existing = jobs.status(owner, id);
      if (existing == null)
        throw new BusinessException(ErrorCode.BAD_REQUEST, "相同的邮件任务已在处理中，请勿重复提交");
      if (!key.equals(existing.get("requestKey")))
        throw new BusinessException(ErrorCode.BAD_REQUEST, "任务编号与所选名单不匹配，请刷新名单后重新提交");
      return status(existing);
    }
    return new Status("QUEUED", null, null);
  }

  public Status status(long owner, String id) throws Exception {
    var row = jobs.status(owner, id);
    if (row == null) throw new BusinessException(ErrorCode.NOT_FOUND, "邮件任务不存在或已过期");
    return status(row);
  }

  private Status status(Map<String,Object> row) throws java.io.IOException {
    String state = (String) row.get("state");
    String outcome = (String) row.get("outcome");
    return new Status(state, "DONE".equals(state) ? json.readTree(outcome) : null,
        "UNKNOWN".equals(state) ? "发送中断，请核对邮件日志，避免重复发送" : "FAILED".equals(state) ? outcome : null);
  }

  @Scheduled(fixedDelay = 1000)
  public void dispatch() {
    while (slots.tryAcquire()) {
      boolean started = false;
      try {
        var row = jobs.next();
        if (row == null) return;
        long owner = ((Number) row.get("ownerId")).longValue();
        String id = (String) row.get("jobId");
        if (jobs.claim(owner, id, System.currentTimeMillis()) != 1) return;
        workers.execute(() -> {
          try { run(owner, id, row); }
          finally { slots.release(); }
        });
        started = true;
      } finally {
        if (!started) slots.release();
      }
    }
  }

  // 由实际发送进度驱动，避免独立定时器给卡死的任务持续续期。
  Runnable heartbeat(long owner, String id, java.util.function.LongSupplier clock) {
    return new Runnable() {
      private long nextUpdate;
      public void run() {
        long now = clock.getAsLong();
        if (now < nextUpdate) return;
        if (jobs.heartbeat(owner, id, now) != 1)
          throw new IllegalStateException("邮件任务已停止，取消后续投递");
        nextUpdate = now + TimeUnit.MINUTES.toMillis(1);
      }
    };
  }

  private void run(long owner, String id, Map<String,Object> row) {
    try (var trace = MDC.putCloseable(TraceContext.KEY, (String) row.get("traceId"));
         var context = BackendLogContext.forOwner(owner)) {
      String state, outcome;
      try {
        if (!accounts.countActiveAdministrator(owner).equals(List.of(1)))
          throw new BusinessException(ErrorCode.FORBIDDEN);
        Command cmd = json.readValue((String) row.get("payload"), Command.class);
        log.info("mail event=job id={} kind={} phase=start", id, cmd.kind());
        Object result = mailer.inBatch((String) row.get("origin"),
            heartbeat(owner, id, System::currentTimeMillis), () -> switch (cmd.kind()) {
          case TRAINING -> training.send(cmd.trainingId(), owner, cmd.reminder());
          case NOTIFY -> roster.notifyLearners(cmd.scope(), owner, cmd.selection());
          case FORWARD -> roster.email(cmd.scope(), owner, cmd.selection());
        });
        outcome = json.writeValueAsString(result);
        state = "DONE";
      } catch (BusinessException e) {
        outcome = e.getMessage();
        state = "FAILED";
      } catch (Exception e) {
        log.error("mail event=job id={} error={}", id, e.getClass().getSimpleName());
        outcome = null;
        state = "UNKNOWN";
      }
      if (jobs.finish(owner, id, state, outcome, System.currentTimeMillis()) == 1)
        log.info("mail event=job id={} state={}", id, state);
      else log.warn("mail event=job id={} state=alreadyStopped", id);
    }
  }

  @Scheduled(fixedDelay = 600000)
  public void clean() {
    long now = System.currentTimeMillis();
    jobs.interruptStale(now, now - TimeUnit.HOURS.toMillis(6));
    jobs.purge(now - TimeUnit.DAYS.toMillis(1));
  }

  @jakarta.annotation.PreDestroy
  void stop() { workers.shutdown(); }
}
