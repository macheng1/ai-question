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
        // Preserve the recent-playback plausibility check, including its existing 1s tolerance.
        // A seek cannot become effective time merely because an older baseline permits it.
        boolean advancing = Double.isFinite(requested) && requested > 0 && requested <= window + carry + 1;
        double available = Math.min(elapsed, window) + carry;
        double credited = advancing ? Math.min(requested, available) : 0;
        // Two minutes covers the player's bounded timeout/retry queue; this is not idle credit.
        double remaining = advancing && sameVideo ? Math.min(120, Math.max(0, available - credited)) : 0;
        persistence.updateVideoClock(employeeId, key, remaining);
        return credited;
    }

    private final LearningClockRepository persistence;

    public LearningClock(LearningClockRepository persistence) {
        this.persistence = persistence;
    }
}
