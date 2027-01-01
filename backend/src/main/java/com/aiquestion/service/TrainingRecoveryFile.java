package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.service.TrainingRecoveryEvidence.Deletion;
import com.aiquestion.service.TrainingRecoveryEvidence.Evidence;
import com.aiquestion.service.TrainingRecoveryEvidence.Key;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Optional administrator-mounted snapshot. No file name or evidence comes from a recovery request. */
@Component
public class TrainingRecoveryFile {
    private enum Source { DASHBOARD, LEARNER, VIDEO_HOURS }
    private record Archive(int schema, long ownerId, String description, List<Change> changes, List<Row> records) {}
    private record Change(long trainingId, long oldVideoId, long deletedAt, long uploadedAt, long newVideoId) {
        Deletion deletion() { return new Deletion(oldVideoId, deletedAt, uploadedAt); }
    }
    private record Row(Source source, long trainingId, Long employeeId, long sessionId, long oldVideoId,
                       double studiedSeconds, long observedAt, Boolean completed, Long videoCompletedAt) {}

    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();
    private final String file;

    public TrainingRecoveryFile(@Value("${maintenance.recovery.file:}") String file) {
        this.file = file;
    }

    public Evidence merge(long owner, long training, long currentVideo, Evidence live) {
        if (file == null || file.isBlank()) return live;
        var archive = read();
        if (owner <= 0 || archive.ownerId() != owner)
            throw new BusinessException(ErrorCode.BAD_REQUEST, "恢复归档不属于当前企业");
        var chains = validate(archive);
        var chain = chains.get(training);
        if (chain == null) return live;
        var deletions = chain.stream().map(Change::deletion).toList();
        int offset = deletions.size() - live.deletions().size();
        if (chain.get(chain.size() - 1).newVideoId() != currentVideo || offset < 0
                || !deletions.subList(offset, deletions.size()).equals(live.deletions()))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "恢复归档与当前视频或在线删除记录不一致，请人工核对");

        // A learner detail can omit the employee ID. Resolve it only by the exact session,
        // reject inconsistent identities and let the caller verify every key against the database.
        var employees = new HashMap<Long, Long>();
        var rows = archive.records().stream()
                .filter(row -> row.trainingId() == training && row.source() != Source.VIDEO_HOURS).toList();
        for (var row : rows) {
            if (row.employeeId() != null) identify(employees, row.sessionId(), row.employeeId());
        }
        for (var keys : List.of(live.seconds().keySet(), live.completedAt().keySet(), live.previewSeconds().keySet())) {
            for (var key : keys) {
                if (key.employeeId() > 0) identify(employees, key.sessionId(), key.employeeId());
            }
        }
        var seconds = new HashMap<Key, Double>();
        var completedAt = new HashMap<Key, Long>();
        var preview = new HashMap<Key, Double>();
        live.seconds().forEach((key, value) -> seconds.merge(resolve(key, employees), value, Math::max));
        live.completedAt().forEach((key, value) -> completedAt.merge(resolve(key, employees), value, Math::max));
        live.previewSeconds().forEach((key, value) -> preview.merge(resolve(key, employees), value, Math::max));
        for (var row : rows) {
            var key = new Key(employees.getOrDefault(row.sessionId(), 0L), row.sessionId(), row.oldVideoId());
            if (row.completed()) completedAt.merge(key, row.videoCompletedAt(), Math::max);
            if (row.studiedSeconds() > 0)
                (row.completed() ? seconds : preview).merge(key, row.studiedSeconds(), Math::max);
        }
        preview.keySet().removeAll(completedAt.keySet());
        return new Evidence(deletions, Map.copyOf(seconds), Map.copyOf(completedAt), Map.copyOf(preview));
    }

    private static void identify(Map<Long, Long> employees, long session, long employee) {
        var known = employees.putIfAbsent(session, employee);
        if (known != null && known != employee) throw invalid();
    }

    private static Key resolve(Key key, Map<Long, Long> employees) {
        return new Key(employees.getOrDefault(key.sessionId(), 0L), key.sessionId(), key.videoId());
    }

    private Archive read() {
        try {
            var path = Path.of(file);
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw invalid();
            try (var input = Files.newInputStream(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                var bytes = input.readNBytes(MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES) throw invalid();
                var archive = JSON.readValue(bytes, Archive.class);
                if (archive == null) throw invalid();
                return archive;
            }
        } catch (IOException | InvalidPathException | SecurityException ex) {
            // Do not return the local path, JSON content or parse errors to an API client.
            throw invalid();
        }
    }

    private static Map<Long, List<Change>> validate(Archive archive) {
        if (archive.schema() != 1 || archive.description() == null || archive.changes() == null
                || archive.changes().isEmpty() || archive.records() == null) throw invalid();
        long now = System.currentTimeMillis();
        var chains = new HashMap<Long, List<Change>>();
        for (var item : archive.changes()) {
            if (item == null || item.trainingId() <= 0 || item.oldVideoId() <= 0 || item.newVideoId() <= 0
                    || !validTime(item.deletedAt(), now) || item.uploadedAt() <= item.deletedAt() || item.uploadedAt() > now)
                throw invalid();
            chains.computeIfAbsent(item.trainingId(), ignored -> new ArrayList<>()).add(item);
        }
        var videos = new HashSet<Long>();
        for (var chain : chains.values()) {
            chain.sort(Comparator.comparingLong(Change::deletedAt));
            Change previous = null;
            for (var item : chain) {
                if (!videos.add(item.oldVideoId()) || (previous != null &&
                        (previous.newVideoId() != item.oldVideoId() || previous.uploadedAt() >= item.deletedAt())))
                    throw invalid();
                previous = item;
            }
            if (!videos.add(chain.get(chain.size() - 1).newVideoId())) throw invalid();
        }
        for (var row : archive.records()) {
            if (row == null || row.source() == null || !chains.containsKey(row.trainingId()) || row.sessionId() <= 0
                    || (row.employeeId() == null ? row.source() != Source.LEARNER : row.employeeId() <= 0)
                    || !Double.isFinite(row.studiedSeconds()) || row.studiedSeconds() < 0 || row.studiedSeconds() > 86400
                    || !validTime(row.observedAt(), now) || row.oldVideoId() <= 0
                    || (row.videoCompletedAt() != null && !validTime(row.videoCompletedAt(), row.observedAt())))
                throw invalid();
            var first = chains.get(row.trainingId()).get(0);
            if (row.oldVideoId() != first.oldVideoId() || row.observedAt() >= first.deletedAt()) throw invalid();
            // Audit rows are for cross-checks only. The authoritative correction is read from the database.
            if (row.source() != Source.VIDEO_HOURS &&
                    (row.completed() == null || (row.completed() && row.videoCompletedAt() == null))) throw invalid();
        }
        return chains;
    }

    private static boolean validTime(long time, long upper) {
        return time >= 1_000_000_000_000L && time <= upper;
    }

    private static BusinessException invalid() {
        return new BusinessException(ErrorCode.BAD_REQUEST, "恢复归档不可读取或证据格式无效，请核对本地文件");
    }
}
