package com.aiquestion.service;

import com.aiquestion.repository.LearningClockRepository;

/**
 * 同一员工跨页面、视频和学习会话共用计时上限；调用方必须位于事务内。
 */
@org.springframework.stereotype.Service()
public class LearningClock {

    public double credit(long session, double requested) {
        long employeeId = com.aiquestion.repository.RepositoryRows.one(persistence.findSessionEmployeeId(session));
        persistence.initializeClock(employeeId);
        var row = com.aiquestion.repository.RepositoryRows.one(persistence.lockClock(employeeId));
        double elapsed = ((Number) row.get("elapsed")).doubleValue();
        persistence.touchClock(employeeId);
        return Math.min(Math.max(0, requested), Math.min(15, elapsed));
    }

    /**
     * Keep transport-delay time only for the same video, under the employee's shared row lock.
     * credited_at remains the last observation time: switching sources cannot spend old carry.
     * No per-request time bonus is granted, and idle/zero-progress reports reset the carry.
     * Credit is partial: a report that advances further than the verifiable server time still
     * earns that verifiable time instead of zero, so the total never exceeds real elapsed time.
     */
    public double creditVideo(long session, long video, double requested, double videoElapsed) {
        long employeeId = com.aiquestion.repository.RepositoryRows.one(persistence.findSessionEmployeeId(session));
        persistence.initializeClock(employeeId);
        var row = com.aiquestion.repository.RepositoryRows.one(persistence.lockClock(employeeId));
        String key = session + ":" + video;
        boolean sameVideo = key.equals(row.get("video_key"));
        double carry = sameVideo && row.get("video_carry_seconds") instanceof Number n ? n.doubleValue() : 0;
        double elapsed = Math.max(0, ((Number) row.get("elapsed")).doubleValue());
        double window = Math.max(0, videoElapsed);
        boolean advancing = Double.isFinite(requested) && requested > 0;
        // 取员工计时和本视频保存间隔的较小值，防止把其他内容的学习时间算进来。
        // 同一视频延迟到达的进度，可以使用此前保留的时间补记。
        double available = Math.min(elapsed, window) + carry;
        double credited = advancing ? Math.min(requested, available) : 0;
        // Two minutes covers the player's bounded timeout/retry queue; this is not idle credit.
        double remaining = advancing && sameVideo ? Math.min(120, Math.max(0, available - credited)) : 0;
        persistence.updateVideoClock(employeeId, key, remaining, ((Number) row.get("observed_at_ms")).longValue());
        if (advancing && requested - credited > SHORT_CREDIT_LOG_SECONDS)
            log.info("learning event=video_credit_short employee={} video={} requested={} credited={} window={} clockElapsed={} carry={}",
                    employeeId, key, round(requested), round(credited), round(window), round(elapsed), round(carry));
        return credited;
    }

    public record VideoProgressAccounting(double balance, double credited, long observedAtMs) {}

    /**
     * Validate video advancement and credit effective study time under a single employee clock lock.
     */
    public VideoProgressAccounting recordVideoProgress(long session, long video, double requested,
                                                       long progressUpdatedAtMs, Double savedBalance) {
        long employeeId = com.aiquestion.repository.RepositoryRows.one(persistence.findSessionEmployeeId(session));
        persistence.initializeClock(employeeId);
        var row = com.aiquestion.repository.RepositoryRows.one(persistence.lockClock(employeeId));
        String key = session + ":" + video;
        boolean sameVideo = key.equals(row.get("video_key"));
        double elapsed = Math.max(0, ((Number) row.get("elapsed")).doubleValue());
        // initializeClock already holds the employee lock. The progress row is locked by our caller.
        long observedAtMs = ((Number) row.get("observed_at_ms")).longValue();
        double window = Math.max(0, observedAtMs - progressUpdatedAtMs) / 1000.0;
        double balance = computeValidatedBalance(requested, elapsed, window, savedBalance, key, row.get("video_key"));
        double carry = sameVideo && row.get("video_carry_seconds") instanceof Number n ? n.doubleValue() : 0;
        boolean advancing = Double.isFinite(requested) && requested > 0;
        double available = Math.min(elapsed, window) + carry;
        double credited = advancing ? Math.min(requested, available) : 0;
        double remaining = advancing && sameVideo ? Math.min(120, Math.max(0, available - credited)) : 0;
        persistence.updateVideoClock(employeeId, key, remaining, observedAtMs);
        if (advancing && requested - credited > SHORT_CREDIT_LOG_SECONDS)
            log.info("learning event=video_credit_short employee={} video={} requested={} credited={} window={} clockElapsed={} carry={}",
                    employeeId, key, round(requested), round(credited), round(window), round(elapsed), round(carry));
        return new VideoProgressAccounting(balance, credited, observedAtMs);
    }

    /**
     * Validate advancement separately from partial study-time credit. The caller holds the
     * progress row lock and transaction; this employee lock remains held through both writes.
     * Positive balance absorbs bounded transport jitter. Negative balance is a consumed,
     * one-off event tolerance, not a fresh bonus on every request or playback restart.
     */
    public double validateVideoAdvance(long session, long video, double requested,
                                      double videoElapsed, Double savedBalance) {
        long employeeId = com.aiquestion.repository.RepositoryRows.one(persistence.findSessionEmployeeId(session));
        persistence.initializeClock(employeeId);
        var row = com.aiquestion.repository.RepositoryRows.one(persistence.lockClock(employeeId));
        String key = session + ":" + video;
        double elapsed = Math.max(0, ((Number) row.get("elapsed")).doubleValue());
        return computeValidatedBalance(requested, elapsed, Math.max(0, videoElapsed), savedBalance, key, row.get("video_key"));
    }

    private static double computeValidatedBalance(double requested, double elapsed, double window,
                                                  Double savedBalance, String key, Object activeKey) {
        double balance = savedBalance == null ? 0 : Math.max(-2, Math.min(120, savedBalance));
        if (requested == 0) return Math.min(0, balance);
        double available = Math.min(120, Math.min(elapsed, window)) + balance;
        String reason;
        if (!Double.isFinite(requested) || requested < 0) reason = "invalid_advance";
        else if (savedBalance == null) reason = "missing_balance";
        else if (!key.equals(activeKey)) reason = "inactive_video";
        else if (requested > available + 2) reason = "insufficient_time";
        else return Math.min(120, available - requested);
        log.warn("learning event=video_progress_rejected reason={} videoKey={} activeKey={} advanceSeconds={} allowedSeconds={} clockElapsed={} videoElapsed={} savedBalance={}",
                reason, key, activeKey, requested, round(available + 2), round(elapsed), round(window), savedBalance);
        throw invalidVideoAdvance();
    }

    private static com.aiquestion.common.BusinessException invalidVideoAdvance() {
        return new com.aiquestion.common.BusinessException(com.aiquestion.common.ErrorCode.BAD_REQUEST,
                "视频进度无法验证，请重新同步进度后按顺序观看");
    }

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(LearningClock.class);

    /** Diagnostics only: explains why a learner's study time is below the watched position. */
    private static final double SHORT_CREDIT_LOG_SECONDS = 1;

    private static double round(double value) {
        return Math.round(value * 1000) / 1000.0;
    }

    private final LearningClockRepository persistence;

    public LearningClock(LearningClockRepository persistence) {
        this.persistence = persistence;
    }
}
