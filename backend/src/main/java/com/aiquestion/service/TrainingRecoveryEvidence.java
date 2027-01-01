package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Read-only, tenant-scoped evidence. Playback position, requests and unverified totals are never credit. */
@Service
public class TrainingRecoveryEvidence {
    public record Deletion(long oldVideoId, long deletedAt, long uploadedAt) {}
    /** Employee 0 requires an exact session-to-employee match in the tenant's training roster. */
    public record Key(long employeeId, long sessionId, long videoId) {}
    /** previewSeconds is an unverified total for human review only. It must never become a credit. */
    public record Evidence(List<Deletion> deletions, Map<Key, Double> seconds, Map<Key, Long> completedAt,
                           Map<Key, Double> previewSeconds) {
        public Evidence(List<Deletion> deletions, Map<Key, Double> seconds) {
            this(deletions, seconds, Map.of());
        }
        public Evidence(List<Deletion> deletions, Map<Key, Double> seconds, Map<Key, Long> completedAt) {
            this(deletions, seconds, completedAt, Map.of());
        }
    }
    private record Change(long time, long video, boolean deleted) {}
    private record Sample(long time, long session, long video, double seconds, long completedAt, boolean preview) {}

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final String HTTP = "com.aiquestion.http";
    private static final int MAX_PAGES = 1024;
    private static final int MAX_SNAPSHOTS = 100_000;
    private static final long MAX_SCAN_TIME = TimeUnit.SECONDS.toNanos(60);
    private final BackendLogArchive archive;
    private final long retentionMs;
    private final Semaphore scanning = new Semaphore(1);

    public TrainingRecoveryEvidence(BackendLogArchive archive,
            @Value("${maintenance.logs.archive.retention-days:7}") int days) {
        this.archive = archive;
        retentionMs = TimeUnit.DAYS.toMillis(Math.max(1, Math.min(90, days)));
    }

    public Evidence scan(long owner, long training) {
        return scan(owner, training, 0);
    }

