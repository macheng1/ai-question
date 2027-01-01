package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.GlobalExceptionHandler;
import com.aiquestion.controller.TrainingRecoveryController;
import com.aiquestion.repository.*;
import com.aiquestion.service.TrainingRecoveryEvidence.*;
import com.aiquestion.service.TrainingRecoveryService.DurationInput;
import com.aiquestion.service.TrainingRecoveryService.Totals;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;

class TrainingRecoveryServiceTest {
    private final TrainingRecoveryEvidence logs = mock(TrainingRecoveryEvidence.class);
    private final TrainingAudienceService audience = mock(TrainingAudienceService.class);
    private final ObjectMapper json = new ObjectMapper();
    private final long deletion = 1797000000000L;
    private final List<Deletion> chain = List.of(new Deletion(20, deletion, deletion + 1000),
            new Deletion(21, deletion + 6000, deletion + 9000));
    private final Key original = new Key(2, 101, 20);
    private TrainingRecoveryService service;
    private TrainingCorrectionRepository operations;
    private JdbcTemplate db;
    private TransactionTemplate tx;

    @BeforeEach void setup() throws Exception {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_UPPER=FALSE;TIME ZONE=Asia/Shanghai;DB_CLOSE_DELAY=-1");
        db = new JdbcTemplate(source);
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.setIsolationLevel(TransactionTemplate.ISOLATION_READ_COMMITTED);
        var cfg = new Configuration(new Environment("test", new SpringManagedTransactionFactory(), source));
        cfg.setCallSettersOnNulls(true);
        for (String file : List.of("TrainingRecoveryRepository", "TrainingCorrectionRepository",
                "TrainingRepository", "TrainingCopyRepository")) {
            try (var stream = getClass().getResourceAsStream("/mapper/" + file + ".xml")) {
                new XMLMapperBuilder(stream, cfg, file, cfg.getSqlFragments()).parse();
            }
        }
        var mapper = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(cfg));
        operations = mapper.getMapper(TrainingCorrectionRepository.class);
        service = new TrainingRecoveryService(mapper.getMapper(TrainingRecoveryRepository.class), operations,
                mapper.getMapper(TrainingRepository.class), mapper.getMapper(TrainingCopyRepository.class),
                audience, logs, new TrainingRecoveryFile(""), json);
        for (String migration : List.of("V69__training_maintenance_corrections", "V78__training_learning_recovery")) {
            db.execute(Files.readString(Path.of("src/main/resources/db/migration/" + migration + ".sql"))
                    .replace(" CHARACTER SET ascii COLLATE ascii_bin", "").replace(" JSON ", " VARCHAR "));
        }
        db.execute("""
          CREATE TABLE training(id BIGINT PRIMARY KEY,name VARCHAR,created_by BIGINT,publication_status VARCHAR,version INT,assessment_id BIGINT);
          CREATE TABLE training_audience(training_id BIGINT,employee_id BIGINT,candidate_name VARCHAR,assigned_at TIMESTAMP);
          CREATE TABLE training_video_exemption(video_id BIGINT,employee_id BIGINT, PRIMARY KEY(video_id,employee_id));
          CREATE TABLE training_video(id BIGINT PRIMARY KEY,training_id BIGINT);
          CREATE TABLE training_material(id BIGINT,training_id BIGINT);
          CREATE TABLE candidate_learning_session(id BIGINT PRIMARY KEY,employee_id BIGINT,completed_at TIMESTAMP,training_id BIGINT,task_id BIGINT);
          CREATE TABLE candidate_video_progress(session_id BIGINT,video_id BIGINT,completed BOOLEAN,studied_seconds DOUBLE);
          CREATE TABLE assessment_task(id BIGINT PRIMARY KEY,created_by BIGINT);
          CREATE TABLE assessment_participant(id BIGINT,task_id BIGINT,employee_id BIGINT);
          CREATE TABLE assessment_attempt(id BIGINT,task_id BIGINT,participant_id BIGINT,status VARCHAR,submitted_at TIMESTAMP);
          INSERT INTO training VALUES (1,'培训',7,'PUBLISHED',4,11);
          INSERT INTO training_video VALUES (22,1);
          INSERT INTO training_audience VALUES (1,2,'甲','2026-12-01'),(1,3,'乙','2026-12-01'),
            (1,4,'丙','2026-12-01'),(1,5,'丁','2026-12-01'),(1,6,'戊','2026-12-01'),(1,7,'己','2026-12-01');
          INSERT INTO candidate_learning_session VALUES (101,2,NULL,NULL,11),(102,3,'2026-12-03',NULL,11),
            (103,4,'2026-12-03',NULL,11),(104,5,NULL,NULL,11),(105,6,'2026-12-03',NULL,11);
          ALTER TABLE candidate_learning_session ADD started_at TIMESTAMP;
          INSERT INTO assessment_task VALUES(11,7);
          INSERT INTO assessment_participant VALUES(4,11,2),(5,11,3),(6,11,4),(7,11,5);
          INSERT INTO assessment_attempt VALUES (10,11,4,'SUBMITTED','2026-12-07'),(11,11,4,'PENDING_REVIEW','2026-12-22'),
            (12,11,5,'SUBMITTED','2026-12-06'),(13,11,6,'SUBMITTED','2026-12-05'),(14,11,7,'SUBMITTED','2026-12-05');
          INSERT INTO candidate_video_progress VALUES(101,22,false,3.5),(103,22,true,180);
          """);
        when(logs.scan(7,1,22)).thenReturn(new Evidence(chain, Map.of(original, 15.25, new Key(2,101,21), 88d),
                Map.of(original, deletion - 864000000), Map.of(new Key(5,104,20), 4d)));
    }

    @AfterEach void cleanup() { db.execute("SHUTDOWN"); }

    private TrainingRecoveryService.Preview preview() { return service.preview(1,7,"更换视频后恢复"); }
    private TrainingRecoveryService.Result apply(String id) {
        return tx.execute(status -> service.execute(1,7,id));
    }
    private int count(String table) { return db.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class); }

    @Test void previewClassifiesLearnersAndIgnoresUnfinishedUnknownAndSubsequentVideos() {
        var p = preview();
        assertEquals(2, p.recoverable());
        assertEquals(2, p.review());
        assertEquals(2, p.skipped());
        assertEquals(20, p.oldVideoId());
        assertEquals(22, p.currentVideoId());
        assertEquals(List.of("READY","READY","SKIP","REVIEW","REVIEW","SKIP"),
                p.rows().stream().map(TrainingRecoveryService.Row::status).toList());
        assertEquals(4d, p.rows().get(3).historicalSeconds());
        assertEquals(0, count("training_recovery_credit"));
        assertEquals(0, count("training_video_exemption"));
        assertNull(operations.lock(p.id(),7,1));
        var applied = apply(p.id());
        assertEquals(2, applied.restored());
        assertEquals(1, applied.withHours());
        assertEquals(applied, apply(p.id()));
        assertEquals(0, preview().recoverable());
        assertEquals(2, count("training_recovery_credit"));
        assertEquals(2, count("training_video_exemption"));
        assertEquals(15.25, db.queryForObject("SELECT SUM(studied_seconds) FROM training_recovery_credit", Double.class));
        assertEquals(3.5, db.queryForObject("SELECT studied_seconds FROM candidate_video_progress WHERE session_id=101", Double.class));
        assertEquals(2, count("candidate_video_progress"));
        assertEquals(5, count("assessment_attempt"));
        assertEquals(5, db.queryForObject("SELECT version FROM training", Integer.class));
        assertEquals(1, operations.history(7,1).size());
        assertEquals("RECOVERY", operations.history(7,1).get(0).get("kind"));
        assertEquals(deletion - 864000000, db.queryForObject("SELECT UNIX_TIMESTAMP(completed_at)*1000.0 FROM candidate_learning_session WHERE id=101",Long.class));
        assertEquals(1, count("candidate_learning_session WHERE id=102 AND completed_at='2026-12-03'"));
    }

    @Test void preventsCrossTenantAndCrossOperationReplayAndFailsClosed() {
        assertThrows(BusinessException.class, () -> service.preview(1,8,"核查"));
        assertThrows(BusinessException.class, () -> service.preview(1,7,"  "));
        verifyNoInteractions(logs);
        var p = preview();
        assertThrows(BusinessException.class, () -> service.execute(1,8,p.id()));
        assertThrows(BusinessException.class, () -> service.execute(2,7,p.id()));
        db.update("UPDATE training_correction SET kind='VIDEO' WHERE id=?", p.id());
        assertThrows(BusinessException.class, () -> apply(p.id()));
        db.update("UPDATE training_correction SET kind='RECOVERY', expires_at=0 WHERE id=?", p.id());
        assertThrows(BusinessException.class, () -> apply(p.id()));
        when(logs.scan(7,1,22)).thenReturn(new Evidence(List.of(),Map.of()));
        assertThrows(BusinessException.class, this::preview);
        db.update("INSERT INTO training_material VALUES (99,1)");
        assertThrows(BusinessException.class, this::preview);
        assertEquals(0, count("training_video_exemption"));
    }

    @Test void revalidatesEditedCourseAndStudyActivityAndRollsBackEntireBatchOnWriteFailure() {
        var p = preview();
        db.update("UPDATE candidate_video_progress SET studied_seconds=11 WHERE session_id=101");
        assertThrows(BusinessException.class, () -> apply(p.id()));
        var fresh = preview();
        db.update("UPDATE training SET version=5");
        assertThrows(BusinessException.class, () -> apply(fresh.id()));
        var last = preview();
        db.execute("ALTER TABLE training_recovery_credit ADD CONSTRAINT simulate_failure CHECK(employee_id <> 3)");
        assertThrows(org.springframework.dao.DataAccessException.class, () -> apply(last.id()));
        assertEquals(0, count("training_recovery_credit"));
        assertEquals(0, count("training_video_exemption"));
        assertEquals(1, count("candidate_learning_session WHERE id=101 AND completed_at IS NULL"));
        assertTrue(operations.history(7,1).isEmpty());
    }

    @Test void combinesPriorCorrectionAndAnonymousSessionSnapshotsOnceAndRequiresOriginalAssignment() {
        String prior = UUID.randomUUID().toString();
        operations.insert(prior,7,1,"培训",1,"VIDEO_HOURS","补录","{}","{}",1);
        operations.complete(prior, """
           {"videoId":20,"credits":[{"employeeId":2,"sessionId":101,"after":21.5},
             {"employeeId":3,"sessionId":999,"after":109}]}""");
        db.update("UPDATE training_correction SET applied_at='2026-12-08'");
        when(logs.scan(7,1,22)).thenReturn(new Evidence(chain, Map.of(new Key(0,101,20),15.25),
                Map.of(new Key(0,101,20),deletion-864000000)));
        var p=preview();
        assertEquals(21.5,p.rows().get(0).historicalSeconds());
        assertNull(p.rows().get(1).historicalSeconds());
        db.update("UPDATE training_audience SET assigned_at='2026-12-23' WHERE employee_id=2");
        assertThrows(BusinessException.class, () -> apply(p.id()));
        assertEquals("SKIP",preview().rows().get(0).status());
    }

    @Test void standaloneDoesNotRequireExamAndSharedExamAloneIsInsufficient() {
        db.update("INSERT INTO training VALUES (2,'共用考试',7,'PUBLISHED',1,11)");
        assertEquals(0,preview().recoverable());
        db.update("UPDATE candidate_learning_session SET completed_at='2026-12-04' WHERE id=101");
        assertEquals(1,preview().recoverable());
        db.update("UPDATE training SET assessment_id=NULL WHERE id=1");
        db.update("UPDATE candidate_learning_session SET task_id=NULL,training_id=1");
        assertEquals(3, preview().recoverable());
        assertEquals(3,apply(preview().id()).restored());
    }

    @Test void automaticAssignmentUsesOnlyAnExistingPreCompletionSessionWhenDateIsMissing() {
        db.update("UPDATE training_audience SET assigned_at=NULL");
        assertEquals(0,preview().recoverable());
        db.update("UPDATE candidate_learning_session SET started_at='2026-12-01'");
        assertEquals(2,preview().recoverable());
        db.update("UPDATE candidate_learning_session SET started_at='2026-12-10'");
        assertEquals(0,preview().recoverable());
    }

    @Test void httpEndpointsRequireManagementIdentityAndIgnoreClientSuppliedTargets() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new TrainingRecoveryController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        String base = "/management/maintenance/trainings/1/learning-recovery/";
        mvc.perform(post(base+"preview").contentType("application/json").content("{\"reason\":\"核查\"}"))
                .andExpect(jsonPath("$.success").value(false));
        var response = mvc.perform(post(base+"preview").requestAttr("managementUserId",7L)
            .contentType("application/json").content("{\"reason\":\"核查\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.recoverable").value(2))
            .andExpect(jsonPath("$.data.rows[0].historicalSeconds").value(15.25))
            .andReturn().getResponse().getContentAsString();
        String id=json.readTree(response).path("data").path("id").asText();
        mvc.perform(post(base+"execute").requestAttr("managementUserId",7L)
            .contentType("application/json").content("{\"id\":\""+id+"\",\"employeeId\":5,\"seconds\":999}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.restored").value(2))
            .andExpect(jsonPath("$.data.previousVersion").value(4));
        assertEquals(0,count("training_recovery_credit WHERE employee_id=5 OR studied_seconds=999"));
    }

    private static final DurationInput RUNTIME = new DurationInput(20, 90.125, "旧视频文件元数据");

    private TrainingRecoveryService.Preview prepare(TrainingRecoveryService.Preview estimate) {
        return service.preview(1,7,"更换原片",estimate.duration(),estimate.fingerprint());
    }

    @Test void estimateIsReadOnlyAndOnlyUnknownEligibleTimeIsProrated() throws Exception {
        db.update("INSERT INTO candidate_video_progress VALUES(102,22,false,12.25)");
        var basic = service.estimate(1,7,"更换原片",null);
        assertNull(basic.id());
        assertEquals(1,basic.durationCandidateCount());
        assertEquals(new Totals(1,15.25,0,0,1), basic.totals());
        var e = service.estimate(1,7,"更换原片",RUNTIME);
        assertNull(e.id());
        assertEquals(0,count("training_correction"));
        assertEquals(0,count("training_recovery_credit"));
        assertEquals(0,count("training_video_exemption"));
        assertEquals(new Totals(1,15.25,1,77.875,0),e.totals());
        assertNotEquals(e.fingerprint(),basic.fingerprint());
        assertEquals(15.25,e.rows().get(0).historicalSeconds());
        assertNull(e.rows().get(0).estimatedSeconds());
        assertNull(e.rows().get(1).historicalSeconds());
        assertEquals(77.875,e.rows().get(1).estimatedSeconds());
        assertTrue(e.rows().subList(2,6).stream().allMatch(r->r.estimatedSeconds()==null));
        assertThrows(BusinessException.class, ()->apply(e.fingerprint()));
        var p=prepare(e);
        assertEquals(e.fingerprint(),p.fingerprint());
        assertEquals(0,count("training_recovery_credit"));
        var result=apply(p.id());
        assertEquals(2,result.withHours());
        assertEquals(e.totals(),result.totals());
        assertEquals(RUNTIME,result.duration());
        assertEquals(result,apply(p.id()));
        assertEquals(0,service.estimate(1,7,"更换原片",RUNTIME).recoverable());
        assertEquals(1,count("training_recovery_credit WHERE session_id=102 AND studied_seconds=77.875"));
        assertEquals(1,count("candidate_video_progress WHERE session_id=102 AND studied_seconds=12.25 AND completed=false"));
        assertEquals(1,count("training_recovery_credit WHERE session_id=101 AND studied_seconds=15.25"));
        assertEquals(5,count("assessment_attempt"));
        var audit=json.readTree(db.queryForObject("SELECT request_json FROM training_correction", String.class));
        assertEquals("旧视频文件元数据",audit.path("duration").path("source").asText());
        assertEquals(77.875,audit.path("actions").get(1).path("estimatedSeconds").asDouble());
        assertTrue(audit.path("actions").get(0).path("estimatedSeconds").isNull());
    }

    @Test void onlyAnUnchangedEstimateCanPrepareDurationCredits() {
        assertThrows(BusinessException.class,()->service.estimate(1,8,"更换原片",RUNTIME));
        for (var bad : List.of(new DurationInput(22,99,"新片"),new DurationInput(21,99,"中间版本"),
                new DurationInput(20,0,"来源"), new DurationInput(20,-1,"来源"),
                new DurationInput(20,Double.NaN,"来源"), new DurationInput(20,Double.POSITIVE_INFINITY,"来源"),
                new DurationInput(20,1.0001,"来源"), new DurationInput(20,86400.001,"来源"),
                new DurationInput(20,4,null),new DurationInput(20,4,"   "),new DurationInput(20,4,"a".repeat(201)))) {
            assertThrows(BusinessException.class,()->service.estimate(1,7,"更换原片",bad));
        }
        var e=service.estimate(1,7,"更换原片",RUNTIME);
        assertThrows(BusinessException.class,()->service.preview(1,7,"更换原片",RUNTIME,null));
        assertThrows(BusinessException.class,()->service.preview(1,7,"新原因",RUNTIME,e.fingerprint()));
        assertThrows(BusinessException.class,()->service.preview(1,7,"更换原片",new DurationInput(20,12,"来源"),e.fingerprint()));
        assertThrows(BusinessException.class,()->service.preview(1,7,"更换原片",null,e.fingerprint()));
        db.update("INSERT INTO candidate_video_progress VALUES(102,22,false,1)");
        assertThrows(BusinessException.class,()->prepare(e));
        assertEquals(0,count("training_correction"));
        var prepared=prepare(service.estimate(1,7,"更换原片",RUNTIME));
        db.update("UPDATE candidate_video_progress SET studied_seconds=4 WHERE session_id=102");
        assertThrows(BusinessException.class,()->apply(prepared.id()));
        assertEquals(0,count("training_recovery_credit"));
        assertEquals(0,count("training_video_exemption"));
    }

    @Test void supplementPreviouslyRecoveredStatusWithoutNewExemptionAndKeepOriginalAuditReference() throws Exception {
        var first=preview();
        apply(first.id());
        assertEquals(1,count("training_recovery_credit WHERE studied_seconds IS NULL"));
        var baseline=service.estimate(1,7,"更换原片",null);
        assertEquals(0,baseline.recoverable());
        assertEquals(1,baseline.durationCandidateCount());
        var e=service.estimate(1,7,"更换原片",RUNTIME);
        assertEquals(1,e.recoverable());
        assertEquals(new Totals(0,0,1,90.125,0),e.totals());
        var p=prepare(e);
        assertEquals(1,apply(p.id()).restored());
        assertEquals(2,count("training_recovery_credit"));
        assertEquals(2,count("training_video_exemption"));
        assertEquals(1,count("training_recovery_credit WHERE session_id=102 AND studied_seconds=90.125"));
        assertEquals(0,service.estimate(1,7,"更换原片",RUNTIME).recoverable());
        var audit=json.readTree(db.queryForObject("SELECT request_json FROM training_correction WHERE id=?",String.class,p.id()));
        assertEquals(first.id(),audit.path("actions").get(0).path("before").path("missingOperation").asText());
    }

    @Test void supplementRequiresTheSameEnterpriseAndTrainingAtEstimateAndExecution() {
        var first = preview();
        apply(first.id());
        var plan = prepare(service.estimate(1,7,"更换原片",RUNTIME));
        assertEquals(1, plan.recoverable());

        db.update("UPDATE training_correction SET owner_id=8 WHERE id=?", first.id());
        assertEquals(0, service.estimate(1,7,"更换原片",RUNTIME).recoverable());
        assertThrows(BusinessException.class, () -> apply(plan.id()));

        db.update("UPDATE training_correction SET owner_id=7, training_id=2 WHERE id=?", first.id());
        assertEquals(0, service.estimate(1,7,"更换原片",RUNTIME).recoverable());
        assertThrows(BusinessException.class, () -> apply(plan.id()));
        assertEquals(1, count("training_recovery_credit WHERE session_id=102 AND studied_seconds IS NULL"));
        assertEquals(2, count("training_video_exemption"));
    }

    @Test void recoveredStatusPrefersNewEvidenceAndNeverOverwritesAnExistingCredit() {
        apply(preview().id());
        when(logs.scan(7,1,22)).thenReturn(new Evidence(chain,Map.of(new Key(3,102,20),12.3)));
        var estimate=service.estimate(1,7,"更换原片",null);
        assertEquals(1,estimate.totals().historicalCount());
        var p=prepare(estimate);
        db.update("UPDATE training_recovery_credit SET studied_seconds=3.5 WHERE session_id=102");
        assertThrows(BusinessException.class,()->apply(p.id()));
        assertEquals(1,count("training_recovery_credit WHERE studied_seconds=3.5"));
    }

    @Test void noExtraSecondsWhenNewPlaybackAlreadyCoversRuntime() {
        db.update("INSERT INTO candidate_video_progress VALUES (102,22,false,98.7)");
        var e=service.estimate(1,7,"更换原片",RUNTIME);
        assertEquals(0d,e.rows().get(1).estimatedSeconds());
        assertEquals(new Totals(1,15.25,0,0,1),e.totals());
        apply(prepare(e).id());
        assertEquals(1,count("training_recovery_credit WHERE session_id=102 AND studied_seconds=0"));
        assertEquals(1,count("candidate_video_progress WHERE session_id=102 AND studied_seconds=98.7"));
        assertEquals(0,service.estimate(1,7,"更换原片",RUNTIME).recoverable());
    }

    private void priorDuration(int video, double duration, String applied) {
        String id=UUID.randomUUID().toString();
        operations.insert(id,7,1,"培训",1,"VIDEO_HOURS","补录","{}","{}",1);
        operations.complete(id,"{\"videoId\":"+video+",\"duration\":"+duration+",\"credits\":[]}");
        db.update("UPDATE training_correction SET applied_at=? WHERE id=?",applied,id);
    }

    @Test void suggestionUsesOnlyVerifiedFirstVideoDurationAndRejectsConflicts() {
        priorDuration(21,777,"2026-12-08");
        priorDuration(20,555,"2026-12-31");
        assertNull(service.estimate(1,7,"更换原片",null).suggestedDurationSeconds());
        priorDuration(20,90.12499,"2026-12-08");
        assertEquals(90.125,service.estimate(1,7,"更换原片",null).suggestedDurationSeconds());
        assertEquals(1,service.estimate(1,7,"更换原片",RUNTIME).totals().estimatedCount());
        assertThrows(BusinessException.class,()->service.estimate(1,7,"更换原片",new DurationInput(20,42,"错误")));
        priorDuration(20,12,"2026-12-09");
        assertThrows(BusinessException.class,()->service.estimate(1,7,"更换原片",RUNTIME));
        assertNull(service.estimate(1,7,"更换原片",null).suggestedDurationSeconds());
    }

    @Test void estimateEndpointCannotBeUsedAsAnExecutionToken() throws Exception {
        var mvc=MockMvcBuilders.standaloneSetup(new TrainingRecoveryController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        String url="/management/maintenance/trainings/1/learning-recovery/";
        var input=new HashMap<String,Object>();
        input.put("reason","更换原片");
        input.put("duration",RUNTIME);
        var resp=mvc.perform(post(url+"estimate").requestAttr("managementUserId",7L)
                .contentType("application/json").content(json.writeValueAsBytes(input)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").doesNotExist())
                .andExpect(jsonPath("$.data.totals.estimatedSeconds").value(90.125))
                .andReturn().getResponse().getContentAsByteArray();
        assertEquals(0,count("training_correction"));
        input.put("fingerprint",json.readTree(resp).path("data").path("fingerprint").asText());
        var prepared=mvc.perform(post(url+"preview").requestAttr("managementUserId",7L)
                .contentType("application/json").content(json.writeValueAsBytes(input)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").isString())
                .andReturn().getResponse().getContentAsByteArray();
        var id=json.readTree(prepared).path("data").path("id").asText();
        mvc.perform(post(url+"execute").requestAttr("managementUserId",7L)
                .contentType("application/json").content("{\"id\":\""+id+"\",\"seconds\":990}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totals.estimatedSeconds").value(90.125));
        assertEquals(1,count("training_recovery_credit WHERE studied_seconds=90.125"));
    }
}
