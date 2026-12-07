package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.common.VideoLog;
import com.aiquestion.repository.PreparedVideoRepository;
import com.aiquestion.repository.PreparedVideoRepository.Ticket;
import java.io.IOException;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
public class PreparedTrainingVideos {
    private static final Logger log = LoggerFactory.getLogger(PreparedTrainingVideos.class);
    private static final long TTL = Duration.ofHours(24).toMillis();
    private final TrainingVideoUploads staging;
    private final PreparedVideoRepository repository;
    private final TrainingVideoStorage storage;
    private final TransactionTemplate transaction;

    public PreparedTrainingVideos(TrainingVideoUploads staging, PreparedVideoRepository repository,
            TrainingVideoStorage storage, TransactionTemplate transaction) {
        this.staging = staging;
        this.repository = repository;
        this.storage = storage;
        this.transaction = transaction;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void prepare(long owner, String id) {
        long start = System.nanoTime();
        try {
            Ticket existing = repository.find(id);
            if (existing != null && "READY".equals(owned(existing, owner).phase())) return;
            staging.prepare(owner, id, file -> {
                // Commit the destination key before PUT so cleanup survives a process crash.
                if (repository.find(id) == null) {
                    repository.reserve(new Ticket(id, owner, file.getOriginalFilename(), file.getSize(),
                            storage.reserve(file.getContentType()), "NEW", deadline()));
                }
                // Staging serializes writers for this local file. Renew before releasing the row lock.
                Ticket work = transaction.execute(tx -> {
                    Ticket ticket = owned(repository.lock(id), owner);
                    if ("READY".equals(ticket.phase())) return null;
                    if (!"NEW".equals(ticket.phase()) && !"STORED".equals(ticket.phase()))
                        throw new BusinessException(ErrorCode.BAD_REQUEST, "视频上传会话类型无效");
                    repository.advance(id, ticket.phase(), deadline());
                    return ticket;
                });
                if (work == null) return;
                if ("NEW".equals(work.phase())) {
                    storage.putReserved(work.key(), file);
                    finishStage(work, "NEW", "STORED");
                }
                storage.warmReserved(work.key(), file);
                finishStage(work, "STORED", "READY");
            });
            log.info("video event=upload_prepare upload={} result=ready elapsedMs={}", VideoLog.id(id), VideoLog.elapsedMs(start));
        } catch (RuntimeException ex) {
            // A concurrent prepare can finish and release the local file before this request acquires it.
            if (ex instanceof BusinessException business && business.getErrorCode() == ErrorCode.VIDEO_UPLOAD_EXPIRED) {
                Ticket ticket = repository.find(id);
                if (ticket != null && ticket.owner() == owner && ticket.expires() > System.currentTimeMillis()
                        && "READY".equals(ticket.phase())) return;
            }
            log.warn("video event=upload_prepare upload={} result=failed error={} elapsedMs={}",
                    VideoLog.id(id), VideoLog.error(ex), VideoLog.elapsedMs(start));
            throw ex;
        }
    }

    private void finishStage(Ticket work, String expected, String next) {
        boolean retained = transaction.execute(tx -> {
            Ticket current = repository.lock(work.id());
            if (current == null || !current.key().equals(work.key()) || current.cleaning()) return false;
            if (!expected.equals(current.phase()))
                throw new BusinessException(ErrorCode.BAD_REQUEST, "视频上传状态已变更，请重试");
            repository.advance(work.id(), next, deadline());
            return true;
        });
        if (!retained) {
            // A PUT or cache warm can outlive the lease and finish after cleanup deleted its key.
            storage.delete(work.key());
            throw new BusinessException(ErrorCode.VIDEO_UPLOAD_EXPIRED);
        }
    }

    public record Progress(long storedBytes, long totalBytes) {}

    public Progress progress(long owner, String id) {
        var local = staging.progress(owner, id);  // No staging or database lock during a long write.
        if (local != null) return new Progress(local.storedBytes(), local.totalBytes());
        Ticket ticket = owned(repository.find(id), owner);
        return new Progress("NEW".equals(ticket.phase()) ? 0 : ticket.size(), ticket.size());
    }

    /** Ticket removal and the training_video insert must commit or roll back together. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Ticket consume(long owner, MultipartFile descriptor) throws IOException {
        String id = TrainingVideoUploads.descriptorId(descriptor);
        if (id == null || repository.find(id) == null) return null;
        return consumeReady(owner, id);
    }

    public Ticket previewReady(long owner, String id) {
        return ready(repository.find(id), owner);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Ticket consumeReady(long owner, String id) {
        Ticket ticket = ready(repository.lock(id), owner);
        repository.remove(id);
        return ticket;
    }

    private static Ticket ready(Ticket value, long owner) {
        Ticket ticket = owned(value, owner);
        if (!"READY".equals(ticket.phase()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "视频尚未准备完成，请稍后重试");
        return ticket;
    }

    private record Cleanup(String key, boolean abort, String multipartId, long retryAt) {}

    @Scheduled(fixedDelay = 600000)
    public void expire() {
        for (String id : repository.expired(System.currentTimeMillis())) {
            try {
                Cleanup expired = transaction.execute(tx -> {
                    Ticket ticket = repository.lock(id);
                    if (ticket == null || ticket.expires() > System.currentTimeMillis()) return null;
                    boolean abort = "DIRECT".equals(ticket.phase()) || "ABORTING".equals(ticket.phase());
                    // Claim before any external side effect. A crashed cleaner can be retried after ten minutes.
                    long retryAt = System.currentTimeMillis() + Duration.ofMinutes(10).toMillis();
                    repository.advance(id, abort ? "ABORTING" : "DELETING", retryAt);
                    return new Cleanup(ticket.key(), abort, abort ? repository.multipartId(id) : null, retryAt);
                });
                if (expired == null) continue;
                if (expired.abort()) storage.abortMultipart(expired.key(), expired.multipartId());
                storage.delete(expired.key());
                transaction.executeWithoutResult(tx -> {
                    Ticket current = repository.lock(id);
                    if (current != null && current.cleaning() && current.key().equals(expired.key())
                            && current.expires() == expired.retryAt()) repository.remove(id);
                });
            } catch (RuntimeException ex) {
                log.warn("video event=prepared_cleanup upload={} result=failed error={}", VideoLog.id(id), VideoLog.error(ex));
            }
        }
    }

    private static Ticket owned(Ticket ticket, long owner) {
        if (ticket == null || ticket.cleaning() || ticket.owner() != owner || ticket.expires() <= System.currentTimeMillis())
            throw new BusinessException(ErrorCode.VIDEO_UPLOAD_EXPIRED);
        return ticket;
    }

    private static long deadline() { return System.currentTimeMillis() + TTL; }
}