    /** The caller supplies the current single video when available, and verifies it again under lock. */
    public Evidence scan(long owner, long training, long currentVideo) {
        if (owner <= 0 || training <= 0 || currentVideo < 0) throw new BusinessException(ErrorCode.BAD_REQUEST);
        if (!scanning.tryAcquire()) throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "正在核对历史日志，请稍后重试");
        try {
            long started = System.nanoTime();
            long to = System.currentTimeMillis() + 1, from = to - retentionMs;
            var evidence = new Collector(training);
            var cursors = new HashSet<String>();
            String cursor = null;
            for (int i = 0; i < MAX_PAGES && System.nanoTime() - started < MAX_SCAN_TIME; i++) {
                var page = archive.read(owner, from, to, null, HTTP, null, cursor, 200);
                if (!page.enabled() || page.dropped() > 0 || (page.warning() != null && !page.warning().isBlank()))
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "历史日志未开启或存在缺失，无法安全恢复，请先检查日志归档");
                for (var entry : page.entries()) {
                    if (entry.time() >= from && entry.time() < to && HTTP.equals(entry.logger()) && entry.http() != null)
                        evidence.accept(entry.time(), entry.http());
                    if (evidence.samples.size() > MAX_SNAPSHOTS || evidence.employees.size() > MAX_SNAPSHOTS)
                        throw new BusinessException(ErrorCode.BAD_REQUEST, "培训日志快照过多，无法完整核对，已停止恢复");
                }
                if (!page.hasMore()) return evidence.finish(currentVideo);
                // Pages are bounded by bytes as well as record count. Even an empty result can have a next page.
                cursor = page.nextCursor();
                if (cursor == null || cursor.isBlank() || !cursors.add(cursor)) break;
            }
            throw new BusinessException(ErrorCode.BAD_REQUEST, "未能完整核对历史日志，已停止恢复");
        } finally {
            scanning.release();
        }
    }

    private static BusinessException ambiguous() {
        return new BusinessException(ErrorCode.BAD_REQUEST, "无法确认单视频删除和重新上传的完整记录，请人工核对");
    }

    private static JsonNode response(BackendLogService.HttpDetail http, boolean mutation) {
        if (http.status() != 200) return null;
        if ("".equals(http.failure()) && http.responseBytes() < 32768 && http.responseBody() != null) {
            try {
                var body = JSON.readTree(http.responseBody());
                if (body != null && body.path("success").isBoolean()) {
                    if (!body.path("success").booleanValue()) return null;
                    if (ErrorCode.SUCCESS.getCode().equals(body.path("code").textValue())) return body.path("data");
                }
            } catch (JsonProcessingException ignored) {
                // No partial JSON or free text is evidence. Do not expose log contents in an error.
            }
        }
        if (mutation) throw ambiguous();
        return null;
    }

    private static long id(JsonNode node, String field) {
        var value = node.path(field);
        return value.isIntegralNumber() && value.canConvertToLong() && value.longValue() > 0 ? value.longValue() : 0;
    }

    private static final class Collector {
        private final long training;
        private final String videos, records, learner;
        private final Pattern deletion;
        private final List<Change> changes = new ArrayList<>();
        private final Map<Long, Long> employees = new HashMap<>();
        private final List<Sample> samples = new ArrayList<>();

        private Collector(long training) {
            this.training = training;
            String path = "/management/trainings/" + training;
            videos = path + "/videos";
            deletion = Pattern.compile(videos + "/([1-9][0-9]{0,18})");
            records = path + "/learning-records";
            learner = "/learner/trainings/" + training;
        }

        private void accept(long time, BackendLogService.HttpDetail http) {
            String path = http.uri();
            if (path == null) return;
            if (path.startsWith("/api/")) path = path.substring(4);
            if ("GET".equals(http.method())) {
                if (records.equals(path)) management(time, response(http, false));
                else if (learner.equals(path)) learner(time, response(http, false));
                else if ("/management/dashboard".equals(path)) dashboard(time, response(http, false));
                return;
            }
            if (!path.equals(videos) && !path.startsWith(videos + "/")) return;
            if ("PUT".equals(http.method()) && path.equals(videos + "/order")) return;
            JsonNode data = response(http, true);
            if (data == null) return;
            var match = deletion.matcher(path);
            if ("DELETE".equals(http.method()) && match.matches()) {
                try {
                    changes.add(new Change(time, Long.parseLong(match.group(1)), true));
                } catch (NumberFormatException ex) {
                    throw ambiguous();
                }
            } else if ("POST".equals(http.method()) && path.equals(videos)) {
                var list = data.path("videos");
                if (id(data, "id") != training || !list.isArray() || list.size() != 1 || id(list.get(0), "id") == 0)
                    throw ambiguous();
                changes.add(new Change(time, id(list.get(0), "id"), false));
            } else {
                // Multipart edit may replace the file, not just rename it. Its body is not logged.
                throw ambiguous();
            }
        }

        private void identify(long session, long employee) {
            if (session > 0 && employee > 0)
                employees.merge(session, employee, (a, b) -> a.equals(b) ? a : -1L);
        }

        private void dashboard(long time, JsonNode data) {
            if (data == null || !data.path("rows").isArray()) return;
            for (var row : data.path("rows")) {
                long session = id(row, "sessionId"), employee = id(row, "employeeId");
                if (id(row, "trainingId") != training || session == 0 || employee == 0) continue;
                identify(session, employee);
                // Only a single completed video unit may supply a total. It is associated with the
                // first deleted video below, never with a second replacement or an arbitrary upload.
                if (id(row, "totalUnits") != 1 || row.hasNonNull("readingCompletedAt")
                        || !row.path("completed").isBoolean()) continue;
                if (!row.path("completed").booleanValue()) {
                    sample(time, session, 0, row, 0, true);
                } else if (id(row, "completedUnits") == 1) {
                    long completedAt = timestamp(row, "videoCompletedAt");
                    if (completedAt > 0 && completedAt <= time) sample(time, session, 0, row, completedAt, false);
                }
            }
        }

        private static long timestamp(JsonNode row, String field) {
            var timestamp = row.path(field);
            if (timestamp.isIntegralNumber()) {
                long ms = id(row, field);
                return ms >= 1_000_000_000_000L ? ms : 0;
            }
            if (!timestamp.isTextual()) return 0;
            try {
                var parsed = DateTimeFormatter.ISO_DATE_TIME.parseBest(timestamp.textValue().replace(' ', 'T'),
                        OffsetDateTime::from, LocalDateTime::from);
                // Match DashboardService: a local MySQL DATETIME denotes Shanghai wall-clock time.
                return (parsed instanceof OffsetDateTime offset ? offset.toInstant()
                        : LocalDateTime.from(parsed).atZone(ZoneId.of("Asia/Shanghai")).toInstant()).toEpochMilli();
            } catch (DateTimeException | ArithmeticException invalid) {
                return 0;
            }
        }

        private void management(long time, JsonNode data) {
            if (data == null || !data.isArray()) return;
            for (var row : data) {
                long session = id(row, "id"), employee = id(row, "employeeId");
                if (session == 0 || employee == 0 || !row.path("materials").isArray()) continue;
                identify(session, employee);
                for (var material : row.path("materials")) {
                    // Video IDs and document IDs have separate sequences and can collide.
                    long video = id(material, "id");
                    if (video > 0 && material.has("positionSeconds") && !material.has("pageNumber") && !material.has("requiredSeconds"))
                        sample(time, session, video, material, 0, false);
                }
            }
        }

        private void learner(long time, JsonNode data) {
            if (data == null || id(data.path("training"), "id") != training || !data.path("materials").isArray()) return;
            var course = data.path("training");
            long session = id(course, "sessionId");
            if (session == 0) return;
            for (var material : data.path("materials")) {
                long video = id(material, "id");
                if (video == 0 || !"VIDEO".equals(material.path("materialType").textValue())) continue;
                long completedAt = data.path("materials").size() == 1 ? learnerCompletion(course, material, time) : 0;
                sample(time, session, video, material, completedAt, false);
            }
        }

        private static long learnerCompletion(JsonNode course, JsonNode video, long time) {
            if (!"COMPLETED".equals(course.path("learningStatus").textValue()) || id(course, "totalUnits") != 1
                    || id(course, "completedUnits") != 1 || course.hasNonNull("readingCompletedAt")) return 0;
            if ((video.has("totalUnits") && id(video, "totalUnits") != 1)
                    || (video.has("completedUnits") && id(video, "completedUnits") != 1 && !video.path("completedUnits").booleanValue())
                    || video.path("optional").booleanValue() || id(video, "optional") > 0) return 0;
            if (course.hasNonNull("assessmentId")) {
                long submitted = timestamp(course, course.hasNonNull("examSubmittedAt") ? "examSubmittedAt" : "submittedAt");
                if (id(course, "assessmentId") == 0 || submitted <= 0 || submitted > time) return 0;
            }
            long completedAt = timestamp(video, "completedAt");
            return completedAt > 0 && completedAt <= time ? completedAt : 0;
        }

        private void sample(long time, long session, long video, JsonNode material, long completedAt, boolean preview) {
            var studied = material.path("studiedSeconds");
            double seconds = studied.isNumber() ? studied.doubleValue() : 0;
            if (!Double.isFinite(seconds) || seconds < 0 || seconds > 86400) seconds = 0;
            if (seconds == 0 && completedAt == 0) return;
            samples.add(new Sample(time, session, video, seconds, completedAt, preview));
        }

        private Evidence finish(long currentVideo) {
            changes.sort(Comparator.comparingLong(Change::time));
            var deletions = new ArrayList<Deletion>();
            var deletedAt = new HashMap<Long, Long>();
            var uploadedAt = new HashMap<Long, Long>();
            Change pending = null;
            long lastUpload = 0, lastTime = 0;
            for (var change : changes) {
                if (change.time() <= lastTime) throw ambiguous();
                lastTime = change.time();
                if (change.deleted()) {
                    if (pending != null || (lastUpload != 0 && lastUpload != change.video())) throw ambiguous();
                    pending = change;
                    deletedAt.put(change.video(), change.time());
                } else {
                    if (deletedAt.containsKey(change.video()) || (pending == null && lastUpload != 0)) throw ambiguous();
                    if (pending != null) {
                        deletions.add(new Deletion(pending.video(), pending.time(), change.time()));
                        pending = null;
                    }
                    lastUpload = change.video();
                    uploadedAt.put(lastUpload, change.time());
                }
            }
            if (pending != null || (currentVideo > 0 && lastUpload != 0 && currentVideo != lastUpload)) throw ambiguous();
            if (deletions.isEmpty()) return new Evidence(List.of(), Map.of());
            var seconds = new HashMap<Key, Double>();
            var completedAt = new HashMap<Key, Long>();
            var previewSeconds = new HashMap<Key, Double>();
            for (var sample : samples) {
                long employee = employees.getOrDefault(sample.session(), 0L);
                long video = sample.video() == 0 ? deletions.get(0).oldVideoId() : sample.video();
                if (employee < 0 || sample.time() >= deletedAt.getOrDefault(video, 0L)) continue;
                long created = uploadedAt.getOrDefault(video, 0L);
                if (sample.time() <= created || (sample.completedAt() > 0 && sample.completedAt() <= created)) continue;
                var key = new Key(employee, sample.session(), video);
                if (sample.preview()) {
                    previewSeconds.merge(key, sample.seconds(), Math::max);
                    continue;
                }
                // Multiple snapshots, including a direct and a dashboard read, are never added.
                if (sample.seconds() > 0) seconds.merge(key, sample.seconds(), Math::max);
                if (sample.completedAt() > 0) completedAt.merge(key, sample.completedAt(), Math::max);
            }
            previewSeconds.keySet().removeAll(completedAt.keySet());
            return new Evidence(List.copyOf(deletions), Map.copyOf(seconds), Map.copyOf(completedAt),
                    Map.copyOf(previewSeconds));
        }
    }
}
