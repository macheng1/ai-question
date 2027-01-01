package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.service.BackendLogArchive.Page;
import com.aiquestion.service.BackendLogService.Entry;
import com.aiquestion.service.BackendLogService.HttpDetail;
import com.aiquestion.service.TrainingRecoveryEvidence.Deletion;
import com.aiquestion.service.TrainingRecoveryEvidence.Key;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class TrainingRecoveryEvidenceTest {
    private static final String TRAINING = "/api/management/trainings/10";
    private static final String DASHBOARD = "/api/management/dashboard";
    private static final String LEARNER = "/api/learner/trainings/10";
    private static final String RECORDS = TRAINING + "/learning-records";
    private final long start = System.currentTimeMillis() - 120_000;
    @TempDir Path dir;

    private Entry request(long offset, String method, String uri, String response) {
        var http = new HttpDetail(method, uri, "", "", "", 200, "", response, 2, response.length(), "");
        return new Entry(offset, start + offset, "INFO", "com.aiquestion.http", "trace", method + " " + uri, http);
    }

    private Entry success(long offset, String method, String uri, String data) {
        return request(offset, method, uri, "{\"success\":true,\"code\":\"200\",\"data\":" + data + "}");
    }

    private Entry delete(long offset, long id) {
        return success(offset, "DELETE", TRAINING + "/videos/" + id, "null");
    }

    private Entry upload(long offset, long id) {
        return success(offset, "POST", TRAINING + "/videos", "{\"id\":10,\"videos\":[{\"id\":" + id + "}]}");
    }

    private Entry snapshot(long offset, double seconds) {
        return success(offset, "GET", RECORDS, """
            [{"id":6,"employeeId":23,"studiedSeconds":2000,"materials":[
              {"id":17,"positionSeconds":999,"studiedSeconds":%s,"completed":true},
              {"id":17,"pageNumber":1,"requiredSeconds":20,"studiedSeconds":500},
              {"id":71,"positionSeconds":30,"studiedSeconds":400}
            ]}]""".formatted(seconds));
    }

    private Page page(String cursor, Entry... entries) {
        return new Page(true, 7, 1000000L, 0, "", cursor, cursor != null, List.of(entries));
    }

    private TrainingRecoveryEvidence reader(Page... pages) {
        var archive = new BackendLogArchive(new ObjectMapper(), dir.toString(), 7, 1000000, true) {
            int index;

            @Override public Page read(long owner, long from, long to, String level, String keyword, String trace,
                                       String cursor, int limit) {
                assertEquals(1, owner);
                assertEquals(TimeUnit.DAYS.toMillis(7), to - from);
                assertEquals(index == 0 ? null : pages[index - 1].nextCursor(), cursor);
                return pages[index++];
            }
        };
        return new TrainingRecoveryEvidence(archive, 7);
    }

    @Test void archiveSeparatesTenantsTrainingsAndOnlyUsesRetainedSuccessfulResponses() {
        var archive = new BackendLogArchive(new ObjectMapper(), dir.toString(), 1, 1000000, true);
        archive.start();
        try {
            archive.offer(1, delete(-TimeUnit.DAYS.toMillis(2), 5));
            archive.offer(1, delete(100, 17));
            archive.offer(1, request(102, "POST", TRAINING + "/videos", "{\"success\":false,\"code\":\"500\"}"));
            archive.offer(1, success(103, "DELETE", "/api/management/trainings/100/videos/15", "null"));
            archive.offer(1, upload(200, 35));
            archive.offer(2, delete(300, 35));
            archive.offer(2, upload(400, 36));
        } finally {
            archive.close();
        }
        var reader = new TrainingRecoveryEvidence(archive, 1);
        assertEquals(List.of(new Deletion(17, start + 100, start + 200)), reader.scan(1, 10, 35).deletions());
        assertEquals(35, reader.scan(2, 10, 36).deletions().get(0).oldVideoId());
        assertTrue(reader.scan(3, 10).deletions().isEmpty());
    }

    @Test void joinsConsecutiveReplacementsAcrossEmptyPagesAndNeverAddsCumulativeSnapshots() {
        var reader = reader(page("one", snapshot(10, 10.25), snapshot(20, 19.5), snapshot(30, 19.5), delete(40, 17)),
                page("two"), page(null, delete(80, 35), upload(50, 35), upload(90, 36),
                        success(70, "GET", RECORDS, """
                            [{"id":6,"employeeId":23,"materials":[
                             {"id":35,"positionSeconds":2,"studiedSeconds":3.75}]}]""")));
        var evidence = reader.scan(1, 10, 36);
        assertEquals(List.of(new Deletion(17, start + 40, start + 50),
                new Deletion(35, start + 80, start + 90)), evidence.deletions());
        assertEquals(Map.of(new Key(23, 6, 17), 19.5, new Key(23, 6, 35), 3.75), evidence.seconds());
    }

    @Test void learnerSessionsWithoutEmployeeRequireLookupAndUnverifiedTotalsNeverSupplyHours() {
        var learner = success(10, "GET", LEARNER, """
            {"training":{"id":10,"sessionId":6},"materials":[
              {"id":17,"materialType":"VIDEO","studiedSeconds":12},
              {"id":17,"materialType":"PDF","studiedSeconds":300}]}""");
        var dashboard = success(20, "GET", DASHBOARD, """
            {"rows":[{"trainingId":10,"employeeId":23,"sessionId":6,"studiedSeconds":800},
                     {"trainingId":10,"employeeId":24,"sessionId":8,"studiedSeconds":400},
                     {"trainingId":11,"employeeId":25,"sessionId":6,"studiedSeconds":100}]}""");
        var conflict = success(22, "GET", DASHBOARD,
                "{\"rows\":[{\"trainingId\":10,\"employeeId\":26,\"sessionId\":6}]}");
        assertEquals(Map.of(new Key(23, 6, 17), 12d), reader(page(null, learner, dashboard, delete(40, 17),
                upload(60, 35))).scan(1, 10).seconds());
        assertEquals(Map.of(new Key(0, 6, 17), 12d), reader(page(null, learner, delete(40, 17),
                upload(60, 35))).scan(1, 10).seconds());
        assertTrue(reader(page(null, learner, dashboard, conflict, delete(40, 17), upload(60, 35)))
                .scan(1, 10).seconds().isEmpty());
    }

    private String singleVideoRow() {
        return """
            {"trainingId":10,"employeeId":23,"sessionId":6,"totalUnits":1,"completedUnits":1,
             "completed":true,"studiedSeconds":12.75,"videoCompletedAt":"%s","readingCompletedAt":null}
            """.formatted(Instant.ofEpochMilli(start));
    }

    private Entry dashboard(long offset, String row) {
        return success(offset, "GET", DASHBOARD, "{\"rows\":[" + row + "]}");
    }

    @Test void acceptsOnlyVerifiedSingleVideoDashboardBeforeFirstDeletionEvenAcrossMultipleReplacements() {
        var row = singleVideoRow();
        var local = LocalDateTime.ofInstant(Instant.ofEpochMilli(start), ZoneId.of("Asia/Shanghai"));
        var evidence = reader(page(null, dashboard(1, row), dashboard(2, row.replace("12.75", "16")),
                dashboard(3, row.replace("\"sessionId\":6", "\"sessionId\":7")
                        .replace(Instant.ofEpochMilli(start).toString(), local.toString())),
                snapshot(4, 10), delete(10, 17), upload(20, 35),
                dashboard(30, row.replace("12.75", "500")), delete(40, 35), upload(50, 36))).scan(1, 10, 36);
        var first = new Key(23, 6, 17);
        var second = new Key(23, 7, 17);
        assertEquals(Map.of(first, 16d, second, 12.75), evidence.seconds());
        assertEquals(Map.of(first, start, second, start), evidence.completedAt());
    }

    @Test void rejectsDashboardMixedUnitsUnmatchedRowsOrUnverifiedCompletion() {
        var row = singleVideoRow();
        var timestamp = Instant.ofEpochMilli(start).toString();
        for (var invalid : List.of(
                row.replace("\"totalUnits\":1", "\"totalUnits\":2"),
                row.replace("\"completedUnits\":1", "\"completedUnits\":0"),
                row.replace("true", "false"),
                row.replace("true", "\"true\""),
                row.replace("\"trainingId\":10", "\"trainingId\":11"),
                row.replace("\"employeeId\":23", "\"employeeId\":null"),
                row.replace("\"sessionId\":6", "\"sessionId\":null"),
                row.replace("null", "\"" + timestamp + "\""),
                row.replace(timestamp, "invalid"),
                row.replace(timestamp, Instant.ofEpochMilli(start + 100_000).toString()))) {
            var evidence = reader(page(null, dashboard(1, invalid), delete(10, 17), upload(20, 35))).scan(1, 10);
            assertTrue(evidence.seconds().isEmpty());
            assertTrue(evidence.completedAt().isEmpty());
        }
    }

    @Test void evidenceMustBeWithinVideoLifetimeAndAConfirmedTimeDoesNotImplyAnyDuration() {
        var completed = singleVideoRow().replace("12.75", "null");
        var known = reader(page(null, snapshot(1, 500), upload(2, 17), dashboard(3, completed),
                snapshot(4, 10), delete(10, 17), upload(20, 35), snapshot(30, 200))).scan(1, 10, 35);
        assertEquals(Map.of(new Key(23, 6, 17), 10d), known.seconds());
        assertTrue(known.completedAt().isEmpty());
        var unknown = reader(page(null, dashboard(3, completed), delete(10, 17), upload(20, 35))).scan(1, 10, 35);
        assertTrue(unknown.seconds().isEmpty());
        assertEquals(Map.of(new Key(23, 6, 17), start), unknown.completedAt());
    }

    @Test void incompleteDashboardHoursArePreviewOnlyAndNeverCombinedWithCompletionEvidence() {
        var row = singleVideoRow().replace("true", "false").replace("\"completedUnits\":1", "\"completedUnits\":0")
                .replace("\"" + Instant.ofEpochMilli(start) + "\"", "null");
        var evidence = reader(page(null, dashboard(1, row), dashboard(2, row.replace("12.75", "16.5")),
                dashboard(3, row.replace("\"totalUnits\":1", "\"totalUnits\":2").replace("12.75", "50")),
                delete(10, 17), upload(20, 35), dashboard(30, row.replace("12.75", "100")))).scan(1, 10, 35);
        assertEquals(Map.of(new Key(23, 6, 17), 16.5), evidence.previewSeconds());
        assertTrue(evidence.seconds().isEmpty());
        assertTrue(evidence.completedAt().isEmpty());
        var completed = reader(page(null, dashboard(1, row), dashboard(2, singleVideoRow()),
                delete(10, 17), upload(20, 35))).scan(1, 10, 35);
        assertTrue(completed.previewSeconds().isEmpty());
    }

    @Test void singleVideoLearnerDetailCanProveCompletionOnlyWithRequiredExamSubmission() {
        var at = Instant.ofEpochMilli(start).toString().replace("Z", "+00:00");
        var data = """
            {"training":{"id":10,"sessionId":6,"totalUnits":1,"completedUnits":1,"learningStatus":"COMPLETED",
                "assessmentId":9,"examSubmittedAt":"%s"},
             "materials":[{"id":17,"materialType":"VIDEO","studiedSeconds":24,
                "completedAt":"%s"}]}""".formatted(at, at);
        for (var valid : List.of(data, data.replace("examSubmittedAt", "submittedAt"),
                data.replace("\"assessmentId\":9", "\"assessmentId\":null").replace("examSubmittedAt", "unused"))) {
            var evidence = reader(page(null, success(1, "GET", LEARNER, valid), delete(10, 17), upload(20, 35)))
                    .scan(1, 10, 35);
            assertEquals(Map.of(new Key(0, 6, 17), 24d), evidence.seconds());
            assertEquals(Map.of(new Key(0, 6, 17), start), evidence.completedAt());
        }
        for (var invalid : List.of(data.replace("examSubmittedAt", "missing"), data.replace("COMPLETED", "IN_PROGRESS"),
                data.replace("\"completedUnits\":1", "\"completedUnits\":0"),
                data.replace("VIDEO", "PDF"), data.replace("completedAt", "notCompleted"),
                data.replace("\"id\":17", "\"id\":18"), data.replace("\"id\":10", "\"id\":11"))) {
            var evidence = reader(page(null, success(1, "GET", LEARNER, invalid), delete(10, 17), upload(20, 35)))
                    .scan(1, 10, 35);
            assertTrue(evidence.completedAt().isEmpty());
        }
    }

    @Test void rejectsSpoofedTruncatedPostDeletionAndInvalidDurationEvidence() {
        var sample = snapshot(1, 20);
        var forged = new Entry(1, start + 1, "INFO", "other.logger", "", "", sample.http());
        var data = sample.http().responseBody();
        var evidence = reader(page(null, forged, snapshot(2, -3), snapshot(3, 100000),
                request(4, "GET", RECORDS, data.substring(0, data.length() - 1)),
                request(5, "GET", RECORDS, data + "{}"),
                request(6, "GET", RECORDS, data.replace("\"employeeId\":23", "\"employeeId\":4,\"employeeId\":23")),
                request(7, "GET", RECORDS, "[正文超过 32 KiB，未展示]"),
                delete(10, 17), upload(20, 35), snapshot(30, 2))).scan(1, 10, 35);
        assertTrue(evidence.seconds().isEmpty());
    }

    @Test void refusesIncompleteReplacementOrUnverifiedCurrentVideoRatherThanUsingEarlierPair() {
        for (var tail : List.of(
                List.of(delete(30, 35)),
                List.of(upload(30, 36)),
                List.of(delete(30, 99), upload(40, 36)),
                List.of(delete(30, 35), upload(40, 17)),
                List.of(delete(30, 35), upload(30, 36)),
                List.of(success(30, "POST", TRAINING + "/videos/35/edit", "null")),
                List.of(delete(30, 35), request(40, "POST", TRAINING + "/videos", "[正文超过 32 KiB，未展示]")),
                List.of(delete(30, 35), success(40, "POST", TRAINING + "/videos", """
                    {"id":10,"videos":[{"id":36},{"id":37}]}""")))) {
            var failing = reader(page("more", delete(10, 17), upload(20, 35)), page(null, tail.toArray(Entry[]::new)));
            assertThrows(BusinessException.class, () -> failing.scan(1, 10));
        }
        var stale = reader(page(null, delete(10, 17), upload(20, 35)));
        assertThrows(BusinessException.class, () -> stale.scan(1, 10, 36));
    }

    @Test void neverReturnsPartialScanAndReleasesPermitAfterFailure() {
        var reader = reader(page("loop", delete(10, 17), upload(20, 35)), page("loop"));
        assertThrows(BusinessException.class, () -> reader.scan(1, 10));
        var damaged = new Page(true, 7, 1000000L, 0, "历史日志中存在损坏记录，已跳过", null, false, List.of());
        var dropped = new Page(true, 7, 1000000L, 1, "", null, false, List.of());
        var retry = reader(damaged, page(null));
        assertThrows(BusinessException.class, () -> retry.scan(1, 10));
        assertTrue(retry.scan(1, 10).deletions().isEmpty());
        assertThrows(BusinessException.class, () -> reader(dropped).scan(1, 10));
    }
}
