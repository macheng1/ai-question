package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.BusinessTime;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties={"storage.provider=aliyun", "training.preview.enabled=false", "training.video-cache-max-bytes=0", "spring.mail.host=localhost"})
@EnabledIfEnvironmentVariable(named="MYBATIS_TEST_URL", matches="jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/aiquestion_mybatis_test\\?.+")
@Transactional
class TrainingTimeCorrectionIntegrationTest {
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("MYBATIS_TEST_URL"));
        registry.add("spring.datasource.username", () -> "root");
        registry.add("spring.datasource.password", () -> System.getenv("MYBATIS_TEST_PASSWORD"));
    }

    @Autowired JdbcTemplate db;
    @Autowired TrainingTimeCorrection service;

    @Test void preservesAttemptResultsAndStoresIndependentTrainingAndExamTimes() {
        var now = BusinessTime.now().truncatedTo(ChronoUnit.MILLIS);
        var start = now.minusDays(1);
        var end = now.plusDays(3);
        var phone = "1" + UUID.randomUUID().toString().replace("-", "").substring(0,10);
        long owner = insert("INSERT INTO app_user(name,phone,password_hash,created_at,updated_at) VALUES('时间测试',?,'unused',NOW(),NOW())", phone);
        long paper = insert("INSERT INTO test_paper(name,created_by) VALUES('纠错试卷',?)", owner);
        long exam = insert("INSERT INTO assessment_task(name,paper_id,start_at,end_at,status,created_by) "
            + "VALUES('纠错考试',?,FROM_UNIXTIME(?/1000.0),FROM_UNIXTIME(?/1000.0),'STARTED',?)",paper,epoch(start),epoch(end),owner);
        long training = insert("INSERT INTO training(name,questions_json,created_by,start_at,end_at,assessment_id) "
            + "VALUES('纠错培训',JSON_ARRAY(),?,?,?,?)", owner,start,end,exam);
        long participant = insert("INSERT INTO assessment_participant(task_id,candidate_name,phone) VALUES(?,'测试',?)",exam,phone);
        long attempt = insert("INSERT INTO assessment_attempt(task_id,participant_id,attempt_no,started_at) VALUES(?,?,1,NOW(3))",exam,participant);

        assertThrows(BusinessException.class, () -> service.preview(training,owner,now.plusDays(1),end,false));
        assertThrows(BusinessException.class, () -> service.preview(training,owner,start,now.minusMinutes(1),false));
        assertEquals(1,service.preview(training,owner,start,now.plusHours(2),false).get("ongoingAttempts"));
        db.update("UPDATE assessment_attempt SET status='SUBMITTED',submitted_at=NOW(3),passed=1,score=87.5 WHERE id=?",attempt);
        // The test changes a fixture through JDBC inside one transaction. Clear the MyBatis session's read cache.
        sql.clearCache();
        var originalResult = db.queryForMap("SELECT * FROM assessment_attempt WHERE id=?",attempt);
        var shortened = now.plusHours(2);
        var impact = service.apply(training,owner,start,shortened,false);
        assertEquals(end,((java.util.Map<?,?>)impact.get("after")).get("examEndAt"));
        assertEquals(shortened,db.queryForObject("SELECT end_at FROM training WHERE id=?",LocalDateTime.class,training));
        assertEquals(epoch(end),examEndMillis(exam));
        var past = now.minusMinutes(2);
        var revisedStart = start.minusMinutes(30);
        var preview = service.preview(training,owner,revisedStart,past,true);
        assertEquals(true,preview.get("pastDeadline"));
        assertEquals(preview,service.apply(training,owner,revisedStart,past,true));
        assertEquals(epoch(past),examEndMillis(exam));
        assertEquals(epoch(revisedStart), db.queryForObject("SELECT CAST(UNIX_TIMESTAMP(start_at)*1000 AS SIGNED) FROM assessment_task WHERE id=?",Long.class,exam));
        assertEquals("ENDED",db.queryForObject("SELECT status FROM assessment_task WHERE id=?",String.class,exam));
        assertEquals(originalResult,db.queryForMap("SELECT * FROM assessment_attempt WHERE id=?",attempt));
    }

    @Autowired org.mybatis.spring.SqlSessionTemplate sql;

    private long examEndMillis(long exam) {
        return db.queryForObject("SELECT CAST(UNIX_TIMESTAMP(end_at)*1000 AS SIGNED) FROM assessment_task WHERE id=?",Long.class,exam);
    }

    private static long epoch(LocalDateTime value) {
        return value.atZone(BusinessTime.ZONE).toInstant().toEpochMilli();
    }

    private long insert(String statement, Object... values) {
        var key = new GeneratedKeyHolder();
        db.update(connection -> {
            var sql = connection.prepareStatement(statement,Statement.RETURN_GENERATED_KEYS);
            for (int i=0;i<values.length;i++) sql.setObject(i+1,values[i]);
            return sql;
        },key);
        return key.getKey().longValue();
    }
}
