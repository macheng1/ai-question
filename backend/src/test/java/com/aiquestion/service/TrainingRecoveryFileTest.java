package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.service.TrainingRecoveryEvidence.Deletion;
import com.aiquestion.service.TrainingRecoveryEvidence.Evidence;
import com.aiquestion.service.TrainingRecoveryEvidence.Key;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class TrainingRecoveryFileTest {
    @TempDir Path dir;
    private static final Evidence EMPTY = new Evidence(List.of(), Map.of());
    private static final Deletion FIRST = new Deletion(17, 1700000000100L, 1700000000200L);
    private static final Deletion SECOND = new Deletion(35, 1700000000300L, 1700000000400L);
    private static final String JSON = """
        {"schema":1,"ownerId":1,"description":"offline",
         "changes":[
           {"trainingId":10,"oldVideoId":17,"deletedAt":1700000000100,"uploadedAt":1700000000200,"newVideoId":35},
           {"trainingId":10,"oldVideoId":35,"deletedAt":1700000000300,"uploadedAt":1700000000400,"newVideoId":36}
         ],"records":[
           {"source":"DASHBOARD","trainingId":10,"employeeId":20,"sessionId":6,"oldVideoId":17,
            "studiedSeconds":16.5,"observedAt":1700000000099,"completed":true,"videoCompletedAt":1700000000000},
           {"source":"LEARNER","trainingId":10,"employeeId":null,"sessionId":6,"oldVideoId":17,
            "studiedSeconds":12,"observedAt":1700000000099,"completed":true,"videoCompletedAt":1700000000000},
           {"source":"DASHBOARD","trainingId":10,"employeeId":21,"sessionId":7,"oldVideoId":17,
            "studiedSeconds":9,"observedAt":1700000000099,"completed":false,"videoCompletedAt":null},
           {"source":"VIDEO_HOURS","trainingId":10,"employeeId":20,"sessionId":6,"oldVideoId":17,
            "studiedSeconds":900,"observedAt":1700000000099,"completed":null,"videoCompletedAt":null}
         ]}
        """;

    private TrainingRecoveryFile reader(String data) throws IOException {
        return new TrainingRecoveryFile(Files.writeString(dir.resolve("evidence.json"), data).toString());
    }

    @Test void disabledOrUnrelatedTrainingDoesNotAlterOnlineEvidence() throws Exception {
        assertSame(EMPTY, new TrainingRecoveryFile("").merge(1, 10, 36, EMPTY));
        assertSame(EMPTY, reader(JSON).merge(1, 12, 40, EMPTY));
    }

    @Test void afterRolloverRequiresExactSuffixAndCombinesOverlappingSnapshotsByMaximum() throws Exception {
        var reader = reader(JSON);
        var key = new Key(20, 6, 17);
        var archive = reader.merge(1, 10, 36, EMPTY);
        assertEquals(List.of(FIRST, SECOND), archive.deletions());
        assertEquals(Map.of(key, 16.5), archive.seconds());
        assertEquals(Map.of(key, 1700000000000L), archive.completedAt());
        assertEquals(Map.of(new Key(21, 7, 17), 9d), archive.previewSeconds());
        var recent = new Evidence(List.of(SECOND), Map.of(new Key(0, 6, 35), 7d));
        assertEquals(Map.of(key, 16.5, new Key(20, 6, 35), 7d), reader.merge(1, 10, 36, recent).seconds());
        var overlap = new Evidence(List.of(FIRST, SECOND), Map.of(new Key(0, 6, 17), 19d), Map.of(key, 1700000000010L));
        var result = reader.merge(1, 10, 36, overlap);
        assertEquals(Map.of(key, 19d), result.seconds());
        assertEquals(Map.of(key, 1700000000010L), result.completedAt());
    }

    @Test void wrongTenantCurrentVideoSuffixOrIdentityIsRejected() throws Exception {
        var reader = reader(JSON);
        assertThrows(BusinessException.class, () -> reader.merge(2, 10, 36, EMPTY));
        assertThrows(BusinessException.class, () -> reader.merge(1, 10, 37, EMPTY));
        var old = new Evidence(List.of(FIRST), Map.of());
        assertThrows(BusinessException.class, () -> reader.merge(1, 10, 36, old));
        var conflict = new Evidence(List.of(SECOND), Map.of(new Key(23, 6, 35), 7d));
        assertThrows(BusinessException.class, () -> reader.merge(1, 10, 36, conflict));
    }

    @Test void rejectsMalformedOversizedAndAmbiguousArchives() throws Exception {
        for (var invalid : List.of(
                JSON.replace("\"schema\":1", "\"schema\":2"),
                JSON.replace("\"ownerId\":1", "\"ownerId\":\"1\""),
                JSON.replace("\"ownerId\":1", "\"ownerId\":1,\"ownerId\":1"),
                JSON.replace("\"newVideoId\":35", "\"newVideoId\":34"),
                JSON.replace("\"newVideoId\":36", "\"newVideoId\":17"),
                JSON.replace("1700000000099", "1700000000100"),
                JSON.replace("1700000000000", "null"),
                JSON.replace("\"employeeId\":20", "\"employeeId\":null"),
                JSON.replace("DASHBOARD", "OTHER"),
                JSON.replace("16.5", "-3"),
                JSON + "{}", " ".repeat(2 * 1024 * 1024) + JSON)) {
            var reader = reader(invalid);
            assertThrows(BusinessException.class, () -> reader.merge(1, 10, 36, EMPTY));
        }
        reader(JSON);
        var symlink = Files.createSymbolicLink(dir.resolve("link"), dir.resolve("evidence.json"));
        assertThrows(BusinessException.class, () -> new TrainingRecoveryFile(symlink.toString()).merge(1, 10, 36, EMPTY));
    }
}
