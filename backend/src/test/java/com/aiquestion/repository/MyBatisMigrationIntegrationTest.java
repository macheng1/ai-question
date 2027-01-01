package com.aiquestion.repository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aiquestion.common.BusinessException;
import com.aiquestion.security.*;
import com.aiquestion.service.*;
import com.aiquestion.storage.FileStorageService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** Run only against an explicitly supplied disposable MySQL database; JDBC is used solely for fixtures/assertions. */
@SpringBootTest(properties = {"storage.provider=aliyun", "spring.mail.host=localhost", "training.preview.enabled=false", "training.video-cache-max-bytes=0"})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "MYBATIS_TEST_URL", matches = ".+aiquestion_mybatis_test.*")
class MyBatisMigrationIntegrationTest {
  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    String url = System.getenv("MYBATIS_TEST_URL");
    if (url == null || !url.startsWith("jdbc:mysql://127.0.0.1:") || !url.contains("/aiquestion_mybatis_test?"))
      throw new IllegalStateException("Only an explicitly named local disposable database is allowed");
    registry.add("spring.datasource.url", () -> url);
    registry.add("spring.datasource.username", () -> "root");
    registry.add("spring.datasource.password", () -> System.getenv("MYBATIS_TEST_PASSWORD"));
  }

  @Autowired QuestionItemRepository questionItems;
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;
  @Autowired DataSource dataSource;
  @Autowired JwtTokenService tokens;
  @Autowired TrainingService trainings;
  @Autowired TrainingExamTransferService examTransfers;
  @Autowired TrainingVideoCorrection videoCorrections;
  @Autowired PreparedVideoRepository preparedRepo;
  @Autowired PreparedTrainingVideos preparedVideos;
  @Autowired TrainingCopyService copies;
  @Autowired RequiredTrainingAssignmentService automaticAssignments;
  @Autowired PreOnboardingExpiryJob expiryJob;
  @Autowired PreOnboardingResultService hrResults;
  @Autowired CandidateLearningService learning;
  @Autowired MaterialLearningService reading;
  @Autowired TrainingMaterialService trainingMaterials;
  @Autowired MaterialPreviewService previews;
  @Autowired org.apache.ibatis.session.SqlSessionFactory sqlSessions;
  @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
  @Autowired TrainingLogService trainingLogs;
  @Autowired LearnerRecordService learnerRecords;
  @Autowired PublicExamService publicExams;
  @Autowired AssessmentRosterService assessmentRoster;
  @MockitoBean com.aiquestion.integration.TrainingReminderMailer mailer;
  @MockitoBean FileStorageService storage;
  @MockitoBean TrainingFileCopyService files;

  private static final AtomicInteger SEQUENCE = new AtomicInteger(new java.security.SecureRandom().nextInt(90_000_000));
  private JdbcTemplate jdbc;
  private long owner, department, employee;
  private String phone, authorization;

  @BeforeEach void fixtures() {
    jdbc = new JdbcTemplate(dataSource);
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    phone = "139" + String.format("%08d", SEQUENCE.incrementAndGet());
    owner = insert("INSERT INTO app_user(name,phone,password_hash,unit_name,role_code,created_at,updated_at) VALUES(?,?,?,'Mapper Test','ADMIN',CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))",
        "mapper-" + suffix, "138" + String.format("%08d", SEQUENCE.incrementAndGet()), "unused-test-hash");
    department = insert("INSERT INTO organization_department(created_by,name) VALUES(?,?)", owner, "研发-" + suffix);
    employee = insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'测试学员',?)", owner, department, phone);
    authorization = "Bearer " + tokens.issue(new AccountIdentity(owner, AccountType.ADMIN, owner)).accessToken();
  }

  @Test void notificationsTrackFinalizedBatchesIndependentlyOfEmployeeRows() throws Exception {
    var path = "/management/notifications";
    var sql = "INSERT INTO pre_onboarding_batch(enterprise_id,source_system,batch_code,status,total_count,created_count,failed_count,created_at) "
        + "VALUES(?, 'HR', ?, ?, ?, ?, ?, '2026-12-18 09:00:00')";
    long first = insert(sql, owner, "A", "COMPLETED", 1, 1, 0);
    long partial = insert(sql, owner, "B", "PARTIAL", 3, 2, 1);
    long failed = insert(sql, owner, "C", "FAILED", 2, 0, 2);
    long pending = insert(sql, owner, "D", "PROCESSING", 1, 0, 0);
    long other = insert(sql, -owner, "E", "COMPLETED", 1, 1, 0);
    var page = request(get(path).param("pageSize", "2").header("Authorization", authorization), Map.of());
    assertEquals(3, page.path("total").asInt());
    assertEquals(3, page.path("unreadCount").asInt());
    assertEquals(Long.toString(failed), page.at("/rows/0/id").textValue());
    assertEquals(2, page.at("/rows/0/failed").asInt());
    assertEquals("PARTIAL", page.at("/rows/1/status").textValue());
    assertFalse(page.at("/rows/1/read").booleanValue());
    for (long id : List.of(pending, other)) {
      mvc.perform(post(path + "/" + id + "/read").header("Authorization", authorization))
          .andExpect(status().isNotFound());
    }
    for (int repeat = 0; repeat < 2; repeat++) {
      assertEquals(2, request(post(path + "/" + first + "/read").header("Authorization", authorization),
          Map.of()).path("unreadCount").asInt());
    }
    var ids = request(get(path + "/unread-ids").header("Authorization", authorization), Map.of());
    assertEquals(json.valueToTree(List.of(Long.toString(partial), Long.toString(failed))), ids);
    var snapshot = Map.of("ids", ids);
    assertEquals(0, request(post(path + "/read-all").header("Authorization", authorization),
        snapshot).path("unreadCount").asInt());
    jdbc.update("UPDATE pre_onboarding_batch SET status='COMPLETED' WHERE id=?", pending);
    insert(sql, owner, "F", "COMPLETED", 1, 1, 0);
    assertEquals(2, request(post(path + "/read-all").header("Authorization", authorization),
        snapshot).path("unreadCount").asInt());
    assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM pre_onboarding_batch_read WHERE admin_id=?", Integer.class, owner));
    assertEquals(2, request(get(path + "/unread-count").header("Authorization", authorization),
        Map.of()).path("unreadCount").asInt());
  }

  @Test void correctionPreviewChecksVersionAndExpiryAndConfirmationIsIdempotent() throws Exception {
    long id = createTraining(null, false);
    String path = "/management/maintenance/trainings/" + id + "/corrections";
    int version = jdbc.queryForObject("SELECT version FROM training WHERE id=?", Integer.class, id);
    var change = Map.of("kind","TIME","reason","修正截止时间","version",version,
        "startAt", LocalDateTime.now().minusDays(2).withNano(0).toString(),
        "endAt", LocalDateTime.now().plusDays(5).withNano(0).toString());
    String first = request(post(path+"/preview").header("Authorization",authorization), change).path("id").asText();
    String second = request(post(path+"/preview").header("Authorization",authorization), change).path("id").asText();
    String expired = request(post(path+"/preview").header("Authorization",authorization), change).path("id").asText();
    jdbc.update("UPDATE training_correction SET expires_at=0 WHERE id=?",expired);
    mvc.perform(post(path+"/"+expired+"/execute").header("Authorization",authorization)).andExpect(status().isBadRequest());
    var applied = request(post(path+"/"+first+"/execute").header("Authorization",authorization), Map.of());
    assertEquals(applied, request(post(path+"/"+first+"/execute").header("Authorization",authorization), Map.of()));
    mvc.perform(post(path+"/"+second+"/execute").header("Authorization",authorization)).andExpect(status().isBadRequest());
    var history = request(get(path).header("Authorization",authorization), Map.of());
    assertEquals(1,history.size());
    assertEquals("修正截止时间",history.get(0).path("reason").asText());
    assertEquals(applied,history.get(0).path("impact"));
  }

  @Test void scopeCorrectionTrimsUntouchedAssignmentsThroughMaintenanceOnly() throws Exception {
    createConcurrentExamEmployee();
    long id = createTraining(null, false);
    String path = "/management/maintenance/trainings/" + id + "/corrections";
    var change = Map.of("kind","SCOPE","reason","纠正误选人员","scope",Map.of("type","USERS","ids",List.of(employee)),
        "version",jdbc.queryForObject("SELECT version FROM training WHERE id=?", Integer.class, id));
    var preview = request(post(path+"/preview").header("Authorization",authorization), change);
    assertEquals(1,preview.path("impact").path("counts").path("removed").asInt());
    var result = request(post(path+"/"+preview.path("id").asText()+"/execute").header("Authorization",authorization), Map.of());
    assertEquals(1,result.path("removed").asInt());
    assertEquals(List.of(employee),jdbc.queryForList("SELECT employee_id FROM training_audience WHERE training_id=?",Long.class,id));
  }

  @Test void employeeInsertReturnsGeneratedIdAndNullableFieldsWithoutChangingOtherTenants() throws Exception {
    String nextPhone = "137" + String.format("%08d", SEQUENCE.incrementAndGet());
    var saved = request(post("/management/employees").header("Authorization", authorization),
        Map.of("name", "新增学员", "phone", nextPhone, "departmentId", department));
    long id = saved.path("id").asLong();
    assertTrue(id > 0);
    assertEquals(owner, jdbc.queryForObject("SELECT created_by FROM organization_employee WHERE id=?", Long.class, id));
    assertEquals("EXTERNAL", saved.path("learnerType").asText());
    assertTrue(saved.has("email"));
    assertTrue(saved.get("email").isNull());
    assertTrue(saved.has("employeeNo"));
    var list = json.readTree(mvc.perform(get("/management/employees").header("Authorization", authorization))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
    assertEquals(2, list.size());
    mvc.perform(put("/management/employees/999999999").header("Authorization", authorization)
        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("name", "不存在", "phone", nextPhone, "departmentId", department, "status", "ACTIVE"))))
        .andExpect(status().isNotFound());
  }

  @Test void trainingSaveAndLearnerConfirmationPreserveOwnershipAndResponseKeys() throws Exception {
    long training = createTraining(null, false);
    var detail = trainings.get(training, owner);
    assertTrue(detail.containsKey("assessmentId"));
    assertNull(detail.get("assessmentId"));
    assertEquals(training, ((Number) detail.get("id")).longValue());
    assertThrows(BusinessException.class, () -> trainings.get(training, owner + 100000));
    var identity = request(post("/learner/session"), Map.of("type", "TRAINING", "id", training, "name", "测试学员", "phone", phone));
    assertEquals(employee, identity.path("userId").asLong());
    String learner = "Bearer " + identity.path("token").path("accessToken").asText();
    mvc.perform(get("/management/trainings").header("Authorization", learner)).andExpect(status().isForbidden());
    mvc.perform(get("/learner/me").header("Authorization", authorization)).andExpect(status().isForbidden());
    jdbc.update("UPDATE organization_employee SET status='INACTIVE' WHERE id=?", employee);
    mvc.perform(get("/learner/me").header("Authorization", learner)).andExpect(status().isUnauthorized());
  }

  @Test void copyPreservesMaterialsWithoutCreatingOrLinkingAnyExamOrPaper() throws Exception {
    long exam = createExam();
    long training = createTraining(exam, true);
    long material = material(training);
    when(files.copyMaterial(anyMap())).thenReturn("eds:training-materials/copied.pdf");
    long paperCount = jdbc.queryForObject("SELECT COUNT(*) FROM test_paper WHERE created_by=?", Long.class, owner);
    long examCount = jdbc.queryForObject("SELECT COUNT(*) FROM assessment_task WHERE created_by=?", Long.class, owner);
    var copy = copies.copy(training, owner);
    long copied = ((Number) copy.get("id")).longValue();
    assertNotEquals(training, copied);
    assertNull(copy.get("assessmentId"));
    assertEquals("STANDALONE", copy.get("purpose"));
    assertEquals(examCount, jdbc.queryForObject("SELECT COUNT(*) FROM assessment_task WHERE created_by=?", Long.class, owner));
    assertEquals(paperCount, jdbc.queryForObject("SELECT COUNT(*) FROM test_paper WHERE created_by=?", Long.class, owner));
    assertNull(jdbc.queryForMap("SELECT copied_assessment_id FROM training WHERE id=?", copied).get("copied_assessment_id"));
    assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM training_audience WHERE training_id=?", Integer.class, copied));
    var copiedMaterial = jdbc.queryForMap("SELECT id,storage_key FROM training_material WHERE training_id=?", copied);
    assertNotEquals(material, ((Number) copiedMaterial.get("id")).longValue());
    assertEquals("eds:training-materials/copied.pdf", copiedMaterial.get("storage_key"));
    assertEquals(List.of(5, 5), jdbc.queryForList("SELECT required_seconds FROM training_material_page WHERE material_id=? ORDER BY page_number", Integer.class, copiedMaterial.get("id")));
    verify(storage, never()).delete(anyString());
    var secondCopy = request(post("/management/trainings/" + training + "/copy").header("Authorization", authorization), Map.of("sourceVersion", trainings.get(training, owner).get("version"), "training", trainingCommand(null, true)));
    assertTrue(secondCopy.path("assessmentId").isNull());
    assertNotEquals(copied, secondCopy.path("id").asLong());
    assertEquals(examCount, jdbc.queryForObject("SELECT COUNT(*) FROM assessment_task WHERE created_by=?", Long.class, owner));
    assertEquals(paperCount, jdbc.queryForObject("SELECT COUNT(*) FROM test_paper WHERE created_by=?", Long.class, owner));
  }

  @Test void sharedVideoHasIndependentProgressAndOnlyFinalCommittedRemovalDeletesFile() throws Exception {
    long source = createTraining(null, true);
    String path = "oss:training-videos/" + UUID.randomUUID() + ".mp4";
    trainings.addVideo(source, owner, "课程", path, "video/mp4");
    long sourceVideo = jdbc.queryForObject("SELECT id FROM training_video WHERE training_id=?", Long.class, source);
    jdbc.update("INSERT INTO training_video_progress(video_id,user_id,position_seconds,completed) VALUES(?,?,30,true)", sourceVideo, owner);
    long copy = ((Number) copies.copy(source, owner).get("id")).longValue();
    long copyVideo = jdbc.queryForObject("SELECT id FROM training_video WHERE training_id=? AND storage_path=?", Long.class, copy, path);
    assertNotEquals(sourceVideo, copyVideo);
    assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM training_video_progress WHERE video_id=?", Integer.class, copyVideo));
    long secondCopy = ((Number) copies.copy(copy, owner).get("id")).longValue();
    trainings.removeVideo(copy, copyVideo, owner);
    trainings.delete(source, owner);
    assertEquals(path, jdbc.queryForObject("SELECT storage_path FROM training_video WHERE training_id=?", String.class, secondCopy));
    verifyNoInteractions(storage, files);
    var transaction = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
    transaction.executeWithoutResult(status -> {
      trainings.delete(secondCopy, owner);
      status.setRollbackOnly();
    });
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM training_video WHERE training_id=?", Integer.class, secondCopy));
    verifyNoInteractions(storage);
    trainings.delete(secondCopy, owner);
    verify(storage).delete(path);
  }

  @Test void concurrentRemovalOfSourceAndCopyCleansSharedVideoOnce() throws Exception {
    long source = createTraining(null, true);
    String path = "eds:training-videos/" + UUID.randomUUID() + ".mp4";
    trainings.addVideo(source, owner, "课程", path, "video/mp4");
    long copy = ((Number) copies.copy(source, owner).get("id")).longValue();
    long video = jdbc.queryForObject("SELECT id FROM training_video WHERE training_id=?", Long.class, copy);
    var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
    var start = new java.util.concurrent.CyclicBarrier(2);
    try {
      var removeSource = pool.submit(() -> { start.await(); trainings.delete(source, owner); return null; });
      var removeCopy = pool.submit(() -> { start.await(); trainings.removeVideo(copy, video, owner); return null; });
      removeSource.get(15, java.util.concurrent.TimeUnit.SECONDS);
      removeCopy.get(15, java.util.concurrent.TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }
    assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM training_video WHERE storage_path=?", Integer.class, path));
    verify(storage).delete(path);
  }

  @Test void copyFailureRollsBackDatabaseRowsAndDeletesOnlyNewFiles() throws Exception {
    long training = createTraining(createExam(), true);
    material(training);
    material(training);
    long count = jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner);
    long exams = jdbc.queryForObject("SELECT COUNT(*) FROM assessment_task WHERE created_by=?", Long.class, owner);
    when(files.copyMaterial(anyMap())).thenReturn("eds:training-materials/rollback.pdf").thenThrow(new IllegalStateException("simulated storage failure"));
    assertThrows(IllegalStateException.class, () -> copies.copy(training, owner));
    assertEquals(count, jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner));
    assertEquals(exams, jdbc.queryForObject("SELECT COUNT(*) FROM assessment_task WHERE created_by=?", Long.class, owner));
    verify(storage).delete("eds:training-materials/rollback.pdf");
    assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM training_material WHERE training_id=?", Integer.class, training));
  }

  @Test void documentProgressChecksOrderHeartbeatOwnershipAndServerClock() throws Exception {
    long training = createTraining(null, false);
    long material = material(training);
    var session = learning.learning(-training, "测试学员", phone);
    String token = session.get("token").toString();
    assertEquals(employee, jdbc.queryForObject("SELECT employee_id FROM candidate_learning_session WHERE token=?", Long.class, token));
    assertThrows(BusinessException.class, () -> reading.authorize(-training, material, token, 2));
    assertThrows(BusinessException.class, () -> reading.session(-training, UUID.randomUUID().toString()));
    var initial = reading.heartbeat(-training, material, 1, token, null, 0);
    String heartbeat = initial.get("heartbeatToken").toString();
    jdbc.update("UPDATE candidate_material_progress SET last_seen=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 6 SECOND) WHERE material_id=?", material);
    jdbc.update("UPDATE learning_clock SET credited_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 6 SECOND) WHERE employee_id=?", employee);
    var credited = reading.heartbeat(-training, material, 1, token, heartbeat, 5);
    assertEquals(5.0, ((Number) credited.get("studiedSeconds")).doubleValue(), 0.01);
    assertEquals(true, credited.get("completed"));
    assertTrue(reading.authorize(-training, material, token, 2) > 0);
    assertEquals(credited, reading.heartbeat(-training, material, 1, token, heartbeat, 5));
    assertThrows(BusinessException.class, () -> reading.heartbeat(-training, material, 1, token, heartbeat, 4));
    assertThrows(BusinessException.class, () -> learning.requireComplete(-training, "测试学员", phone));
  }

  @Test void renamedLearnerResumesAssignedMaterialsAndKeepsOriginalProgress() throws Exception {
    long training = createTraining(null, false);
    long material = material(training);
    long video = insert("INSERT INTO training_video(training_id,title,storage_path,content_type) VALUES(?,'课程视频','test.mp4','video/mp4')", training);
    String token = learning.learning(-training, "测试学员", phone).get("token").toString();
    long session = reading.authorize(-training, material, token, 1);
    jdbc.update("UPDATE candidate_video_progress SET completed=TRUE WHERE session_id=? AND video_id=?", session, video);
    String newPhone = "137" + String.format("%08d", SEQUENCE.incrementAndGet());
    jdbc.update("UPDATE organization_employee SET name=?,phone=? WHERE id=?", "改名学员", newPhone, employee);
    var learner = "Bearer " + tokens.issue(new AccountIdentity(employee, AccountType.EMPLOYEE, owner)).accessToken();
    var resumed = request(post("/public/courses/" + training + "/learning").header("Authorization", learner),
        Map.of("name", "改名学员", "phone", newPhone));
    assertEquals(token, resumed.path("token").asText());
    assertEquals(material, resumed.path("materials").get(0).path("id").asLong());
    assertEquals(session, ((Number) learning.video(-training, video, token).get("session_id")).longValue());
    assertEquals(session, reading.authorize(-training, material, token, 1));
    assertThrows(BusinessException.class, () -> learning.requireComplete(-training, employee));
    jdbc.update("INSERT INTO candidate_material_progress(session_id,material_id,page_number,completed) VALUES(?,?,1,TRUE),(?,?,2,TRUE)", session, material, session, material);
    assertTrue(request(post("/public/courses/" + training + "/complete").header("Authorization", learner), Map.of("token", token)).path("completed").asBoolean());
    assertNotNull(jdbc.queryForMap("SELECT completed_at FROM candidate_learning_session WHERE id=?",session).get("completed_at"));
    mvc.perform(get("/learner/trainings/" + training + "/review").header("Authorization", learner)).andExpect(status().isOk());
    long replacement = insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'测试学员',?)", owner, department, phone);
    assertThrows(BusinessException.class, () -> learning.learning(-training, "测试学员", phone));
    var replacementToken = "Bearer " + tokens.issue(new AccountIdentity(replacement, AccountType.EMPLOYEE, owner)).accessToken();
    mvc.perform(post("/public/courses/" + training + "/complete").header("Authorization", replacementToken)
        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("token",token))))
        .andExpect(status().isForbidden());
  }

  @Test void failedAudienceValidationRollsBackNewTraining() throws Exception {
    long before = jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner);
    var command = trainingCommand(null, false);
    command.put("audience", Map.of("type", "USERS", "ids", List.of(999999999L)));
    mvc.perform(post("/management/trainings").header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON)
        .content(json.writeValueAsString(command))).andExpect(status().isBadRequest());
    assertEquals(before, jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner));
  }

  @Test void mistakesIncludeUnansweredSnapshotQuestionsAndOnlyLatestVisibleSubmission() {
    long exam = createExam();
    jdbc.update("UPDATE assessment_task SET show_result_immediately=1 WHERE id=?", exam);
    long bank = insert("INSERT INTO question_bank(name,category,created_by,created_at,updated_at) VALUES('错题回归','安全',?,CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))", owner);
    long correct = insert("INSERT INTO question_item(bank_id,question_type,stem,answer_text,score,created_by) VALUES(?,'SINGLE','正确题','A',25,?)", bank, owner);
    long wrong = insert("INSERT INTO question_item(bank_id,question_type,stem,answer_text,score,created_by) VALUES(?,'SINGLE','错误题','A',25,?)", bank, owner);
    long skipped = insert("INSERT INTO question_item(bank_id,question_type,stem,answer_text,score,created_by) VALUES(?,'MULTIPLE','未答题','A,B',25,?)", bank, owner);
    long cleared = insert("INSERT INTO question_item(bank_id,question_type,stem,answer_text,score,created_by) VALUES(?,'JUDGE','清空题','TRUE',25,?)", bank, owner);
    long participant = insert("INSERT INTO assessment_participant(task_id,candidate_name,phone,employee_id) VALUES(?,'测试学员',?,?)", exam, phone, employee);
    long attempt = insert("INSERT INTO assessment_attempt(task_id,participant_id,attempt_no,status,started_at) VALUES(?,?,1,'IN_PROGRESS',CURRENT_TIMESTAMP(3))", exam, participant);
    for (long q : List.of(correct, wrong, skipped, cleared))
      jdbc.update("INSERT INTO assessment_attempt_question(attempt_id,question_id,score) VALUES(?,?,25)", attempt, q);
    jdbc.update("INSERT INTO assessment_answer(attempt_id,question_id,answer_text,is_correct,score) VALUES(?,?,'A',1,25),(?,?,'B',0,0),(?,?,'',0,0)", attempt, correct, attempt, wrong, attempt, cleared);
    var identity = new AccountIdentity(employee, AccountType.EMPLOYEE, owner);
    assertTrue(learnerRecords.mistakes(identity).isEmpty());
    jdbc.update("UPDATE assessment_attempt SET status='SUBMITTED',submitted_at=CURRENT_TIMESTAMP(3) WHERE id=?", attempt);
    var mistakes = learnerRecords.mistakes(identity);
    assertEquals(3, mistakes.size());
    assertEquals(Set.of(wrong, skipped, cleared), mistakes.stream().map(r -> ((Number)r.get("questionId")).longValue()).collect(java.util.stream.Collectors.toSet()));
    assertEquals("", mistakes.stream().filter(r -> ((Number)r.get("questionId")).longValue()==skipped).findFirst().orElseThrow().get("userAnswer"));
    assertEquals(3, mistakes.stream().map(r -> r.get("id")).distinct().count());
    jdbc.update("UPDATE assessment_task SET show_result_immediately=0 WHERE id=?", exam);
    assertTrue(learnerRecords.mistakes(identity).isEmpty());
    jdbc.update("UPDATE assessment_task SET show_result_immediately=1 WHERE id=?", exam);
    long retry = insert("INSERT INTO assessment_attempt(task_id,participant_id,attempt_no,status,started_at) VALUES(?,?,2,'IN_PROGRESS',CURRENT_TIMESTAMP(3))", exam, participant);
    jdbc.update("INSERT INTO assessment_attempt_question(attempt_id,question_id,score) VALUES(?,?,100)", retry, correct);
    assertEquals(3, learnerRecords.mistakes(identity).size());
    jdbc.update("UPDATE assessment_attempt SET status='SUBMITTED',submitted_at=CURRENT_TIMESTAMP(3) WHERE id=?", retry);
    var latest = learnerRecords.mistakes(identity);
    assertEquals(1, latest.size());
    assertEquals(correct, ((Number)latest.get(0).get("questionId")).longValue());
    assertEquals("", latest.get(0).get("userAnswer"));
    assertTrue(learnerRecords.mistakes(new AccountIdentity(employee, AccountType.EMPLOYEE, owner + 99999)).isEmpty());
  }

  @Test void differentCandidatesCanStartTheSameExamBeforeFirstCommit() throws Exception {
    long exam=createExam();
    var entered=new java.util.concurrent.CountDownLatch(1);
    var release=new java.util.concurrent.CountDownLatch(1);
    var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      var first=pool.submit(()->readingTransaction().execute(status->{
        var result=publicExams.start(exam,new com.aiquestion.controller.PublicExamController.CandidateCommand("测试学员",phone));
        entered.countDown();awaitRelease(release);return result;
      }));
      assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS));
      String otherPhone = createConcurrentExamEmployee();
      var second=pool.submit(()->publicExams.start(exam,new com.aiquestion.controller.PublicExamController.CandidateCommand("另一学员",otherPhone)));
      assertNotNull(second.get(3,java.util.concurrent.TimeUnit.SECONDS));
      release.countDown();first.get(5,java.util.concurrent.TimeUnit.SECONDS);
      assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM assessment_attempt WHERE task_id=?",Integer.class,exam));
    } finally {release.countDown();pool.shutdownNow();pool.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS);}
  }

  @Test void differentCandidatesCanSaveAnswersBeforeFirstCommit() throws Exception {
    long exam=createExam(), question=examQuestion(exam);
    long firstAttempt=startAttempt(exam,"测试学员",phone), secondAttempt=startAttempt(exam,"另一学员",createConcurrentExamEmployee());
    var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
    var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      var first=pool.submit(()->readingTransaction().execute(status->{
        publicExams.answer(firstAttempt,question,new com.aiquestion.controller.PublicExamController.AnswerCommand("A"));
        entered.countDown();awaitRelease(release);return true;
      }));
      assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS));
      var second=pool.submit(()->publicExams.answer(secondAttempt,question,new com.aiquestion.controller.PublicExamController.AnswerCommand("B")));
      assertNotNull(second.get(3,java.util.concurrent.TimeUnit.SECONDS));
      release.countDown();first.get(5,java.util.concurrent.TimeUnit.SECONDS);
      assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM assessment_answer WHERE question_id=?",Integer.class,question));
    } finally {release.countDown();pool.shutdownNow();pool.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS);}
  }

  @Test void duplicateStartsSerializePerCandidateAndRespectRetakeLimit() throws Exception {
    long exam=createExam(), question=examQuestion(exam);
    jdbc.update("UPDATE assessment_task SET allow_retake=1,max_attempts=2 WHERE id=?",exam);
    for(int round=1;round<=2;round++) {
      var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
      var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
      try {
        var first=pool.submit(()->readingTransaction().execute(status->{
          long attempt=startAttempt(exam,"测试学员",phone);entered.countDown();awaitRelease(release);return attempt;
        }));
        assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS));
        var second=pool.submit(()->startAttempt(exam,"测试学员",phone));
        assertThrows(java.util.concurrent.TimeoutException.class,()->second.get(300,java.util.concurrent.TimeUnit.MILLISECONDS));
        release.countDown();long attempt=first.get(5,java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(attempt,second.get(5,java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(round,jdbc.queryForObject("SELECT COUNT(*) FROM assessment_attempt WHERE task_id=?",Integer.class,exam));
        publicExams.answer(attempt,question,new com.aiquestion.controller.PublicExamController.AnswerCommand("A"));
        publicExams.submit(attempt);
      } finally {release.countDown();pool.shutdownNow();pool.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS);}
    }
    publicExams.start(exam,new com.aiquestion.controller.PublicExamController.CandidateCommand("测试学员",phone));
    assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM assessment_attempt WHERE task_id=?",Integer.class,exam));
    assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM assessment_participant WHERE task_id=?",Integer.class,exam));
  }

  @Test void answerCannotOverwriteConcurrentSubmission() throws Exception {
    long exam=createExam(),question=examQuestion(exam),attempt=startAttempt(exam,"测试学员",phone);
    publicExams.answer(attempt,question,new com.aiquestion.controller.PublicExamController.AnswerCommand("A"));
    var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
    var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      var first=pool.submit(()->readingTransaction().execute(status->{
        publicExams.submit(attempt);entered.countDown();awaitRelease(release);return true;
      }));
      assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS));
      var second=pool.submit(()->publicExams.answer(attempt,question,new com.aiquestion.controller.PublicExamController.AnswerCommand("B")));
      assertThrows(java.util.concurrent.TimeoutException.class,()->second.get(300,java.util.concurrent.TimeUnit.MILLISECONDS));
      release.countDown();first.get(5,java.util.concurrent.TimeUnit.SECONDS);
      var failure=assertThrows(java.util.concurrent.ExecutionException.class,()->second.get(5,java.util.concurrent.TimeUnit.SECONDS));
      assertInstanceOf(BusinessException.class,failure.getCause());
      assertEquals(100,jdbc.queryForObject("SELECT score FROM assessment_attempt WHERE id=?",Integer.class,attempt));
    } finally {release.countDown();pool.shutdownNow();pool.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS);}
  }

  @Test void endingExamWaitsForAnswerAndGradesCommittedScore() throws Exception {
    long exam=createExam(),question=examQuestion(exam),training=createTraining(exam,false);
    long attempt=startAttempt(exam,"测试学员",phone);
    var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
    var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      var first=pool.submit(()->readingTransaction().execute(status->{
        publicExams.answer(attempt,question,new com.aiquestion.controller.PublicExamController.AnswerCommand("A"));
        entered.countDown();awaitRelease(release);return true;
      }));
      assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS));
      var second=pool.submit(()->trainings.endExam(training,owner));
      assertThrows(java.util.concurrent.TimeoutException.class,()->second.get(300,java.util.concurrent.TimeUnit.MILLISECONDS));
      release.countDown();first.get(5,java.util.concurrent.TimeUnit.SECONDS);second.get(5,java.util.concurrent.TimeUnit.SECONDS);
      assertEquals("SUBMITTED",jdbc.queryForObject("SELECT status FROM assessment_attempt WHERE id=?",String.class,attempt));
      assertEquals(100,jdbc.queryForObject("SELECT score FROM assessment_attempt WHERE id=?",Integer.class,attempt));
      assertThrows(BusinessException.class,()->publicExams.answer(attempt,question,new com.aiquestion.controller.PublicExamController.AnswerCommand("B")));
    } finally {release.countDown();pool.shutdownNow();pool.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS);}
  }

  @Test void differentLearnersCanEnterLinkedAndStandaloneTrainingConcurrently() throws Exception {
    String otherPhone="137"+String.format("%08d",SEQUENCE.incrementAndGet());
    insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'并发学员',?)",owner,department,otherPhone);
    for(Long exam:Arrays.asList(null,createExam())) {
      long training=createTraining(exam,false),entry=exam==null?-training:exam;
      var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
      var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
      try {
        var first=pool.submit(()->readingTransaction().execute(status->{
          var result=learning.learning(entry,"测试学员",phone);entered.countDown();awaitRelease(release);return result;
        }));
        assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS));
        var second=pool.submit(()->learning.learning(entry,"并发学员",otherPhone));
        assertNotNull(second.get(3,java.util.concurrent.TimeUnit.SECONDS).get("token"));
        release.countDown();first.get(5,java.util.concurrent.TimeUnit.SECONDS);
      } finally {release.countDown();pool.shutdownNow();pool.awaitTermination(5,java.util.concurrent.TimeUnit.SECONDS);}
    }
  }

  private long examQuestion(long exam) {
    long paper=jdbc.queryForObject("SELECT paper_id FROM assessment_task WHERE id=?",Long.class,exam);
    long bank=insert("INSERT INTO question_bank(name,category,created_by,created_at,updated_at) VALUES('并发题库','安全',?,CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))",owner);
    long question=insert("INSERT INTO question_item(bank_id,question_type,stem,answer_text,score,created_by) VALUES(?,'SINGLE','选择 A','A',100,?)",bank,owner);
    jdbc.update("INSERT INTO test_paper_question(paper_id,question_id,score) VALUES(?,?,100)",paper,question);
    jdbc.update("UPDATE test_paper SET total_score=100,pass_score=60 WHERE id=?",paper);
    return question;
  }

  private String createConcurrentExamEmployee() {
    String otherPhone = "137" + String.format("%08d", SEQUENCE.incrementAndGet());
    insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'另一学员',?)",owner,department,otherPhone);
    return otherPhone;
  }

  private long startAttempt(long exam,String name,String candidatePhone) {
    return ((Number)publicExams.start(exam,new com.aiquestion.controller.PublicExamController.CandidateCommand(name,candidatePhone)).data().get("attemptId")).longValue();
  }

  @Test void examAttemptAnswerSubmissionAndLearnerRecordsPreserveContract() throws Exception {
    long exam = createExam();
    long paper = jdbc.queryForObject("SELECT paper_id FROM assessment_task WHERE id=?", Long.class, exam);
    long bank = insert("INSERT INTO question_bank(name,category,created_by,created_at,updated_at) VALUES('回归题库','安全',?,CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))", owner);
    long question = insert("INSERT INTO question_item(bank_id,question_type,stem,answer_text,score,created_by) VALUES(?,'SINGLE','选择 A','A',100,?)", bank, owner);
    jdbc.update("INSERT INTO question_option(question_id,option_key,option_text,is_correct) VALUES(?,'A','正确',TRUE),(?,'B','错误',FALSE)", question, question);
    jdbc.update("INSERT INTO test_paper_question(paper_id,question_id,score) VALUES(?,?,100)", paper, question);
    jdbc.update("UPDATE test_paper SET total_score=100,pass_score=60 WHERE id=?", paper);
    var identity = request(post("/learner/session"), Map.of("type", "EXAM", "id", exam, "name", "测试学员", "phone", phone));
    String learner = "Bearer " + identity.path("token").path("accessToken").asText();
    var started = request(post("/public/exams/" + exam + "/start").header("Authorization", learner), Map.of("name", "测试学员", "phone", phone));
    long attempt = started.path("attemptId").asLong();
    assertTrue(attempt > 0);
    request(put("/public/exams/attempts/" + attempt + "/answers/" + question).header("Authorization", learner), Map.of("answer", "A"));
    var result = request(post("/public/exams/attempts/" + attempt + "/submit").header("Authorization", learner), Map.of());
    assertEquals(100, result.path("score").asInt());
    assertTrue(result.path("passed").asBoolean());
    var repeated = request(post("/public/exams/attempts/" + attempt + "/submit").header("Authorization", learner), Map.of());
    assertEquals(result.path("score"), repeated.path("score"));
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM assessment_attempt WHERE task_id=?", Integer.class, exam));
    mvc.perform(get("/learner/exams").header("Authorization", learner)).andExpect(status().isOk());
    mvc.perform(get("/learner/mistakes").header("Authorization", learner)).andExpect(status().isOk());
    mvc.perform(get("/public/exams/" + exam).param("attemptId", Long.toString(attempt))).andExpect(status().isUnauthorized());
    String foreign = "Bearer " + tokens.issue(new AccountIdentity(employee + 999999, AccountType.EMPLOYEE, owner)).accessToken();
    mvc.perform(get("/public/exams/attempts/" + attempt + "/result").header("Authorization", foreign)).andExpect(status().isUnauthorized());
  }

  @Autowired BackendLogService operationsLogs;
  @Autowired PreOnboardingIntegrationRepository onboardingRepo;

  @Test void hrBatchDiagnosticsLinkRowsToTransactionOutcomeWithoutLoggingPersonalData() {
    jdbc.update("INSERT INTO organization_department(created_by,name) VALUES(?,'待入职')", owner);
    var hr = new PreOnboardingIntegrationService(onboardingRepo, automaticAssignments, owner, "", "");
    var input = new PreOnboardingIntegrationService.EmployeeInput("external-private", "日志测试",
        "13601234567", "private@example.com", null, null);
    var tx = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
    var batch = (String) tx.execute(st -> hr.push("hr", List.of(input, input))).data().get("batchCode");
    var entries = operationsLogs.read(owner, 0, null, batch, null, 100).entries().toString();
    assertTrue(entries.contains("row=2 reason=invalid_or_duplicate"));
    assertTrue(entries.contains("created=1 updated=0 unchanged=0 failed=1"));
    assertTrue(entries.contains("hr.transaction committed"));
    assertFalse(entries.contains(input.phone()));
    assertFalse(entries.contains(input.email()));
    assertFalse(entries.contains(input.externalUserId()));
    tx.executeWithoutResult(st -> {
      hr.push("hr", List.of(input));
      st.setRollbackOnly();
    });
    assertFalse(operationsLogs.read(owner, 0, "WARN", "hr.transaction incomplete", null, 100).entries().isEmpty());
  }

  private void linkHrTraining(long exam) throws Exception {
    long training = createTraining(null, false);
    jdbc.update("UPDATE training SET assessment_id=?,category='ONBOARDING',requirement_type='REQUIRED' WHERE id=?", exam, training);
    jdbc.update("UPDATE organization_employee SET data_source='THIRD_PARTY' WHERE id=?", employee);
  }

  private List<String> hrCallbacks() {
    return jdbc.queryForList("SELECT result FROM pre_onboarding_callback_task WHERE employee_id=?", String.class, employee);
  }

  private long hrAttempt(long exam, String status, boolean passed) {
    long participant = insert("INSERT INTO assessment_participant(task_id,employee_id,candidate_name,phone) VALUES(?,?,'测试学员',?)", exam, employee, phone);
    return insert("INSERT INTO assessment_attempt(task_id,participant_id,attempt_no,status,passed,started_at) VALUES(?,?,1,?,?,CURRENT_TIMESTAMP(3))",
        exam, participant, status, passed);
  }

  @Test void hrCountsRetakesAcrossHistoricalRostersAndKeepsCallbackRetries() throws Exception {
    long exam = createExam();
    linkHrTraining(exam);
    jdbc.update("UPDATE assessment_task SET allow_retake=TRUE,max_attempts=2 WHERE id=?", exam);
    hrAttempt(exam, "SUBMITTED", false);
    hrResults.onExamSubmitted(employee, exam);
    assertTrue(hrCallbacks().isEmpty());
    long second = hrAttempt(exam, "SUBMITTED", false);
    hrResults.onExamSubmitted(employee, exam);
    assertEquals(List.of("FAIL"), hrCallbacks());
    jdbc.update("UPDATE pre_onboarding_callback_task SET status='FAILED',retry_count=5 WHERE employee_id=?", employee);
    hrResults.onExamSubmitted(employee, exam);
    assertEquals(5, jdbc.queryForObject("SELECT retry_count FROM pre_onboarding_callback_task WHERE employee_id=?", Integer.class, employee));
    jdbc.update("UPDATE assessment_attempt SET passed=TRUE WHERE id=?", second);
    hrResults.onExamSubmitted(employee, exam);
    assertEquals(List.of("PASS"), hrCallbacks());
  }

  @Test void hrRetakePassesThroughNormalSubmissionAndRepeatedSubmissionKeepsTask() throws Exception {
    long exam = createExam();
    long question = examQuestion(exam);
    linkHrTraining(exam);
    jdbc.update("UPDATE assessment_task SET allow_retake=TRUE,max_attempts=2 WHERE id=?", exam);
    long first = startAttempt(exam, "测试学员", phone);
    publicExams.answer(first, question, new com.aiquestion.controller.PublicExamController.AnswerCommand("B"));
    assertEquals(false, publicExams.submit(first).data().get("passed"));
    assertTrue(hrCallbacks().isEmpty());
    long retake = startAttempt(exam, "测试学员", phone);
    publicExams.answer(retake, question, new com.aiquestion.controller.PublicExamController.AnswerCommand("A"));
    assertEquals(true, publicExams.submit(retake).data().get("passed"));
    assertEquals(List.of("PASS"), hrCallbacks());
    jdbc.update("UPDATE pre_onboarding_callback_task SET retry_count=2 WHERE employee_id=?", employee);
    publicExams.submit(retake);
    hrResults.onExamSubmitted(employee, exam);
    assertEquals(2, jdbc.queryForObject("SELECT retry_count FROM pre_onboarding_callback_task WHERE employee_id=?", Integer.class, employee));
  }

  @Test void hrTreatsExamAsPassedWhenAnyHistoricalAttemptPassed() throws Exception {
    long exam = createExam();
    linkHrTraining(exam);
    hrAttempt(exam, "SUBMITTED", true);
    hrAttempt(exam, "SUBMITTED", false);

    hrResults.onExamSubmitted(employee, exam);

    assertEquals(List.of("PASS"), hrCallbacks());
  }

  @Test void hrCallbackAggregatesElectiveNonOnboardingTrainingAssignedToEmployee() throws Exception {
    long requiredExam = createExam();
    linkHrTraining(requiredExam);
    long exam = createExam();
    long training = createTraining(exam, false);
    jdbc.update("UPDATE training SET category='UNCATEGORIZED',requirement_type='ELECTIVE' WHERE id=?", training);
    hrAttempt(requiredExam, "SUBMITTED", true);
    hrResults.onExamSubmitted(employee, requiredExam);
    assertTrue(hrCallbacks().isEmpty(), "An assigned elective exam must also finish before callback");
    hrAttempt(exam, "SUBMITTED", true);

    hrResults.onExamSubmitted(employee, exam);

    assertEquals(List.of("PASS"), hrCallbacks());
  }

  @Test void hrExpiryIncludesEndedElectiveTrainingOutsideOnboardingCategory() throws Exception {
    long exam = createExam();
    long training = createTraining(exam, false);
    jdbc.update("UPDATE training SET category='UNCATEGORIZED',requirement_type='ELECTIVE',end_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 1 HOUR) WHERE id=?", training);
    jdbc.update("UPDATE organization_employee SET data_source='THIRD_PARTY' WHERE id=?", employee);
    jdbc.update("UPDATE assessment_task SET allow_retake=TRUE,max_attempts=3,end_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 1 HOUR) WHERE id=?", exam);
    hrAttempt(exam, "SUBMITTED", false);

    expiryJob.reconcile();

    assertEquals(List.of("FAIL"), hrCallbacks());
  }

  @Test void hrCatchesUpAfterDeadlineAndWaitsForUnfinishedWork() throws Exception {
    long exam = createExam();
    linkHrTraining(exam);
    jdbc.update("UPDATE assessment_task SET allow_retake=TRUE,max_attempts=3,end_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 1 HOUR) WHERE id=?", exam);
    expiryJob.reconcile();
    assertTrue(hrCallbacks().isEmpty());
    hrAttempt(exam, "SUBMITTED", false);
    long second = hrAttempt(exam, "PENDING_REVIEW", false);
    hrResults.onExamSubmitted(employee, exam);
    expiryJob.reconcile();
    assertTrue(hrCallbacks().isEmpty());
    jdbc.update("UPDATE assessment_attempt SET status='SUBMITTED' WHERE id=?", second);
    expiryJob.reconcile();
    assertEquals(List.of("FAIL"), hrCallbacks());
    expiryJob.reconcile();
    assertEquals(List.of("FAIL"), hrCallbacks());
  }

  @Test void duplicateHistoricalParticipantRowsShareResumeReviewAndRetakeQuota() throws Exception {
    long exam = createExam();
    long question = examQuestion(exam);
    jdbc.update("UPDATE assessment_task SET allow_retake=TRUE,max_attempts=2 WHERE id=?",exam);
    long first = startAttempt(exam, "测试学员", phone);
    long duplicate = insert("INSERT INTO assessment_participant(task_id,employee_id,candidate_name,phone) VALUES(?,?,'历史姓名','13999999999')",exam,employee);
    assertEquals(first,startAttempt(exam,"测试学员",phone));
    assertEquals(1,((Number)publicExams.eligibility(exam,employee).data().get("attemptCount")).intValue());
    publicExams.answer(first,question,new com.aiquestion.controller.PublicExamController.AnswerCommand("A"));
    publicExams.submit(first);
    jdbc.update("UPDATE assessment_attempt SET status='PENDING_REVIEW' WHERE id=?",first);
    assertEquals(first,startAttempt(exam,"测试学员",phone));
    assertEquals(true,publicExams.eligibility(exam,employee).data().get("pendingReview"));
    jdbc.update("UPDATE assessment_attempt SET status='SUBMITTED' WHERE id=?",first);
    long second = startAttempt(exam,"测试学员",phone);
    assertNotEquals(first,second);
    assertEquals(duplicate,jdbc.queryForObject("SELECT participant_id FROM assessment_attempt WHERE id=?",Long.class,second));
    jdbc.update("UPDATE assessment_attempt SET attempt_no=1 WHERE id=?",second);
    publicExams.answer(second,question,new com.aiquestion.controller.PublicExamController.AnswerCommand("A"));
    var result = publicExams.submit(second).data();
    assertEquals(2,((Number) result.get("attemptNo")).intValue());
    assertEquals(0,((Number) result.get("remainingAttempts")).intValue());
    assertEquals(second,startAttempt(exam,"测试学员",phone));
    assertEquals(false,publicExams.eligibility(exam,employee).data().get("canStart"));
    assertEquals(0,((Number)publicExams.result(first).data().get("remainingAttempts")).intValue());
    assertEquals(2,publicExams.records(exam,employee).data().size());
  }

  @Test void examAttemptsFollowEmployeeWhenAnotherLearnerTakesTheirOldContactDetails() throws Exception {
    String otherPhone = createConcurrentExamEmployee();
    long otherEmployee = jdbc.queryForObject("SELECT id FROM organization_employee WHERE created_by=? AND phone=?", Long.class, owner, otherPhone);
    long exam = createExam();
    long question = examQuestion(exam);
    createTraining(exam, false);
    String path = "/public/exams/" + exam;
    String learner = "Bearer " + tokens.issue(new AccountIdentity(employee, AccountType.EMPLOYEE, owner)).accessToken();
    long attempt = request(post(path + "/start").header("Authorization", learner), Map.of("name","测试学员","phone",phone)).path("attemptId").asLong();
    String newPhone = "135" + String.format("%08d", SEQUENCE.incrementAndGet());
    jdbc.update("UPDATE organization_employee SET name=?,phone=? WHERE id=?", "改名学员",newPhone,employee);
    jdbc.update("UPDATE organization_employee SET name=?,phone=? WHERE id=?", "测试学员",phone,otherEmployee);
    var updated = Map.of("name","改名学员","phone",newPhone);
    assertEquals(attempt, request(post(path + "/start").header("Authorization", learner), updated).path("attemptId").asLong());
    assertEquals(attempt, request(get(path + "/progress").header("Authorization", learner)
        .param("name","改名学员").param("phone",newPhone), Map.of()).path("attemptId").asLong());
    request(put("/public/exams/attempts/" + attempt + "/answers/" + question).header("Authorization", learner), Map.of("answer","A"));
    request(post("/public/exams/attempts/" + attempt + "/submit").header("Authorization", learner), Map.of());
    assertEquals(1, request(get(path + "/records").header("Authorization", learner).param("phone",newPhone), Map.of()).size());
    String other = "Bearer " + tokens.issue(new AccountIdentity(otherEmployee,AccountType.EMPLOYEE,owner)).accessToken();
    assertEquals(0, request(get(path + "/records").header("Authorization", other).param("phone",phone), Map.of()).size());
    assertEquals(0, request(get(path + "/eligibility").header("Authorization", other)
        .param("name","测试学员").param("phone",phone), Map.of()).path("attemptCount").asInt());
    mvc.perform(get("/public/exams/attempts/" + attempt + "/result").header("Authorization", other)).andExpect(status().isForbidden());
    long separate = request(post(path + "/start").header("Authorization", other), Map.of("name","测试学员","phone",phone)).path("attemptId").asLong();
    assertNotEquals(attempt, separate);
    var roster = assessmentRoster.roster(exam);
    assertEquals(2, roster.size());
    for (var row : roster)
      assertEquals(((Number)row.get("employeeId")).longValue() == employee, row.get("submitted"));
    request(put("/public/exams/attempts/" + separate + "/answers/" + question).header("Authorization", other), Map.of("answer","B"));
    request(post("/public/exams/attempts/" + separate + "/submit").header("Authorization", other), Map.of());
    assertTrue(assessmentRoster.roster(exam).stream().allMatch(row -> Boolean.TRUE.equals(row.get("submitted"))));
  }

  @Test void incompleteRosterTracksEachAssignedTrainingThroughCompletion() throws Exception {
    long exam = createExam(), question = examQuestion(exam);
    long withExam = createTraining(exam, false), learningOnly = createTraining(null, false);
    assertEquals(Map.of(withExam, "NOT_STARTED", learningOnly, "NOT_STARTED"), incompleteTrainingStatuses());

    learning.learning(-learningOnly, "测试学员", phone);
    assertEquals(Map.of(withExam, "NOT_STARTED", learningOnly, "IN_PROGRESS"), incompleteTrainingStatuses());
    learning.requireComplete(-learningOnly, "测试学员", phone);
    assertEquals(Map.of(withExam, "NOT_STARTED"), incompleteTrainingStatuses());

    learning.learning(exam, "测试学员", phone);
    learning.requireComplete(exam, "测试学员", phone);
    assertEquals(Map.of(withExam, "IN_PROGRESS"), incompleteTrainingStatuses());
    long attempt = startAttempt(exam, "测试学员", phone);
    assertEquals(Map.of(withExam, "IN_PROGRESS"), incompleteTrainingStatuses());
    publicExams.answer(attempt, question, new com.aiquestion.controller.PublicExamController.AnswerCommand("A"));
    assertEquals(true, publicExams.submit(attempt).data().get("passed"));
    assertTrue(incompleteTrainingStatuses().isEmpty());
  }

  private Map<Long, String> incompleteTrainingStatuses() throws Exception {
    var response = mvc.perform(get("/management/dashboard").header("Authorization", authorization)
        .param("tab", "incomplete").param("employeeId", Long.toString(employee)))
        .andExpect(status().isOk()).andReturn();
    var data = json.readTree(response.getResponse().getContentAsString()).path("data");
    var statuses = new HashMap<Long, String>();
    for (var row : data.path("rows")) statuses.put(row.path("trainingId").asLong(), row.path("status").asText());
    assertEquals(statuses.size(), data.path("total").asInt());
    return statuses;
  }

  @Test void failedExamDetailsRespectPublicationAndBothEntryDeadlines() throws Exception {
    long exam = createExam();
    long training = createTraining(exam, false);
    hrAttempt(exam, "SUBMITTED", false);
    jdbc.update("UPDATE assessment_task SET show_result_immediately=0 WHERE id=?", exam);
    var hidden = failedExamRow(training);
    assertFalse(hidden.path("resultVisible").asBoolean(true));
    assertTrue(hidden.path("examEntryOpen").asBoolean());
    jdbc.update("UPDATE assessment_task SET show_result_immediately=1, end_at=CURRENT_TIMESTAMP(3) WHERE id=?", exam);
    var examEnded = failedExamRow(training);
    assertTrue(examEnded.path("resultVisible").asBoolean());
    assertFalse(examEnded.path("examEntryOpen").asBoolean(true));
    jdbc.update("UPDATE assessment_task SET end_at=DATE_ADD(CURRENT_TIMESTAMP(3), INTERVAL 1 DAY) WHERE id=?", exam);
    jdbc.update("UPDATE training SET end_at=CURRENT_TIMESTAMP(3) WHERE id=?", training);
    assertFalse(failedExamRow(training).path("examEntryOpen").asBoolean(true));
  }

  private JsonNode failedExamRow(long training) throws Exception {
    var data = request(get("/management/dashboard").header("Authorization", authorization)
        .param("trainingId",Long.toString(training)).param("tab","failedExams"), Map.of());
    assertEquals(1, data.at("/overview/failedExams").asInt());
    assertEquals(1, data.path("total").asInt());
    return data.at("/rows/0");
  }

  @Test void failedRosterRechecksTheConfiguredLimitAcrossHistoricalParticipantRecords() throws Exception {
    long exam = createExam(), training = createTraining(exam, false);
    jdbc.update("UPDATE assessment_task SET allow_retake=1,max_attempts=2 WHERE id=?", exam);
    hrAttempt(exam, "SUBMITTED", false);
    var keys = "/management/dashboard/failedExams/keys";
    assertTrue(request(get(keys).header("Authorization", authorization), Map.of()).isEmpty());

    long last = hrAttempt(exam, "SUBMITTED", false);
    jdbc.update("UPDATE assessment_attempt SET score=41,total_score=100,submitted_at=CURRENT_TIMESTAMP(3) WHERE id=?", last);
    var row = failedExamRow(training);
    assertEquals(2, row.path("attemptCount").asInt());
    assertEquals(2, row.path("maxAttempts").asInt());
    assertEquals(41, row.path("score").asInt());
    assertEquals(json.valueToTree(List.of(training + "-" + employee)),
        request(get(keys).header("Authorization", authorization), Map.of()));

    jdbc.update("UPDATE assessment_task SET max_attempts=4 WHERE id=?", exam);
    assertTrue(request(get(keys).header("Authorization", authorization), Map.of()).isEmpty());
    var summary = request(get("/management/dashboard").header("Authorization", authorization), Map.of());
    assertEquals(0, summary.at("/overview/failedPeople").asInt(-1));
    assertEquals(0, summary.at("/overview/failedExams").asInt(-1));
  }

  @Test void dashboardEffectiveDateAndRetakeHistoryUseTheSameScopeOnMySql() throws Exception {
    long exam = createExam();
    createTraining(exam, false);
    learning.learning(exam, employee, "测试学员", phone);
    hrAttempt(exam, "SUBMITTED", false);
    long latest = hrAttempt(exam, "SUBMITTED", true);
    long batch = insert("INSERT INTO pre_onboarding_batch(enterprise_id,source_system,batch_code,status) VALUES(?,'HR','date-retake','PARTIAL')", owner);
    jdbc.update("""
        INSERT INTO pre_onboarding_batch_item(batch_id,employee_id,name,phone,result,effective_date)
        VALUES(?,?,'测试学员',?,'CREATED','2026-12-01'),(?,?,'测试学员',?,'UPDATED','2026-12-20')
        """, batch, employee, phone, batch, employee, phone);

    for (String tab : List.of("trainings", "logs", "people", "learners", "failedExams")) {
      var result = request(get("/management/dashboard").header("Authorization", authorization)
          .param("tab", tab).param("effectiveStart", "2026-12-20").param("effectiveEnd", "2026-12-20"), Map.of());
      assertEquals(1, result.at("/overview/assigned").asInt());
      assertEquals(1, result.at("/overview/passed").asInt());
      assertEquals(tab.equals("failedExams") ? 0 : 1, result.path("total").asInt());
      if (List.of("logs", "people", "learners").contains(tab))
        assertEquals("2026-12-20", result.at("/rows/0/effectiveDate").asText(), tab);
    }
    var history = request(get("/management/dashboard/exam-history").header("Authorization", authorization)
        .param("employeeId", Long.toString(employee)).param("effectiveStart", "2026-12-20"), Map.of());
    assertEquals(2, history.path("total").asInt());
    assertEquals(latest, history.at("/rows/0/attemptId").asLong());
    assertEquals(2, history.at("/rows/0/attemptNo").asInt());
    assertTrue(history.at("/rows/0/latest").asBoolean());
    assertFalse(history.at("/rows/1/latest").asBoolean(true));
    var oldDate = request(get("/management/dashboard/exam-history").header("Authorization", authorization)
        .param("employeeId", Long.toString(employee)).param("effectiveEnd", "2026-12-01"), Map.of());
    assertEquals(0, oldDate.path("total").asInt(-1));
  }

  @Test void dashboardInvitationRangeCountsSuccessfulItemsOnceAcrossCompletedAndPartialBatches() throws Exception {
    long training = createTraining(null, false);
    long batch = insert("INSERT INTO pre_onboarding_batch(enterprise_id,source_system,batch_code,status,created_at) VALUES(?,'HR','NEW20261210-001','COMPLETED','2026-12-10 23:59:59.999')", owner);
    for (int i = 0; i < 2; i++)
      jdbc.update("INSERT INTO pre_onboarding_batch_item(batch_id,employee_id,name,phone,result) VALUES(?,?,'测试学员',?,'UNCHANGED')", batch, employee, phone);
    for (String batchStatus : List.of("COMPLETED", "PARTIAL")) {
      jdbc.update("UPDATE pre_onboarding_batch SET status=? WHERE id=?", batchStatus, batch);
      if (batchStatus.equals("PARTIAL"))
        jdbc.update("INSERT INTO pre_onboarding_batch_item(batch_id,name,phone,result) VALUES(?,'失败学员','13000000000','FAILED')", batch);
      for (String tab : List.of("trainings", "learners", "learnerHours", "incomplete", "logs", "exams", "failedExams")) {
        var response = mvc.perform(get("/management/dashboard").header("Authorization", authorization)
            .param("inviteStart", "2026-12-10").param("inviteEnd", "2026-12-10").param("tab", tab))
            .andExpect(status().isOk()).andReturn().getResponse();
        var data = json.readTree(response.getContentAsString()).path("data").path("overview");
        assertEquals(1, data.path("trainingCount").asInt());
        assertEquals(1, data.path("assigned").asInt());
      }
    }
    for (String batchStatus : List.of("FAILED", "PROCESSING")) {
      jdbc.update("UPDATE pre_onboarding_batch SET status=? WHERE id=?", batchStatus, batch);
      var response = mvc.perform(get("/management/dashboard").header("Authorization", authorization)
          .param("inviteStart", "2026-12-10").param("inviteEnd", "2026-12-10"))
          .andExpect(status().isOk()).andReturn().getResponse();
      var overview = json.readTree(response.getContentAsString()).path("data").path("overview");
      assertEquals(0, overview.path("trainingCount").asInt());
      assertEquals(0, overview.path("assigned").asInt());
    }
    jdbc.update("UPDATE pre_onboarding_batch SET status='COMPLETED',created_at='2026-12-11 00:00:00' WHERE id=?", batch);
    var outside = mvc.perform(get("/management/dashboard").header("Authorization", authorization)
        .param("inviteStart", "2026-12-10").param("inviteEnd", "2026-12-10"))
        .andExpect(status().isOk()).andReturn().getResponse();
    assertEquals(0, json.readTree(outside.getContentAsString()).at("/data/overview/assigned").asInt());
    jdbc.update("UPDATE pre_onboarding_batch SET created_at='2026-12-10 00:00:00' WHERE id=?", batch);
    var boundary = mvc.perform(get("/management/dashboard").header("Authorization", authorization)
        .param("inviteStart", "2026-12-10").param("inviteEnd", "2026-12-10").param("trainingId", Long.toString(training)))
        .andExpect(status().isOk()).andReturn().getResponse();
    assertEquals(1, json.readTree(boundary.getContentAsString()).at("/data/overview/assigned").asInt());
    jdbc.update("UPDATE pre_onboarding_batch SET enterprise_id=? WHERE id=?", owner + 1000000, batch);
    var foreign = mvc.perform(get("/management/dashboard").header("Authorization", authorization)
        .param("inviteStart", "2026-12-10").param("inviteEnd", "2026-12-10"))
        .andExpect(status().isOk()).andReturn().getResponse();
    assertEquals(0, json.readTree(foreign.getContentAsString()).at("/data/overview/assigned").asInt());
  }

  private void seedEmployeePushHistory() {
    var results = List.of("CREATED", "UPDATED", "UNCHANGED", "FAILED");
    // 改期后又收到空日期和失败记录，最近成功推送日为 12 日，最近有效入职日期仍为 20 日。
    var dates = Arrays.asList("2026-12-25", "2026-12-20", null, "2026-12-26");
    for (int i = 0; i < results.size(); i++) {
      long batch = insert("INSERT INTO pre_onboarding_batch(enterprise_id,source_system,batch_code,status,created_at) VALUES(?,'HR',?,?,?)",
          owner, "repeat-" + i, i >= 2 ? "PARTIAL" : "COMPLETED",
          List.of("2026-12-10 23:59:59.999", "2026-12-11 00:00:00.000", "2026-12-12 10:30:00.000", "2026-12-13 12:00:00.000").get(i));
      jdbc.update("INSERT INTO pre_onboarding_batch_item(batch_id,employee_id,name,phone,result,effective_date) VALUES(?,?,'测试学员',?,?,?)",
          batch, employee, phone, results.get(i), dates.get(i));
    }
  }

  @Test void employeeDirectoryAndDashboardUseTheLatestNonEmptySuccessfulEffectiveDate() throws Exception {
    long training = createTraining(null, false);
    learning.learning(-training, "测试学员", phone);
    String directory = "/management/employees";
    var empty = request(get(directory).header("Authorization", authorization).param("includeEffectiveDate", "true"), Map.of());
    assertEquals(1, empty.size());
    assertTrue(empty.at("/0/effectiveDate").isNull());

    seedEmployeePushHistory();
    String day = "2026-12-20";
    for (var params : List.of(Map.of("includeEffectiveDate", "true"), Map.of("effectiveStart", day),
        Map.of("effectiveEnd", day), Map.of("effectiveStart", day, "effectiveEnd", day))) {
      var query = get(directory).header("Authorization", authorization);
      params.forEach((key, value) -> query.param(key, value));
      var rows = request(query, Map.of());
      assertEquals(1, rows.size());
      assertEquals(day, rows.at("/0/effectiveDate").asText(), params.toString());
    }
    for (String tab : List.of("people", "pendingPeople", "learners", "logs", "incomplete")) {
      var data = request(get("/management/dashboard").header("Authorization", authorization).param("tab", tab), Map.of());
      assertEquals(1, data.path("total").asInt(), tab);
      assertEquals(day, data.at("/rows/0/effectiveDate").asText(), tab);
    }
    assertEquals(0, request(get(directory).header("Authorization", authorization)
        .param("effectiveStart", "2026-12-25"), Map.of()).size());
    assertEquals(0, request(get(directory).header("Authorization", authorization)
        .param("effectiveEnd", "2026-12-19"), Map.of()).size());
    mvc.perform(get(directory).header("Authorization", authorization)
        .param("effectiveStart", "2026-12-21").param("effectiveEnd", day)).andExpect(status().isBadRequest());
  }

  @Test void employeeAndDashboardPushTimesUseTheLatestSuccessfulItemInsideTheSelectedDates() throws Exception {
    long training = createTraining(null, false);
    learning.learning(-training, "测试学员", phone);
    var directory = "/management/employees";
    assertTrue(request(get(directory).header("Authorization", authorization).param("includePushTime", "true"),
        Map.of()).at("/0/pushedAt").isNull());
    seedEmployeePushHistory();
    var list = request(get(directory).header("Authorization", authorization), Map.of());
    assertEquals(1, list.size());
    assertFalse(list.get(0).has("pushedAt"));
    assertFalse(list.get(0).has("effectiveDate"));
    for (String day : List.of("", "2026-12-10", "2026-12-11", "2026-12-12", "2026-12-13")) {
      var employees = get(directory).header("Authorization", authorization).param("includePushTime", "true");
      if (!day.isEmpty()) employees.param("inviteStart", day).param("inviteEnd", day);
      var rows = request(employees, Map.of());
      assertEquals(day.equals("2026-12-13") ? 0 : 1, rows.size());
      if (!rows.isEmpty()) {
        String code = switch (day) {
          case "2026-12-10" -> "repeat-0";
          case "2026-12-11" -> "repeat-1";
          default -> "repeat-2";
        };
        var expected = jdbc.queryForObject("SELECT created_at FROM pre_onboarding_batch WHERE enterprise_id=? AND batch_code=?",
            java.sql.Timestamp.class, owner, code);
        assertEquals(expected.toInstant().toString(), rows.at("/0/pushedAt").asText());
      }
      for (String tab : List.of("incomplete", "logs")) {
        var dashboard = get("/management/dashboard").header("Authorization", authorization).param("tab", tab);
        if (!day.isEmpty()) dashboard.param("inviteStart", day).param("inviteEnd", day);
        var data = request(dashboard, Map.of());
        assertEquals(rows.size(), data.path("total").asInt());
        assertEquals(rows.size(), data.at("/overview/assigned").asInt());
        assertEquals(rows.at("/0/pushedAt"), data.at("/rows/0/pushedAt"));
        // 旧推送时间条件只限制推送记录，不应把预计入职日期回退为当时的旧值。
        if (!rows.isEmpty()) assertEquals("2026-12-20", data.at("/rows/0/effectiveDate").asText(), tab);
      }
    }
    mvc.perform(get(directory).header("Authorization", authorization)
        .param("inviteStart", "2026-12-12").param("inviteEnd", "2026-12-10")).andExpect(status().isBadRequest());
  }

  @Test void dashboardLearnerFilterScopesCountsRowsOptionsAndExports() throws Exception {
    long first = createTraining(null, false);
    long otherDepartment = insert("INSERT INTO organization_department(created_by,name) VALUES(?,'Other department')", owner);
    long other = insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'测试学员',?)",
        owner, otherDepartment, "137" + String.format("%08d", SEQUENCE.incrementAndGet()));
    var command = trainingCommand(null, false);
    command.put("audience", Map.of("type", "USERS", "ids", List.of(other)));
    long second = request(post("/management/trainings").header("Authorization", authorization), command).path("id").asLong();
    material(first);
    material(second);
    learning.learning(-first, "测试学员", phone);
    learning.learning(-second, "测试学员", jdbc.queryForObject("SELECT phone FROM organization_employee WHERE id=?", String.class, other));
    jdbc.update("UPDATE training SET end_at=DATE_SUB(NOW(),INTERVAL 1 DAY) WHERE id IN (?,?)", first, second);
    // A transfer changes the current department, not the historical assignment.
    jdbc.update("UPDATE organization_employee SET department_id=? WHERE id=?", otherDepartment, employee);
    for (String tab : List.of("trainings", "learners", "learnerHours", "incomplete", "logs")) {
      var result = mvc.perform(get("/management/dashboard").header("Authorization", authorization)
          .param("employeeId", Long.toString(employee)).param("tab", tab)).andExpect(status().isOk()).andReturn();
      var data = json.readTree(result.getResponse().getContentAsString()).path("data");
      assertEquals(1, data.path("overview").path("trainingCount").asInt());
      assertEquals(1, data.path("overview").path("assigned").asInt());
      assertEquals(1, data.path("overview").path("overdue").asInt());
      assertEquals(department, data.path("departments").get(0).path("id").asLong());
    }
    var mismatch = mvc.perform(get("/management/dashboard").header("Authorization", authorization)
        .param("employeeId", Long.toString(employee)).param("departmentId", Long.toString(otherDepartment)))
        .andExpect(status().isOk()).andReturn();
    assertEquals(0, json.readTree(mismatch.getResponse().getContentAsString()).path("data").path("overview").path("trainingCount").asInt());
    var empty = mvc.perform(get("/management/dashboard").header("Authorization", authorization).param("employeeId", "999999999"))
        .andExpect(status().isOk()).andReturn();
    assertEquals(0, json.readTree(empty.getResponse().getContentAsString()).path("data").path("overview").path("assigned").asInt());
    var options = mvc.perform(get("/management/dashboard/options").header("Authorization", authorization)).andExpect(status().isOk()).andReturn();
    var learners = json.readTree(options.getResponse().getContentAsString()).path("data").path("learners");
    assertEquals(2, learners.size());
    assertEquals("Other department", learners.get(0).path("departmentName").asText());
    var keys = mvc.perform(get("/management/dashboard/overdue/keys").header("Authorization", authorization).param("employeeId", Long.toString(employee)))
        .andExpect(status().isOk()).andReturn();
    assertEquals(List.of(first + "-" + employee), json.convertValue(json.readTree(keys.getResponse().getContentAsString()).path("data"), List.class));
    var exported = mvc.perform(get("/management/dashboard/incomplete/export").header("Authorization", authorization).param("employeeId", Long.toString(employee)))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
    try (var workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(exported))) {
      assertEquals(1, workbook.getSheetAt(0).getLastRowNum());
    }
    var reportBytes = mvc.perform(get("/management/dashboard/report/export").header("Authorization", authorization)
        .param("employeeId", Long.toString(employee))).andExpect(status().isOk()).andReturn().getResponse();
    assertEquals("application/pdf",reportBytes.getContentType());
    assertEquals("private, no-store",reportBytes.getHeader("Cache-Control"));
    try(var pdf=org.apache.pdfbox.Loader.loadPDF(reportBytes.getContentAsByteArray())) {
      String text=new org.apache.pdfbox.text.PDFTextStripper().getText(pdf);
      assertTrue(text.contains("个人培训报告"));
      assertTrue(text.contains("当前部门：Other department"));
      assertTrue(text.contains("100.0%"));
      assertTrue(text.contains("共 1 场培训"));
    }
    // Selected records must be checked against the chosen learner; do not send to another learner.
    mvc.perform(post("/management/dashboard/overdue/notify").header("Authorization",authorization)
        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("employeeId",employee,"records",List.of(second+"-"+other)))))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(mailer);
    mvc.perform(get("/management/dashboard").header("Authorization",authorization).param("employeeId","-1"))
        .andExpect(status().isBadRequest());
    mvc.perform(get("/management/dashboard/report/export").header("Authorization",authorization).param("employeeId","999999999"))
        .andExpect(status().isBadRequest());
  }

  @Test void reportIncludesAllPagesAndEnforcesOwnerAndDateScope() throws Exception {
    for(int i=1;i<=12;i++) {
      var command=trainingCommand(null,false);
      command.put("name","Report course "+i);
      request(post("/management/trainings").header("Authorization",authorization),command);
    }
    var response=mvc.perform(get("/management/dashboard/report/export").header("Authorization",authorization)
        .param("page","2").param("pageSize","10").param("status","OVERDUE"))
        .andExpect(status().isOk()).andReturn().getResponse();
    try(var pdf=org.apache.pdfbox.Loader.loadPDF(response.getContentAsByteArray())) {
      String text=new org.apache.pdfbox.text.PDFTextStripper().getText(pdf);
      assertTrue(text.contains("共 12 场培训"));
      for(int i=1;i<=12;i++) assertTrue(text.contains("Report course "+i));
    }
    java.nio.file.Files.createDirectories(java.nio.file.Path.of("target/report-preview"));
    java.nio.file.Files.write(java.nio.file.Path.of("target/report-preview/integration-enterprise.pdf"),response.getContentAsByteArray());
    var empty=mvc.perform(get("/management/dashboard/report/export").header("Authorization",authorization)
        .param("start","2099-01-01").param("end","2099-01-02")).andExpect(status().isOk()).andReturn().getResponse();
    try(var pdf=org.apache.pdfbox.Loader.loadPDF(empty.getContentAsByteArray())) {
      assertTrue(new org.apache.pdfbox.text.PDFTextStripper().getText(pdf).contains("共 0 场培训"));
    }
    mvc.perform(get("/management/dashboard/report/export").header("Authorization",authorization)
        .param("start","2026-12-01").param("end","2026-01-01")).andExpect(status().isBadRequest());
    mvc.perform(get("/management/dashboard/report/export")).andExpect(status().isUnauthorized());
    long otherOwner=insert("INSERT INTO app_user(name,phone,password_hash,unit_name,role_code,created_at,updated_at) VALUES(?,?,'unused','Other','ADMIN',NOW(),NOW())",
        "other-"+UUID.randomUUID(), "138"+String.format("%08d",SEQUENCE.incrementAndGet()));
    String otherAuth="Bearer "+tokens.issue(new AccountIdentity(otherOwner,AccountType.ADMIN,otherOwner)).accessToken();
    mvc.perform(get("/management/dashboard/report/export").header("Authorization",otherAuth).param("employeeId",Long.toString(employee)))
        .andExpect(status().isBadRequest());
    var isolated=mvc.perform(get("/management/dashboard").header("Authorization",otherAuth).param("employeeId",Long.toString(employee)))
        .andExpect(status().isOk()).andReturn().getResponse();
    assertEquals(0,json.readTree(isolated.getContentAsString()).path("data").path("overview").path("assigned").asInt());
  }

  @Test void dashboardDynamicFiltersAndEmptyResultsKeepMapKeys() throws Exception {
    long training = createTraining(null, false);
    var response = mvc.perform(get("/management/dashboard").header("Authorization", authorization)
        .param("trainingId", Long.toString(training)).param("departmentId", Long.toString(department))
        .param("status", "ALL").param("tab", "learners")).andExpect(status().isOk()).andReturn();
    var data = json.readTree(response.getResponse().getContentAsString()).path("data");
    assertEquals(1, data.path("overview").path("assigned").asInt());
    var empty = mvc.perform(get("/management/dashboard").header("Authorization", authorization)
        .param("trainingId", "999999999")).andExpect(status().isOk()).andReturn();
    assertEquals(0, json.readTree(empty.getResponse().getContentAsString()).path("data").path("overview").path("assigned").asInt());
    mvc.perform(get("/management/dashboard/options").header("Authorization", authorization)).andExpect(status().isOk());
  }

  @Test void differentLearnersCanSaveTheSamePageBeforeAnotherLearnerCommits() throws Exception {
    String otherPhone = "137" + String.format("%08d", SEQUENCE.incrementAndGet());
    long other = insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'并发学员',?)", owner, department, otherPhone);
    var command = trainingCommand(null, false);
    command.put("audience", Map.of("type", "USERS", "ids", List.of(employee, other)));
    long training = request(post("/management/trainings").header("Authorization", authorization), command).path("id").asLong();
    long material = material(training);
    String firstToken = learning.learning(-training, "测试学员", phone).get("token").toString();
    String secondToken = learning.learning(-training, "并发学员", otherPhone).get("token").toString();
    var saved = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      var first = pool.submit(() -> readingTransaction()
          .execute(status -> {
            var result = reading.heartbeat(-training, material, 1, firstToken, null, 0);
            saved.countDown();
            awaitRelease(release);
            return result;
          }));
      assertTrue(saved.await(5, java.util.concurrent.TimeUnit.SECONDS));
      var second = pool.submit(() -> reading.heartbeat(-training, material, 1, secondToken, null, 0));
      try {
        assertNotNull(second.get(3, java.util.concurrent.TimeUnit.SECONDS).get("heartbeatToken"),
            "Another learner must finish while the first learner's transaction remains open");
      } catch (java.util.concurrent.TimeoutException e) {
        throw new AssertionError("Concurrent learner blocked: " + jdbc.queryForList(
            "SELECT OBJECT_NAME,INDEX_NAME,LOCK_TYPE,LOCK_MODE,LOCK_STATUS,LOCK_DATA FROM performance_schema.data_locks WHERE OBJECT_SCHEMA=DATABASE()"), e);
      }
      release.countDown();
      first.get(5, java.util.concurrent.TimeUnit.SECONDS);
      assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM candidate_material_progress WHERE material_id=?", Integer.class, material));
    } finally { release.countDown(); pool.shutdownNow(); pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS); }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"timing", "delete"})
  void materialEditsWaitForReadingAndThenApplyToTheCurrentMaterial(String operation) throws Exception {
    long training = createTraining(null, false);
    long material = material(training);
    String token = learning.learning(-training, "测试学员", phone).get("token").toString();
    var saved = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    var editing = new java.util.concurrent.CountDownLatch(1);
    var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      var first = pool.submit(() -> readingTransaction()
          .execute(status -> {
            reading.heartbeat(-training, material, 1, token, null, 0);
            saved.countDown();
            awaitRelease(release);
            return true;
          }));
      assertTrue(saved.await(5, java.util.concurrent.TimeUnit.SECONDS));
      var edit = pool.submit(() -> {
        editing.countDown();
        if ("delete".equals(operation)) trainingMaterials.delete(training, material, owner);
        else trainingMaterials.timings(training, material, owner, List.of(
            new TrainingMaterialService.PageTime(1, 30), new TrainingMaterialService.PageTime(2, 30)));
        return true;
      });
      assertTrue(editing.await(5, java.util.concurrent.TimeUnit.SECONDS));
      assertThrows(java.util.concurrent.TimeoutException.class, () -> edit.get(300, java.util.concurrent.TimeUnit.MILLISECONDS));
      release.countDown();
      first.get(5, java.util.concurrent.TimeUnit.SECONDS);
      assertTrue(edit.get(5, java.util.concurrent.TimeUnit.SECONDS));
      assertEquals("delete".equals(operation) ? 0 : 1, jdbc.queryForObject("SELECT COUNT(*) FROM candidate_material_progress WHERE material_id=?", Integer.class, material));
      assertEquals("delete".equals(operation) ? List.of() : List.of(30, 30), jdbc.queryForList("SELECT required_seconds FROM training_material_page WHERE material_id=? ORDER BY page_number", Integer.class, material));
    } finally { release.countDown(); pool.shutdownNow(); pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS); }
  }

  private org.springframework.transaction.support.TransactionTemplate readingTransaction() {
    var tx = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
    // Keep the heartbeat transaction open using the same isolation as the production entry point.
    tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    return tx;
  }

  private static void awaitRelease(java.util.concurrent.CountDownLatch release) {
    try {
      if (!release.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("Test transaction was not released");
    } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
  }

  @Test void concurrentReadingHeartbeatsCreditTheSameIntervalOnlyOnce() throws Exception {
    long training = createTraining(null, false);
    long material = material(training);
    String token = learning.learning(-training, "测试学员", phone).get("token").toString();
    String heartbeat = reading.heartbeat(-training, material, 1, token, null, 0).get("heartbeatToken").toString();
    jdbc.update("UPDATE candidate_material_progress SET last_seen=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 6 SECOND) WHERE material_id=?", material);
    jdbc.update("UPDATE learning_clock SET credited_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 6 SECOND) WHERE employee_id=?", employee);
    var gate = new java.util.concurrent.CyclicBarrier(2);
    var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      java.util.concurrent.Callable<Boolean> heartbeatCall = () -> {
        gate.await(5, java.util.concurrent.TimeUnit.SECONDS);
        try { reading.heartbeat(-training, material, 1, token, heartbeat, 5); return true; }
        catch (BusinessException staleToken) { return false; }
      };
      var first = pool.submit(heartbeatCall);
      var second = pool.submit(heartbeatCall);
      boolean one = first.get(10, java.util.concurrent.TimeUnit.SECONDS);
      boolean two = second.get(10, java.util.concurrent.TimeUnit.SECONDS);
      assertTrue(one && two, "A lost response may be retried successfully without crediting twice");
      assertEquals(5.0, jdbc.queryForObject("SELECT studied_seconds FROM candidate_material_progress WHERE material_id=? AND page_number=1", Double.class, material), 0.01);
    } finally { pool.shutdownNow(); }
  }

  @Test void videoProgressSupportsExamLinkedSessionAndRejectsSkipping() throws Exception {
    long exam = createExam();
    long training = createTraining(exam, false);
    long video = insert("INSERT INTO training_video(training_id,title,storage_path,content_type) VALUES(?,'视频','eds:training-videos/test.mp4','video/mp4')", training);
    var session = learning.learning(exam, "测试学员", phone);
    String token = session.get("token").toString();
    assertEquals(employee, jdbc.queryForObject("SELECT employee_id FROM candidate_learning_session WHERE token=?", Long.class, token));
    assertThrows(BusinessException.class, () -> learning.progress(exam, video, token, 100, 100, true));
    learning.progress(exam, video, token, 0, 100, false, "start");
    ageVideoClock(video, 6);
    var progress = learning.progress(exam, video, token, 5, 100, false);
    assertEquals(5.0, ((Number) progress.get("positionSeconds")).doubleValue(), 0.01);
    assertFalse((Boolean) progress.get("completed"));
    assertThrows(BusinessException.class, () -> learning.requireComplete(exam, "测试学员", phone));
  }

  @Test void videoSavesUseOneClockInstantAcrossTwentyFiveMinutesOfProgress() throws Exception {
    long training = createTraining(null, false);
    long video = insert("INSERT INTO training_video(training_id,title,storage_path,content_type) VALUES(?,'计时视频','private.mp4','video/mp4')", training);
    String token = learning.learning(-training, "测试学员", phone).get("token").toString();
    learning.progress(-training, video, token, 0, 1600, false, "start");
    for (int seconds = 2; seconds <= 1500; seconds += 2) {
      ageVideoClock(video, 2);
      learning.progress(-training, video, token, seconds, 1600, false, "progress-" + seconds);
      assertEquals(0L, jdbc.queryForObject("""
          SELECT TIMESTAMPDIFF(MICROSECOND,c.credited_at,p.updated_at)
          FROM candidate_video_progress p JOIN learning_clock c ON c.employee_id=?
          WHERE p.video_id=?
          """, Long.class, employee, video));
    }
    assertEquals(1500, videoSeconds(video), 0.01);
  }

  @Test void videoRetryReturnsAcknowledgementWithoutChangingSavedTime() throws Exception {
    long training=createTraining(null,false);
    long video=insert("INSERT INTO training_video(training_id,title,storage_path,content_type) VALUES(?,'重试视频','private.mp4','video/mp4')",training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    learning.progress(-training,video,token,0,100,false,"start");
    jdbc.update("UPDATE candidate_video_progress SET baseline_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 6 SECOND),updated_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 6 SECOND) WHERE video_id=?",video);
    jdbc.update("UPDATE learning_clock SET credited_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 6 SECOND) WHERE employee_id=?",employee);
    var first=learning.progress(-training,video,token,3,100,false,"batch-1");
    var before=jdbc.queryForMap("SELECT studied_seconds,updated_at FROM candidate_video_progress WHERE video_id=?",video);
    assertEquals(3.0,((Number)before.get("studied_seconds")).doubleValue(),0.01);
    assertEquals(first,learning.progress(-training,video,token,3,100,false,"batch-1"));
    assertEquals(before,jdbc.queryForMap("SELECT studied_seconds,updated_at FROM candidate_video_progress WHERE video_id=?",video));
  }

  // Actual MySQL + real clock: these tests catch loss at either accounting layer.
  @Test void delayedVideoFinalSaveCreditsTwentySecondsAndRetryDoesNotChangeTime() throws Exception {
    long training=createTraining(null,false);
    long video=insert("INSERT INTO training_video(training_id,title,storage_path,content_type) VALUES(?,'延迟视频','private.mp4','video/mp4')",training);
    jdbc.update("UPDATE training_video SET verified_duration_seconds=? WHERE training_id=?", 20, training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    learning.progress(-training,video,token,0,20,false,"start");
    assertThrows(BusinessException.class, () -> learning.progress(-training,video,token,1,1,true,"short"));
    ageVideoClock(video,20);
    var result=learning.progress(-training,video,token,20,20,true,"finish");
    assertEquals(true,result.get("completed"));
    assertEquals(20,videoSeconds(video),0.01);
    var before=jdbc.queryForMap("SELECT studied_seconds,updated_at FROM candidate_video_progress WHERE video_id=?",video);
    learning.progress(-training,video,token,20,20,true,"finish");
    assertEquals(before,jdbc.queryForMap("SELECT studied_seconds,updated_at FROM candidate_video_progress WHERE video_id=?",video));
    assertDoesNotThrow(()->learning.requireComplete(-training,"测试学员",phone));
  }

  @Test void delayedVideoRequestFollowedByFastRequestKeepsBothSegments() throws Exception {
    long training=createTraining(null,false);
    long video=insert("INSERT INTO training_video(training_id,title,storage_path,content_type) VALUES(?,'抖动视频','private.mp4','video/mp4')",training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    learning.progress(-training,video,token,0,100,false,"start");
    ageVideoClock(video,4);
    learning.progress(-training,video,token,2,100,false,"slow");
    // The first request arrived two seconds late. Its successor is already in flight.
    learning.progress(-training,video,token,4,100,false,"fast");
    assertEquals(4,videoSeconds(video),0.01);
    assertThrows(BusinessException.class,()->learning.progress(-training,video,token,100,100,true,"jump"));
    assertEquals(4,videoSeconds(video),0.01);
  }

  @Test void videoPauseAndResumeDoNotTurnIdleTimeIntoStudyTime() throws Exception {
    long training=createTraining(null,false), video=accountingVideo(training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    learning.progress(-training,video,token,0,100,false,"start");
    ageVideoClock(video,6);
    learning.progress(-training,video,token,2,100,false,"slow");
    learning.progress(-training,video,token,2,100,false,"pause");
    ageVideoClock(video,600);
    learning.progress(-training,video,token,2,100,false,"resume");
    assertEquals(2,videoSeconds(video),0.01);
    ageVideoClock(video,2);
    learning.progress(-training,video,token,4,100,false,"playing");
    assertEquals(4,videoSeconds(video),0.01);
    // A large seek is rejected altogether: no poisoned position or completion can be persisted.
    assertThrows(BusinessException.class,()->learning.progress(-training,video,token,90,100,false,"seek"));
    assertEquals(4,videoSeconds(video),0.1);
  }

  @Test void slowResumeRefreshCreditsVerifiableTimeInsteadOfZero() throws Exception {
    long training=createTraining(null,false), video=accountingVideo(training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    learning.progress(-training,video,token,0,100,false,"start");
    ageVideoClock(video,600);
    learning.progress(-training,video,token,0,100,false,"resume");
    // The resume refresh arrived late: 4s of playback is reported after only 2s of server time.
    ageVideoClock(video,2);
    learning.progress(-training,video,token,4,100,false,"first-after-resume");
    assertEquals(2,videoSeconds(video),0.1);
    ageVideoClock(video,2);
    learning.progress(-training,video,token,6,100,false,"next");
    assertEquals(4,videoSeconds(video),0.1);
  }

  @Test void videoOutOfOrderPositionDoesNotReopenPreviouslyCreditedSegment() throws Exception {
    long training=createTraining(null,false), video=accountingVideo(training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    learning.progress(-training,video,token,0,100,false,"start");
    ageVideoClock(video,4);
    learning.progress(-training,video,token,4,100,false,"latest");
    var before=jdbc.queryForMap("SELECT studied_seconds,updated_at,last_play_position FROM candidate_video_progress WHERE video_id=?",video);
    learning.progress(-training,video,token,2,100,false,"older");
    assertEquals(before,jdbc.queryForMap("SELECT studied_seconds,updated_at,last_play_position FROM candidate_video_progress WHERE video_id=?",video));
    ageVideoClock(video,2);
    learning.progress(-training,video,token,6,100,false,"new-position");
    assertEquals(6,videoSeconds(video),0.01);
  }

  @Test void videoCarryCannotBeSpentByAnotherVideoOrByReading() throws Exception {
    long training=createTraining(null,false), first=accountingVideo(training), second=accountingVideo(training);
    long document=material(training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    learning.progress(-training,first,token,0,100,false,"start");
    ageVideoClock(first,6);
    learning.progress(-training,first,token,2,100,false,"slow");
    jdbc.update("UPDATE candidate_video_progress SET baseline_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 10 SECOND),updated_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 10 SECOND) WHERE video_id=?",second);
    assertThrows(BusinessException.class,()->learning.progress(-training,second,token,4,100,false,"other-video"));
    assertNull(jdbc.queryForObject("SELECT studied_seconds FROM candidate_video_progress WHERE video_id=?",Double.class,second),
        "Rejected progress must not initialize or credit another video");
    // Build carry again, then initialize document reading, which shares the employee clock.
    learning.progress(-training,first,token,2,100,false,"return");
    ageVideoClock(first,6);
    learning.progress(-training,first,token,4,100,false,"slow-again");
    String heartbeat=reading.heartbeat(-training,document,1,token,null,0).get("heartbeatToken").toString();
    jdbc.update("UPDATE candidate_material_progress SET last_seen=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 5 SECOND) WHERE material_id=?",document);
    var read=reading.heartbeat(-training,document,1,token,heartbeat,5);
    assertTrue(((Number)read.get("studiedSeconds")).doubleValue()<0.5);
    assertThrows(BusinessException.class,()->learning.progress(-training,first,token,6,100,false,"after-reading"));
    learning.progress(-training,first,token,4,100,false,"resync-after-reading");
    ageVideoClock(first,2);
    learning.progress(-training,first,token,6,100,false,"continue-after-reading");
    assertEquals(6,videoSeconds(first),0.1);
  }

  @Test void concurrentVideoRequestsShareOneEmployeeTimeBudget() throws Exception {
    long training=createTraining(null,false), first=accountingVideo(training), second=accountingVideo(training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    learning.progress(-training,first,token,0,100,false,"start-1");
    learning.progress(-training,second,token,0,100,false,"start-2");
    ageVideoClock(first,4); ageVideoClock(second,4);
    var gate=new java.util.concurrent.CyclicBarrier(2);
    var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      var a=pool.submit(()->{gate.await();assertThrows(BusinessException.class,()->learning.progress(-training,first,token,4,100,false,"one"));return true;});
      var b=pool.submit(()->{gate.await();return learning.progress(-training,second,token,4,100,false,"two");});
      a.get(10,java.util.concurrent.TimeUnit.SECONDS);b.get(10,java.util.concurrent.TimeUnit.SECONDS);
      assertTrue(videoSeconds(first)+videoSeconds(second)<=4.5,"Two windows cannot each claim the same four seconds");
    } finally {pool.shutdownNow();}
  }

  @Test void concurrentVideoRetriesCreditOnce() throws Exception {
    long training=createTraining(null,false), video=accountingVideo(training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    learning.progress(-training,video,token,0,100,false,"start");ageVideoClock(video,20);
    var gate=new java.util.concurrent.CyclicBarrier(2);
    var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      java.util.concurrent.Callable<Map<String,Object>> call=()->{gate.await();return learning.progress(-training,video,token,20,100,false,"same-request");};
      var a=pool.submit(call);var b=pool.submit(call);
      assertEquals(a.get(10,java.util.concurrent.TimeUnit.SECONDS),b.get(10,java.util.concurrent.TimeUnit.SECONDS));
      assertEquals(20,videoSeconds(video),0.01);
    } finally {pool.shutdownNow();}
  }

  @Test void lateCompletionAcknowledgementDoesNotResetNextVideoClock() throws Exception {
    long training = createTraining(null, false);
    long first = accountingVideo(training);
    long second = accountingVideo(training);
    jdbc.update("UPDATE training_video SET verified_duration_seconds=20 WHERE id=?", first);
    String token = learning.learning(-training, "测试学员", phone).get("token").toString();
    learning.progress(-training, first, token, 0, 20, false, "start");
    ageVideoClock(first, 20);
    learning.progress(-training, first, token, 20, 20, true, "finish");

    learning.progress(-training, second, token, 0, 100, false, "switch");
    ageVideoClock(second, 5);
    learning.progress(-training, first, token, 20, 20, true, "late-finish");
    learning.progress(-training, second, token, 5, 100, false, "normal");

    assertEquals(20, videoSeconds(first), 0.01);
    assertEquals(5, videoSeconds(second), 0.01);
  }

  @Test void switchingAfterDelayedReportsKeepsOnlyNewPlaybackOnEachVideo() throws Exception {
    long training = createTraining(null, false);
    long first = accountingVideo(training);
    long second = accountingVideo(training);
    String token = learning.learning(-training, "测试学员", phone).get("token").toString();

    learning.progress(-training, first, token, 0, 100, false, "start-first");
    ageVideoClock(first, 40);
    learning.progress(-training, first, token, 20, 100, false, "delayed");
    learning.progress(-training, first, token, 30, 100, false, "queued");
    assertEquals(30, videoSeconds(first), 0.01);

    learning.progress(-training, second, token, 0, 100, false, "switch");
    assertThrows(BusinessException.class,
        () -> learning.progress(-training, second, token, 10, 100, false, "old-budget"));
    ageVideoClock(second, 5);
    learning.progress(-training, second, token, 5, 100, false, "watch-second");
    learning.progress(-training, first, token, 20, 100, false, "late-overlap");
    ageVideoClock(second, 5);
    learning.progress(-training, second, token, 10, 100, false, "continue-second");
    assertEquals(10, videoSeconds(second), 0.01);

    learning.progress(-training, first, token, 30, 100, false, "return-first");
    ageVideoClock(first, 5);
    learning.progress(-training, first, token, 35, 100, false, "new-content");
    learning.progress(-training, first, token, 35, 100, false, "new-content");
    assertEquals(35, videoSeconds(first), 0.01);
  }

  @Test void videoLongTimeoutCarryIsBoundedAndDoesNotGrantUnlimitedCredit() throws Exception {
    long training=createTraining(null,false), video=accountingVideo(training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    learning.progress(-training,video,token,0,1000,false,"start");ageVideoClock(video,600);
    learning.progress(-training,video,token,2,1000,false,"very-late");
    assertEquals(2,videoSeconds(video),0.01);
    learning.progress(-training,video,token,122,1000,false,"queued");
    assertEquals(122,videoSeconds(video),0.01);
    assertThrows(BusinessException.class,()->learning.progress(-training,video,token,242,1000,false,"beyond-budget"));
    assertEquals(122,videoSeconds(video),0.1);
  }

  @Test void completedVideoReplayKeepsCompletionWithoutAddingStudyTime() throws Exception {
    long training=createTraining(null,false), video=accountingVideo(training);
    jdbc.update("UPDATE training_video SET verified_duration_seconds=? WHERE training_id=?", 20, training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    learning.progress(-training,video,token,0,20,false,"start");ageVideoClock(video,20);
    learning.progress(-training,video,token,20,20,true,"finish");
    learning.progress(-training,video,token,0,20,false,"replay");ageVideoClock(video,2);
    var replay=learning.progress(-training,video,token,2,20,false,"replay-playing");
    assertEquals(true,replay.get("completed"));assertEquals(20,videoSeconds(video),0.01);
    learning.progress(-training,video,token,18,20,false,"replay-seek");
    assertEquals(20,videoSeconds(video),0.01);
  }

  @Test void unfinishedReplayAndOverlappingReportsOnlyCreditNewFrontier() throws Exception {
    long training=createTraining(null,false), video=accountingVideo(training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    learning.progress(-training,video,token,0,100,false,"start");ageVideoClock(video,30);
    learning.progress(-training,video,token,30,100,false,"first-watch");
    for (int position : List.of(10,20,30)) {
      ageVideoClock(video,10);
      learning.progress(-training,video,token,position,100,false,"replay-"+position);
      assertEquals(30,videoSeconds(video),0.01);
    }
    ageVideoClock(video,5);
    learning.progress(-training,video,token,35,100,false,"new-part");
    learning.progress(-training,video,token,30,100,false,"late-overlap");
    ageVideoClock(video,5);
    learning.progress(-training,video,token,40,100,false,"new-part-2");
    assertEquals(40,videoSeconds(video),0.01);
  }

  @Test void completedHistoricalTimeAndCompletionTimestampsStayUnchangedOnReplay() throws Exception {
    long training=createTraining(null,false), video=accountingVideo(training);
    jdbc.update("UPDATE training_video SET verified_duration_seconds=? WHERE training_id=?", 20, training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    learning.progress(-training,video,token,0,20,false,"start");ageVideoClock(video,20);
    learning.progress(-training,video,token,20,20,true,"finish");
    // Existing records may already contain replay time. Do not silently rewrite history.
    jdbc.update("UPDATE candidate_video_progress SET studied_seconds=45 WHERE video_id=?",video);
    var before=jdbc.queryForMap("SELECT * FROM candidate_video_progress WHERE video_id=?",video);
    learning.progress(-training,video,token,0,20,false,"restart");
    learning.progress(-training,video,token,10,20,false,"replay");
    learning.progress(-training,video,token,20,20,true,"finish-again");
    learning.progress(-training,video,token,20,20,true,"finish");
    assertEquals(before,jdbc.queryForMap("SELECT * FROM candidate_video_progress WHERE video_id=?",video));
    assertDoesNotThrow(()->learning.requireComplete(-training,"测试学员",phone));
  }

  @Test void replayClearsCarryAndCannotDonateBudgetToAnotherVideo() throws Exception {
    long training=createTraining(null,false), first=accountingVideo(training), second=accountingVideo(training);
    jdbc.update("UPDATE training_video SET verified_duration_seconds=? WHERE training_id=?", 20, training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    learning.progress(-training,first,token,0,20,false,"start");ageVideoClock(first,60);
    learning.progress(-training,first,token,20,20,true,"finish");
    assertTrue(jdbc.queryForObject("SELECT video_carry_seconds FROM learning_clock WHERE employee_id=?",Double.class,employee)>30);
    learning.progress(-training,first,token,0,20,false,"replay-start");
    assertEquals(0,jdbc.queryForObject("SELECT video_carry_seconds FROM learning_clock WHERE employee_id=?",Double.class,employee),0.01);
    jdbc.update("UPDATE candidate_video_progress SET baseline_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 60 SECOND),updated_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 60 SECOND) WHERE video_id=?",second);
    assertThrows(BusinessException.class,()->learning.progress(-training,second,token,20,100,false,"other-video"));
    assertNull(jdbc.queryForObject("SELECT studied_seconds FROM candidate_video_progress WHERE video_id=?",Double.class,second));
    assertEquals(20,videoSeconds(first),0.01);
  }

  @Test void concurrentFinalSaveAndDistinctRetryIdsNeverCreditVideoTwice() throws Exception {
    long training=createTraining(null,false), video=accountingVideo(training);
    jdbc.update("UPDATE training_video SET verified_duration_seconds=? WHERE training_id=?", 20, training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    learning.progress(-training,video,token,0,20,false,"start");ageVideoClock(video,20);
    var gate=new java.util.concurrent.CyclicBarrier(2);
    var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      var a=pool.submit(()->{gate.await();return learning.progress(-training,video,token,20,20,true,"finish-one");});
      var b=pool.submit(()->{gate.await();return learning.progress(-training,video,token,20,20,true,"finish-two");});
      assertEquals(true,a.get(10,java.util.concurrent.TimeUnit.SECONDS).get("completed"));
      assertEquals(true,b.get(10,java.util.concurrent.TimeUnit.SECONDS).get("completed"));
      assertEquals(20,videoSeconds(video),0.01);
    } finally {pool.shutdownNow();}
  }

  @Test void idleSecondVideoCannotJumpOrUnlockExam() throws Exception {
    long exam=createExam(), training=createTraining(exam,false), first=accountingVideo(training), second=accountingVideo(training);
    jdbc.update("UPDATE training_video SET verified_duration_seconds=? WHERE training_id=?", 100, training);
    String token=learning.learning(exam,"测试学员",phone).get("token").toString();
    learning.progress(exam,first,token,0,100,false,"start-first");ageVideoClock(first,100);
    learning.progress(exam,first,token,100,100,true,"finish-first");
    jdbc.update("UPDATE candidate_video_progress SET baseline_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 600 SECOND),updated_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 600 SECOND) WHERE video_id=?",second);
    var before=jdbc.queryForMap("SELECT * FROM candidate_video_progress WHERE video_id=?",second);
    assertThrows(BusinessException.class,()->learning.progress(exam,second,token,100,100,true,"skip-second"));
    assertEquals(before,jdbc.queryForMap("SELECT * FROM candidate_video_progress WHERE video_id=?",second));
    assertThrows(BusinessException.class,()->learning.requireComplete(exam,"测试学员",phone));
    learning.progress(exam,second,token,0,100,false,"start-second");ageVideoClock(second,100);
    learning.progress(exam,second,token,100,100,true,"finish-second");
    assertDoesNotThrow(()->learning.requireComplete(exam,"测试学员",phone));
  }

  @Test void failedJumpDoesNotPoisonNextNormalSaveOrCompletion() throws Exception {
    long training=createTraining(null,false), video=accountingVideo(training);
    jdbc.update("UPDATE training_video SET verified_duration_seconds=? WHERE training_id=?", 100, training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    learning.progress(-training,video,token,0,100,false,"start");ageVideoClock(video,600);
    learning.progress(-training,video,token,0,100,false,"resume");
    var before=jdbc.queryForMap("SELECT * FROM candidate_video_progress WHERE video_id=?",video);
    assertThrows(BusinessException.class,()->learning.progress(-training,video,token,100,100,true,"jump"));
    assertEquals(before,jdbc.queryForMap("SELECT * FROM candidate_video_progress WHERE video_id=?",video));
    ageVideoClock(video,20);
    learning.progress(-training,video,token,20,100,false,"normal-delayed");
    ageVideoClock(video,80);
    learning.progress(-training,video,token,100,100,true,"normal-finish");
    assertEquals(100,videoSeconds(video),0.1);
  }

  @Test void repeatedToleranceCannotAccumulateAcrossRequestsOrResumeRefreshes() throws Exception {
    long training=createTraining(null,false), video=accountingVideo(training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    learning.progress(-training,video,token,0,100,false,"start");
    jdbc.update("UPDATE candidate_video_progress SET baseline_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 600 SECOND) WHERE video_id=?",video);
    learning.progress(-training,video,token,2,100,false,"early-event");
    learning.progress(-training,video,token,2,100,false,"resume-again");
    assertThrows(BusinessException.class,()->learning.progress(-training,video,token,4,100,false,"second-early-event"));
    assertEquals(2,jdbc.queryForObject("SELECT position_seconds FROM candidate_video_progress WHERE video_id=?",Double.class,video),0.01);
  }

  @Test void oldUnfinishedRecordResumesWithoutRewritingHistoryAndCompletedRecordStillReplays() throws Exception {
    long training=createTraining(null,false), video=accountingVideo(training);
    jdbc.update("UPDATE training_video SET verified_duration_seconds=? WHERE training_id=?", 100, training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    jdbc.update("UPDATE candidate_video_progress SET position_seconds=30,last_play_position=30,studied_seconds=25,baseline_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 600 SECOND) WHERE video_id=?",video);
    assertThrows(BusinessException.class,()->learning.progress(-training,video,token,100,100,true,"old-record-skip"));
    learning.progress(-training,video,token,30,100,false,"resync");
    assertEquals(25,videoSeconds(video),0.01);
    ageVideoClock(video,20);
    learning.progress(-training,video,token,50,100,false,"valid-new-part");
    assertEquals(45,videoSeconds(video),0.01);
    ageVideoClock(video,50);
    learning.progress(-training,video,token,100,100,true,"finish");
    assertEquals(95,videoSeconds(video),0.01);
    assertDoesNotThrow(()->learning.requireComplete(-training,"测试学员",phone));
    learning.progress(-training,video,token,0,100,false,"replay");
    assertEquals(95,videoSeconds(video),0.01);
  }

  @Test void idleTimeIsBoundedEvenWithoutAResumeReport() throws Exception {
    long training=createTraining(null,false), video=accountingVideo(training);
    jdbc.update("UPDATE training_video SET verified_duration_seconds=? WHERE training_id=?", 600, training);
    String token=learning.learning(-training,"测试学员",phone).get("token").toString();
    learning.progress(-training,video,token,0,600,false,"start");ageVideoClock(video,600);
    assertThrows(BusinessException.class,()->learning.progress(-training,video,token,600,600,true,"idle-skip"));
    assertEquals(0,videoSeconds(video),0.01);
    learning.progress(-training,video,token,0,600,false,"resync");
    for (int position=100;position<=600;position+=100) {
      ageVideoClock(video,100);
      learning.progress(-training,video,token,position,600,position==600,"normal-"+position);
    }
    assertEquals(600,videoSeconds(video),0.01);
    assertDoesNotThrow(()->learning.requireComplete(-training,"测试学员",phone));
  }

  @Test void videoValidationMigrationPreservesExistingProgressAndCompletion() throws Exception {
    String table="video_guard_migration_"+owner;
    jdbc.execute("CREATE TABLE "+table+" LIKE candidate_video_progress");
    try {
      jdbc.execute("ALTER TABLE "+table+" DROP COLUMN validation_balance");
      jdbc.update("INSERT INTO "+table+"(session_id,video_id,position_seconds,studied_seconds,completed,completed_at) VALUES(1,1,100,98,TRUE,'2026-12-01 10:00:00')");
      var before=jdbc.queryForMap("SELECT * FROM "+table);
      String sql=new String(new org.springframework.core.io.ClassPathResource("db/migration/V65__video_progress_validation_budget.sql").getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
      jdbc.execute(sql.replace("candidate_video_progress",table));
      var after=jdbc.queryForMap("SELECT * FROM "+table);
      assertTrue(after.containsKey("validation_balance"));assertNull(after.remove("validation_balance"));
      assertEquals(before,after);
    } finally {jdbc.execute("DROP TABLE "+table);}
  }

  @Test void supplementalVideoFreezesRequirementsWithoutInventingProgress() throws Exception {
    String extraPhone = "136" + String.format("%08d", SEQUENCE.incrementAndGet());
    long late = insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'新学员',?)", owner, department, extraPhone);
    long training = createTraining(null, false);
    long original = accountingVideo(training);
    learning.learning(-training, employee, "测试学员", phone);
    jdbc.update("UPDATE candidate_video_progress SET completed=TRUE,completed_at=CURRENT_TIMESTAMP(3),studied_seconds=10 WHERE video_id=?", original);
    var before = learnerRecords.detail(new AccountIdentity(employee, AccountType.EMPLOYEE, owner), training).get("training");
    String upload = UUID.randomUUID().toString();
    preparedRepo.reserve(new PreparedVideoRepository.Ticket(upload, owner, "补充.mp4", 50, "eds:training-videos/"+upload+".mp4", "READY", System.currentTimeMillis()+60000));
    assertThrows(BusinessException.class, () -> videoCorrections.preview(training, owner+1, upload));
    var preview = videoCorrections.preview(training, owner, upload);
    assertEquals(1, preview.get("requiredCount"));
    assertEquals(1, preview.get("optionalCount"));
    assertNotNull(preparedRepo.find(upload));
    String path = "/management/maintenance/trainings/" + training + "/corrections";
    var change = Map.of("kind", "VIDEO", "reason", "补充课程视频", "uploadId", upload,
        "version", jdbc.queryForObject("SELECT version FROM training WHERE id=?", Integer.class, training));
    String op = request(post(path+"/preview").header("Authorization",authorization), change).path("id").asText();
    var result = request(post(path+"/"+op+"/execute").header("Authorization",authorization), Map.of());
    assertEquals(preview.get("scopeHash"), result.path("scopeHash").asText());
    assertEquals(result, request(post(path+"/"+op+"/execute").header("Authorization",authorization), Map.of()));
    long video = result.path("videoId").asLong();
    assertThrows(BusinessException.class, () -> videoCorrections.apply(training, owner, upload));
    assertEquals(List.of(employee), jdbc.queryForList("SELECT employee_id FROM training_video_exemption WHERE video_id=?",Long.class, video));
    assertEquals(before, learnerRecords.detail(new AccountIdentity(employee, AccountType.EMPLOYEE, owner), training).get("training"));
    assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM candidate_video_progress WHERE video_id=?",Integer.class,video));
    assertTrue(trainingLogs.completedParticipants(training,owner).contains(employee));
    var current = (List<Map<String,Object>>)learning.learning(-training,employee,"测试学员",phone).get("videos");
    var optional = current.stream().filter(v -> ((Number)v.get("id")).longValue()==video).findFirst().orElseThrow();
    assertTrue(RepositoryRows.booleanValue(optional,"optional"));
    assertFalse(RepositoryRows.booleanValue(optional,"completed"));
    learning.requireComplete(-training, employee);
    learning.learning(-training,late,"新学员",extraPhone);
    jdbc.update("UPDATE candidate_video_progress p JOIN candidate_learning_session s ON s.id=p.session_id SET p.completed=TRUE WHERE p.video_id=? AND s.employee_id=?", original,late);
    assertThrows(BusinessException.class, () -> learning.requireComplete(-training,late));

    // A later maintenance operation credits just this video's missing seconds for completed learners.
    jdbc.update("UPDATE training_video SET verified_duration_seconds=60 WHERE id=?",video);
    var credit = Map.of("kind","VIDEO_HOURS","reason","补录历史学时","videoId",video,
        "version",jdbc.queryForObject("SELECT version FROM training WHERE id=?",Integer.class,training));
    var initial = request(post(path+"/preview").header("Authorization",authorization),credit);
    assertEquals(1,initial.at("/impact/credits").size());
    assertEquals(employee,initial.at("/impact/credits/0/employeeId").asLong());
    assertEquals(60,initial.at("/impact/credits/0/added").asDouble());
    jdbc.update("UPDATE candidate_video_progress p JOIN candidate_learning_session s ON s.id=p.session_id SET p.studied_seconds=15 WHERE s.employee_id=? AND p.video_id=?",employee,video);
    mvc.perform(post(path+"/"+initial.path("id").asText()+"/execute").header("Authorization",authorization)).andExpect(status().isBadRequest());
    var next = request(post(path+"/preview").header("Authorization",authorization),credit);
    assertEquals(45,next.at("/impact/credits/0/added").asDouble());
    String execute = path+"/"+next.path("id").asText()+"/execute";
    var receipt = request(post(execute).header("Authorization",authorization),Map.of());
    assertEquals(receipt,request(post(execute).header("Authorization",authorization),Map.of()));
    assertEquals(60,jdbc.queryForObject("SELECT SUM(studied_seconds) FROM candidate_video_progress WHERE video_id=?",Double.class,video));
    assertTrue(trainingLogs.completedParticipants(training,owner).contains(employee));
    assertThrows(BusinessException.class, () -> learning.requireComplete(-training,late));

  }

  @Test void learnerWhoFinishedMaterialsButNeverStartedExamMustWatchSupplement() throws Exception {
    long exam = createExam();
    long training = createTraining(exam, false);
    long original = accountingVideo(training);
    learning.learning(exam, employee, "测试学员", phone);
    jdbc.update("UPDATE candidate_video_progress SET completed=TRUE WHERE video_id=?", original);
    learning.requireComplete(exam, employee);
    String upload = UUID.randomUUID().toString();
    preparedRepo.reserve(new PreparedVideoRepository.Ticket(upload, owner, "补充.mp4", 50,
        "eds:training-videos/"+upload+".mp4", "READY", System.currentTimeMillis()+60000));
    assertEquals(0, videoCorrections.preview(training, owner, upload).get("optionalCount"));
    long added = ((Number)videoCorrections.apply(training, owner, upload).get("videoId")).longValue();
    var command = new com.aiquestion.controller.PublicExamController.CandidateCommand("测试学员",phone);
    assertThrows(BusinessException.class, () -> publicExams.start(exam, employee, command));
    learning.learning(exam, employee, "测试学员", phone);
    jdbc.update("UPDATE candidate_video_progress SET completed=TRUE WHERE video_id=?", added);
    assertNotNull(publicExams.start(exam, employee, command).data().get("attemptId"));
  }

  @Test void supplementalVideoExamExemptionChecksActualAttemptAndTargetAudience() throws Exception {
    long exam = createExam();
    String otherPhone = createConcurrentExamEmployee();
    startAttempt(exam, "另一学员", otherPhone);
    var command = trainingCommand(exam, false);
    command.put("audience", Map.of("type", "USERS", "ids", List.of(employee)));
    long target = request(post("/management/trainings").header("Authorization", authorization), command).path("id").asLong();
    String upload = UUID.randomUUID().toString();
    preparedRepo.reserve(new PreparedVideoRepository.Ticket(upload, owner, "补充.webm", 50, "eds:training-videos/"+upload+".webm", "READY", System.currentTimeMillis()+60000));
    var started = publicExams.start(exam,employee,new com.aiquestion.controller.PublicExamController.CandidateCommand("测试学员",phone)).data();
    assertNotNull(started.get("attemptId"));
    // Historical exam entry survives even when it predates a learning session.
    assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM candidate_learning_session WHERE task_id=? AND employee_id=?", Integer.class,exam,employee));
    assertEquals(1,videoCorrections.preview(target, owner,upload).get("optionalCount"));
    long video=((Number)videoCorrections.apply(target,owner,upload).get("videoId")).longValue();
    assertEquals(List.of(employee),jdbc.queryForList("SELECT employee_id FROM training_video_exemption WHERE video_id=?", Long.class,video));
    var session=learning.learning(exam,employee,"测试学员",phone);
    assertTrue(((List<Map<String,Object>>)session.get("videos")).stream().anyMatch(v -> ((Number)v.get("id")).longValue()==video && RepositoryRows.booleanValue(v,"optional")));
    learning.requireComplete(exam,employee);
    assertEquals(started.get("attemptId"),publicExams.start(exam,employee,new com.aiquestion.controller.PublicExamController.CandidateCommand("测试学员",phone)).data().get("attemptId"));
  }

  @Test void supplementalVideoHoursRequireOverallCompletionInTheSameTraining() throws Exception {
    long exam = createExam(), training = createTraining(exam,false);
    learning.learning(exam,employee,"测试学员",phone);
    var attempt = publicExams.start(exam,employee,new com.aiquestion.controller.PublicExamController.CandidateCommand("测试学员",phone)).data();
    long attemptId = ((Number)attempt.get("attemptId")).longValue();
    String upload = UUID.randomUUID().toString();
    preparedRepo.reserve(new PreparedVideoRepository.Ticket(upload,owner,"补传.mp4",50,"eds:training-videos/"+upload+".mp4","READY",System.currentTimeMillis()+60000));
    String path = "/management/maintenance/trainings/"+training+"/corrections";
    int version = jdbc.queryForObject("SELECT version FROM training WHERE id=?",Integer.class,training);
    var ticket = request(post(path+"/preview").header("Authorization",authorization),
        Map.of("kind","VIDEO","reason","补传","uploadId",upload,"version",version));
    long video = request(post(path+"/"+ticket.path("id").asText()+"/execute").header("Authorization",authorization),Map.of()).path("videoId").asLong();
    jdbc.update("UPDATE training_video SET verified_duration_seconds=90.5 WHERE id=?",video);
    var credit = Map.of("kind","VIDEO_HOURS","reason","补记学时","videoId",video,"version",version+1);
    assertEquals(0,request(post(path+"/preview").header("Authorization",authorization),credit).at("/impact/credits").size());
    jdbc.update("UPDATE assessment_attempt SET status='SUBMITTED',passed=1,score=100,submitted_at=NOW(3) WHERE id=?",attemptId);
    var preview = request(post(path+"/preview").header("Authorization",authorization),credit);
    assertEquals(90.5,preview.at("/impact/credits/0/added").asDouble());
    request(post(path+"/"+preview.path("id").asText()+"/execute").header("Authorization",authorization),Map.of());
    assertEquals(90.5,jdbc.queryForObject("SELECT studied_seconds FROM candidate_video_progress WHERE video_id=?",Double.class,video));
    var repeat = request(post(path+"/preview").header("Authorization",authorization),
        Map.of("kind","VIDEO_HOURS","reason","复核","videoId",video,"version",version+2));
    assertEquals(0.0,repeat.at("/impact/credits/0/added").asDouble());
    assertEquals(100,jdbc.queryForObject("SELECT score FROM assessment_attempt WHERE id=?",Integer.class,attemptId));
  }

  @Test void supplementalVideoWaitsForUncommittedCompletion() throws Exception {
    long training = createTraining(null,false);
    learning.learning(-training,employee,"测试学员",phone);
    String upload = UUID.randomUUID().toString();
    preparedRepo.reserve(new PreparedVideoRepository.Ticket(upload, owner, "补充.mp4", 50, "eds:training-videos/"+upload+".mp4", "READY", System.currentTimeMillis()+60000));
    assertEquals(0,videoCorrections.preview(training,owner,upload).get("optionalCount"));
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var pool = Executors.newFixedThreadPool(2);
    try {
      var completion = pool.submit(() -> readingTransaction().execute(status -> {
        learning.requireComplete(-training,employee);
        entered.countDown();
        awaitRelease(release);
        return true;
      }));
      assertTrue(entered.await(5,TimeUnit.SECONDS));
      var apply = pool.submit(() -> videoCorrections.apply(training,owner,upload));
      assertThrows(java.util.concurrent.TimeoutException.class, () -> apply.get(300,TimeUnit.MILLISECONDS));
      release.countDown();
      completion.get(5,TimeUnit.SECONDS);
      assertEquals(1,apply.get(5,TimeUnit.SECONDS).get("optionalCount"));
    } finally {
      release.countDown();
      pool.shutdownNow();
      pool.awaitTermination(5,TimeUnit.SECONDS);
    }
  }

  private long accountingVideo(long training) {
    return insert("INSERT INTO training_video(training_id,title,storage_path,content_type) VALUES(?,'计时测试视频','private.mp4','video/mp4')",training);
  }

  private void ageVideoClock(long video,int seconds) {
    jdbc.update("UPDATE candidate_video_progress SET baseline_at=TIMESTAMPADD(SECOND,?,baseline_at),updated_at=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(3)) WHERE video_id=?",-seconds,-seconds,video);
    jdbc.update("UPDATE learning_clock SET credited_at=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(3)) WHERE employee_id=?",-seconds,employee);
  }
  private double videoSeconds(long video) {
    return jdbc.queryForObject("SELECT studied_seconds FROM candidate_video_progress WHERE video_id=?",Double.class,video);
  }

  @Test void randomExamSnapshotsQuestionsOnceAndResumesSameAttempt() throws Exception {
    long exam = createExam();
    long paper = jdbc.queryForObject("SELECT paper_id FROM assessment_task WHERE id=?", Long.class, exam);
    long bank = insert("INSERT INTO question_bank(name,category,created_by,created_at,updated_at) VALUES('随机题库','安全',?,CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))", owner);
    for (int i = 0; i < 3; i++)
      insert("INSERT INTO question_item(bank_id,question_type,stem,answer_text,score,created_by) VALUES(?,'SINGLE','随机试题','A',50,?)", bank, owner);
    jdbc.update("UPDATE test_paper SET mode='RANDOM',total_score=100 WHERE id=?", paper);
    jdbc.update("INSERT INTO test_paper_random_bank(paper_id,bank_id,single_count,single_score) VALUES(?,?,2,50)", paper, bank);
    var identity = request(post("/learner/session"), Map.of("type", "EXAM", "id", exam, "name", "测试学员", "phone", phone));
    String learner = "Bearer " + identity.path("token").path("accessToken").asText();
    var started = request(post("/public/exams/" + exam + "/start").header("Authorization", learner), Map.of("name", "测试学员", "phone", phone));
    long attempt = started.path("attemptId").asLong();
    var questions = jdbc.queryForList("SELECT question_id FROM assessment_attempt_question WHERE attempt_id=? ORDER BY sort_no", Long.class, attempt);
    assertEquals(2, questions.size());
    var resumed = request(post("/public/exams/" + exam + "/start").header("Authorization", learner), Map.of("name", "测试学员", "phone", phone));
    assertEquals(attempt, resumed.path("attemptId").asLong());
    assertEquals(questions, jdbc.queryForList("SELECT question_id FROM assessment_attempt_question WHERE attempt_id=? ORDER BY sort_no", Long.class, attempt));
  }

  @Test void departmentTransferPreservesHistoryAndAssignsPublishedUnendedTrainings() throws Exception {
    long oldCourse = createTraining(null, false);
    jdbc.update("UPDATE training SET audience_type='DEPARTMENT' WHERE id=?", oldCourse);
    jdbc.update("INSERT INTO training_scope_target(training_id,target_id) VALUES(?,?)", oldCourse, department);
    long video = insert("INSERT INTO training_video(training_id,title,storage_path,content_type) VALUES(?,'调岗进度视频','transfer.mp4','video/mp4')", oldCourse);
    var entry = learning.learning(-oldCourse, "测试学员", phone);
    long session = jdbc.queryForObject("SELECT id FROM candidate_learning_session WHERE token=?", Long.class, entry.get("token"));
    jdbc.update("UPDATE candidate_video_progress SET position_seconds=30,studied_seconds=30,completed=FALSE WHERE session_id=? AND video_id=?", session, video);
    var progressBefore = jdbc.queryForList("SELECT * FROM candidate_video_progress WHERE session_id=?", session);
    var audienceBefore = jdbc.queryForMap("SELECT * FROM training_audience WHERE training_id=? AND employee_id=?", oldCourse, employee);
    // Existing submitted result must survive the department change unchanged.
    long exam = createExam();
    long examCourse = createTraining(exam, false);
    long participant = insert("INSERT INTO assessment_participant(task_id,employee_id,candidate_name,phone,status,attempt_count) VALUES(?,?,'测试学员',?,'SUBMITTED',1)", exam, employee, phone);
    long attempt = insert("INSERT INTO assessment_attempt(task_id,participant_id,attempt_no,status,total_score,score,passed,started_at,submitted_at) VALUES(?,?,1,'SUBMITTED',100,80,TRUE,CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))", exam, participant);
    var resultBefore = jdbc.queryForMap("SELECT * FROM assessment_attempt WHERE id=?", attempt);
    long nextDepartment = insert("INSERT INTO organization_department(created_by,name) VALUES(?,'调岗目标部门')", owner);
    insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'目标部门学员',?)",owner,nextDepartment,"136"+String.format("%08d",SEQUENCE.incrementAndGet()));
    List<Long> newCourses = new ArrayList<>();
    for (int i=0;i<6;i++) {
      var command = trainingCommand(null, i==1);
      command.put("audience", Map.of("type","DEPARTMENT","ids",List.of(nextDepartment)));
      long course = request(post("/management/trainings").header("Authorization",authorization),command).path("id").asLong();
      newCourses.add(course);
    }
    long current=newCourses.get(0), future=newCourses.get(1), noDeadline=newCourses.get(2),
        ended=newCourses.get(3), elective=newCourses.get(4), exactBoundary=newCourses.get(5);
    jdbc.update("UPDATE training SET end_at=NULL WHERE id=?",noDeadline);
    jdbc.update("UPDATE training SET end_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 1 DAY) WHERE id=?",ended);
    jdbc.update("UPDATE training SET end_at=CURRENT_TIMESTAMP(3) WHERE id=?",exactBoundary);
    jdbc.update("UPDATE training SET requirement_type='ELECTIVE' WHERE id=?",elective);
    // An unrelated department's course must not be allocated either.
    long unrelatedDepartment=insert("INSERT INTO organization_department(created_by,name) VALUES(?,'无关部门')",owner);
    insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'无关学员',?)",owner,unrelatedDepartment,"136"+String.format("%08d",SEQUENCE.incrementAndGet()));
    var otherCommand=trainingCommand(null,false);
    otherCommand.put("audience",Map.of("type","DEPARTMENT","ids",List.of(unrelatedDepartment)));
    long unrelated=request(post("/management/trainings").header("Authorization",authorization),otherCommand).path("id").asLong();
    var transfer=Map.of("name","测试学员","phone",phone,"departmentId",nextDepartment,"status","ACTIVE");
    request(put("/management/employees/"+employee).header("Authorization",authorization),transfer);
    assertEquals(nextDepartment,jdbc.queryForObject("SELECT department_id FROM organization_employee WHERE id=?",Long.class,employee));
    List<Long> expected=new ArrayList<>(List.of(oldCourse,examCourse,current,future,noDeadline,elective)); Collections.sort(expected);
    assertEquals(expected,jdbc.queryForList("SELECT training_id FROM training_audience WHERE employee_id=? ORDER BY training_id",Long.class,employee),
        "Published not-ended courses, including future-start and elective courses, must be added");
    assertEquals(entry.get("token"),learning.learning(-oldCourse,"测试学员",phone).get("token"));
    assertNotNull(learning.learning(-current,"测试学员",phone).get("token"));
    var allAssignments=jdbc.queryForList("SELECT * FROM training_audience WHERE employee_id=? ORDER BY training_id",employee);
    // Repeated save and a move back must neither duplicate nor reset assignments.
    request(put("/management/employees/"+employee).header("Authorization",authorization),transfer);
    request(put("/management/employees/"+employee).header("Authorization",authorization),
        Map.of("name","测试学员","phone",phone,"departmentId",department,"status","ACTIVE"));
    assertEquals(allAssignments,jdbc.queryForList("SELECT * FROM training_audience WHERE employee_id=? ORDER BY training_id",employee));
    assertEquals(audienceBefore,jdbc.queryForMap("SELECT * FROM training_audience WHERE training_id=? AND employee_id=?",oldCourse,employee));
    assertEquals(progressBefore,jdbc.queryForList("SELECT * FROM candidate_video_progress WHERE session_id=?",session));
    assertEquals(resultBefore,jdbc.queryForMap("SELECT * FROM assessment_attempt WHERE id=?",attempt));
    // Actual reporting query retains the department snapshot for each assignment.
    try(var sql=sqlSessions.openSession()) {
      var rows=sql.getMapper(DashboardRepository.class).rows(owner,Map.of());
      var old=rows.stream().filter(r->((Number)r.get("trainingId")).longValue()==oldCourse).findFirst().orElseThrow();
      assertEquals(department,((Number)old.get("departmentId")).longValue());
      assertEquals(30.0,((Number)old.get("studiedSeconds")).doubleValue(),0.001);
      assertEquals(0,((Number)old.get("completedUnits")).intValue());
      var added=rows.stream().filter(r->((Number)r.get("trainingId")).longValue()==current).findFirst().orElseThrow();
      assertEquals(nextDepartment,((Number)added.get("departmentId")).longValue());
    }
    assertEquals(entry.get("token"),learning.learning(-oldCourse,"测试学员",phone).get("token"));
    assertNotNull(learning.learning(-current,"测试学员",phone).get("token"));
  }

  @Test void automaticAssignmentChecksBeijingEndAgainUnderLockIncludingExactBoundary() throws Exception {
    long course=createTraining(null,false);
    try(var sql=sqlSessions.openSession(true); var statement=sql.getConnection().createStatement()) {
      var repository=sql.getMapper(RequiredTrainingAssignmentRepository.class);
      try {
        // Freeze the database clock, then deliberately use UTC as the session timezone.
        statement.execute("SET timestamp=1795510800");
        statement.execute("SET time_zone='+00:00'");
        statement.executeUpdate("UPDATE training SET end_at=DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 8 HOUR) WHERE id="+course);
        assertTrue(repository.findMatchingTrainings(owner,department).isEmpty());
        assertTrue(repository.lockMatchingTraining(course,owner,department).isEmpty());
        statement.executeUpdate("UPDATE training SET end_at=DATE_ADD(DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 8 HOUR),INTERVAL 1 SECOND) WHERE id="+course);
        assertEquals(1,repository.findMatchingTrainings(owner,department).size());
        assertEquals(1,repository.lockMatchingTraining(course,owner,department).size());
        // A course can expire after the initial scan; the locking lookup must exclude it.
        statement.executeUpdate("UPDATE training SET end_at=DATE_SUB(DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 8 HOUR),INTERVAL 1 SECOND) WHERE id="+course);
        assertTrue(repository.lockMatchingTraining(course,owner,department).isEmpty());
        statement.executeUpdate("UPDATE training SET end_at=NULL WHERE id="+course);
        assertEquals(1,repository.findMatchingTrainings(owner,department).size());
        assertEquals(1,repository.lockMatchingTraining(course,owner,department).size());
      } finally {
        statement.execute("SET timestamp=0");
        statement.execute("SET time_zone='+08:00'");
      }
    }
  }

  @Test void departmentRestorationAssignsOnlyItsActiveEmployeesAndPreservesProgress() throws Exception {
    long training = createTraining(null, false);
    long material = material(training);
    String token = learning.learning(-training, "测试学员", phone).get("token").toString();
    reading.heartbeat(-training, material, 1, token, null, 0);
    var beforeProgress = jdbc.queryForList("SELECT * FROM candidate_material_progress WHERE material_id=?", material);
    Object assignedAt = jdbc.queryForObject("SELECT assigned_at FROM training_audience WHERE training_id=? AND employee_id=?", Object.class, training, employee);
    long otherDepartment = insert("INSERT INTO organization_department(created_by,name) VALUES(?,'其他部门')", owner);
    long second = insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'第二学员',?)", owner, department, "136" + String.format("%08d", SEQUENCE.incrementAndGet()));
    long inactive = insert("INSERT INTO organization_employee(created_by,department_id,name,phone,status) VALUES(?,?,'停用学员',?,'INACTIVE')", owner, department, "136" + String.format("%08d", SEQUENCE.incrementAndGet()));
    long other = insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'其他部门学员',?)", owner, otherDepartment, "136" + String.format("%08d", SEQUENCE.incrementAndGet()));
    long foreignOwner = insert("INSERT INTO app_user(name,phone,password_hash,role_code,created_at,updated_at) VALUES(UUID(),?,'unused','ADMIN',CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))", "138" + String.format("%08d", SEQUENCE.incrementAndGet()));
    long foreign = insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'其他企业学员',?)", foreignOwner, otherDepartment, "136" + String.format("%08d", SEQUENCE.incrementAndGet()));
    request(put("/management/departments/" + department).header("Authorization", authorization), Map.of("name", "改名", "status", "ACTIVE"));
    assertEquals(List.of(employee), jdbc.queryForList("SELECT employee_id FROM training_audience WHERE training_id=? ORDER BY employee_id", Long.class, training));
    for (int cycle = 0; cycle < 2; cycle++) {
      request(put("/management/departments/" + department).header("Authorization", authorization), Map.of("name", "恢复回归", "status", "INACTIVE"));
      request(put("/management/departments/" + department).header("Authorization", authorization), Map.of("name", "恢复回归", "status", "ACTIVE"));
    }
    assertEquals(List.of(employee, second), jdbc.queryForList("SELECT employee_id FROM training_audience WHERE training_id=? ORDER BY employee_id", Long.class, training));
    assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM training_audience WHERE training_id=? AND employee_id IN (?,?,?)", Integer.class, training, inactive, other, foreign));
    assertEquals(assignedAt, jdbc.queryForObject("SELECT assigned_at FROM training_audience WHERE training_id=? AND employee_id=?", Object.class, training, employee));
    assertEquals(beforeProgress, jdbc.queryForList("SELECT * FROM candidate_material_progress WHERE material_id=?", material));
  }

  @Test void catalogQuestionPaperAndExamManagementLifecycleUsesRealSql() throws Exception {
    long category = request(post("/management/bank-categories").header("Authorization", authorization), Map.of("name", "测试分类")).path("id").asLong();
    request(put("/management/bank-categories/" + category).header("Authorization", authorization), Map.of("name", "分类修改"));
    long bank = request(post("/management/banks").header("Authorization", authorization), Map.of("name", "题库回归", "category", "安全", "published", true)).path("id").asLong();
    var question = Map.of("bankId", bank, "questionType", "SINGLE", "stem", "测试选择", "answerText", "A",
        "options", List.of(Map.of("optionKey", "A", "optionText", "正确", "correct", true), Map.of("optionKey", "B", "optionText", "错误", "correct", false)));
    long q = request(post("/management/questions").header("Authorization", authorization), question).path("id").asLong();
    assertEquals("MEDIUM", jdbc.queryForObject("SELECT difficulty FROM question_item WHERE id=?", String.class, q));
    assertEquals(0, jdbc.queryForObject("SELECT score FROM question_item WHERE id=?", Integer.class, q));
    request(put("/management/questions/" + q).header("Authorization", authorization), question);
    long paper = request(post("/management/papers").header("Authorization", authorization), Map.of("name", "业务试卷", "mode", "FIXED", "totalScore", 100, "passScore", 60, "durationMinutes", 30)).path("id").asLong();
    request(post("/management/papers/" + paper + "/questions").header("Authorization", authorization), Map.of("questionId", q, "score", 100));
    request(patch("/management/papers/" + paper + "/status").param("value", "PUBLISHED").header("Authorization", authorization), Map.of());
    long copied = request(post("/management/papers/" + paper + "/copy").header("Authorization", authorization), Map.of("name", "试卷副本")).path("id").asLong();
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM test_paper_question WHERE paper_id=?", Integer.class, copied));
    request(delete("/management/papers/" + copied).header("Authorization", authorization), Map.of());
    long exam = request(post("/management/assessments").header("Authorization", authorization), Map.of("name", "业务考试", "paperId", paper, "startAt", LocalDateTime.now().plusDays(1).toString(), "endAt", LocalDateTime.now().plusDays(2).toString())).path("id").asLong();
    for (String path : List.of("/management/assessments/" + exam, "/management/assessments/" + exam + "/statistics", "/management/assessments/" + exam + "/records", "/management/assessments/" + exam + "/roster", "/management/papers/" + paper + "/questions"))
      mvc.perform(get(path).header("Authorization", authorization)).andExpect(status().isOk());
    mvc.perform(delete("/management/questions/" + q).header("Authorization", authorization)).andExpect(status().isBadRequest());
    request(delete("/management/assessments/" + exam).header("Authorization", authorization), Map.of());
    request(delete("/management/papers/" + paper).header("Authorization", authorization), Map.of());
    request(delete("/management/questions/" + q).header("Authorization", authorization), Map.of());
    request(delete("/management/banks/" + bank).header("Authorization", authorization), Map.of());
    request(delete("/management/bank-categories/" + category).header("Authorization", authorization), Map.of());
  }

  @Test void managementAndPublicReadEndpointsExecuteAgainstMigratedSchema() throws Exception {
    long training = createTraining(null, false);
    for (String path : List.of("/management/departments", "/management/employees", "/management/bank-categories", "/management/banks", "/management/papers", "/management/assessments", "/management/trainings", "/management/trainings/" + training + "/learning-records", "/management/trainings/" + training + "/materials", "/management/trainings/" + training + "/responses", "/management/trainings/" + training + "/reminders", "/management/dashboard", "/management/overview", "/auth/me", "/profile/records", "/profile/mistakes")) {
      mvc.perform(get(path).header("Authorization", authorization)).andExpect(status().isOk());
      if (path.startsWith("/management/")) mvc.perform(get(path)).andExpect(status().isUnauthorized());
    }
    for (String path : List.of("/public/banks", "/public/bank-categories", "/public/self-tests", "/public/news"))
      mvc.perform(get(path)).andExpect(status().isOk());
    String learner = learnerToken(training);
    for (String path : List.of("/learner/me", "/learner/trainings", "/learner/trainings/" + training, "/learner/records", "/learner/exams", "/learner/mistakes"))
      mvc.perform(get(path).header("Authorization", learner)).andExpect(status().isOk());
  }

  @Test void noMaterialTrainingCompletionAndSurveyPersistAndRejectInvalidAnswers() throws Exception {
    var command = trainingCommand(null, false);
    command.put("surveyEnabled", true);
    command.put("questions", List.of(Map.of("id", "rating", "type", "RATING", "title", "满意度", "required", true, "options", List.of())));
    long training = request(post("/management/trainings").header("Authorization", authorization), command).path("id").asLong();
    String learner = learnerToken(training);
    var session = request(post("/public/courses/" + training + "/learning").header("Authorization", learner), Map.of("name", "测试学员", "phone", phone));
    request(post("/public/courses/" + training + "/complete").header("Authorization", learner), Map.of("token", session.path("token").asText()));
    var survey = json.readTree(mvc.perform(get("/trainings/" + training + "/survey").header("Authorization", learner)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
    int version = survey.path("version").asInt();
    mvc.perform(post("/trainings/" + training + "/survey").header("Authorization", learner).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("version", version, "answers", Map.of("rating", "9"))))).andExpect(status().isBadRequest());
    request(post("/trainings/" + training + "/survey").header("Authorization", learner), Map.of("version", version, "answers", Map.of("rating", "5")));
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM training_survey_response WHERE training_id=?", Integer.class, training));
    mvc.perform(delete("/management/trainings/" + training).header("Authorization", authorization)).andExpect(status().isBadRequest());
  }

  @Test void restoredDepartmentRespectsScopesAndPreservesOriginalPaperBinding() throws Exception {
    long departmentCourse = createTraining(null, false);
    long optionalCourse = createTraining(null, false);
    long usersCourse = createTraining(null, false);
    long unrelatedCourse = createTraining(null, false);
    long exam = createExam();
    long excludedCourse = createTraining(exam, false);
    jdbc.update("UPDATE training SET audience_type='DEPARTMENT' WHERE id IN (?,?)", departmentCourse, unrelatedCourse);
    jdbc.update("INSERT INTO training_scope_target(training_id,target_id) VALUES(?,?),(?,?)", departmentCourse, department, unrelatedCourse, department + 999999);
    jdbc.update("UPDATE training SET requirement_type='OPTIONAL' WHERE id=?", optionalCourse);
    jdbc.update("UPDATE training SET audience_type='USERS' WHERE id=?", usersCourse);
    long participant = insert("INSERT INTO assessment_participant(task_id,candidate_name,phone,employee_id) VALUES(?,'测试学员',?,?)", exam, phone, employee);
    insert("INSERT INTO assessment_attempt(task_id,participant_id,attempt_no,status,started_at,submitted_at) VALUES(?,?,1,'SUBMITTED',CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))", exam, participant);
    jdbc.update("DELETE FROM training_audience WHERE training_id IN (?,?,?,?,?)", departmentCourse, optionalCourse, usersCourse, unrelatedCourse, excludedCourse);
    request(put("/management/departments/" + department).header("Authorization", authorization), Map.of("name", "范围回归", "status", "INACTIVE"));
    request(put("/management/departments/" + department).header("Authorization", authorization), Map.of("name", "范围回归", "status", "ACTIVE"));
    // Restoring the original training is permitted; a binding only excludes other trainings.
    assertEquals(List.of(departmentCourse, excludedCourse), jdbc.queryForList("SELECT training_id FROM training_audience WHERE employee_id=? ORDER BY training_id", Long.class, employee));
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM assessment_attempt WHERE task_id=? AND status='SUBMITTED'", Integer.class, exam));
  }

  @Test void realExamGradesAllQuestionTypesAndEnforcesRetakeAndDeadline() throws Exception {
    long exam = createExam();
    long paper = jdbc.queryForObject("SELECT paper_id FROM assessment_task WHERE id=?", Long.class, exam);
    jdbc.update("UPDATE assessment_task SET allow_retake=TRUE,max_attempts=2,duration_minutes=1 WHERE id=?", exam);
    jdbc.update("UPDATE test_paper SET total_score=30,pass_score=20 WHERE id=?", paper);
    long bank = insert("INSERT INTO question_bank(name,category,created_by,created_at,updated_at) VALUES('判分回归','安全',?,CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))", owner);
    List<Long> questions = new ArrayList<>();
    for (String type : List.of("SINGLE", "MULTIPLE", "TRUE_FALSE")) {
      long q = insert("INSERT INTO question_item(bank_id,question_type,stem,answer_text,score,created_by) VALUES(?,?,?, ?,10,?)", bank, type, type, type.equals("SINGLE") ? "A" : type.equals("MULTIPLE") ? "A,B" : "TRUE", owner);
      questions.add(q);
      jdbc.update("INSERT INTO test_paper_question(paper_id,question_id,score) VALUES(?,?,10)", paper, q);
    }
    var emptyStats = statisticsDetail(exam, false);
    assertEquals(30, emptyStats.path("overview").path("totalScore").asInt());
    assertEquals(20, emptyStats.path("overview").path("passScore").asInt());
    assertEquals(0, emptyStats.path("overview").path("participantCount").asInt());
    var identity = request(post("/learner/session"), Map.of("type", "EXAM", "id", exam, "name", "测试学员", "phone", phone));
    String learner = "Bearer " + identity.path("token").path("accessToken").asText();
    long first = request(post("/public/exams/" + exam + "/start").header("Authorization", learner), Map.of("name", "测试学员", "phone", phone)).path("attemptId").asLong();
    for (int i = 0; i < 3; i++)
      request(put("/public/exams/attempts/" + first + "/answers/" + questions.get(i)).header("Authorization", learner), Map.of("answer", List.of("A", "A,B", "TRUE").get(i)));
    var result = request(post("/public/exams/attempts/" + first + "/submit").header("Authorization", learner), Map.of());
    assertEquals(30, result.path("score").asInt());
    mvc.perform(put("/public/exams/attempts/" + first + "/answers/" + questions.get(0)).header("Authorization", learner).contentType(MediaType.APPLICATION_JSON).content("{\"answer\":\"B\"}")).andExpect(status().isBadRequest());
    long second = request(post("/public/exams/" + exam + "/start").header("Authorization", learner), Map.of("name", "测试学员", "phone", phone)).path("attemptId").asLong();
    assertNotEquals(first, second);
    var inProgressStats = statisticsDetail(exam, false);
    assertEquals(1, inProgressStats.path("overview").path("participantCount").asInt());
    assertEquals(30, inProgressStats.path("overview").path("averageScore").asInt());

    jdbc.update("UPDATE assessment_attempt SET started_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 2 MINUTE) WHERE id=?", second);
    request(post("/public/exams/attempts/" + second + "/submit").header("Authorization", learner), Map.of());
    assertEquals(0, jdbc.queryForObject("SELECT score FROM assessment_attempt WHERE id=?", Integer.class, second));
    request(post("/public/exams/" + exam + "/start").header("Authorization", learner), Map.of("name", "测试学员", "phone", phone));
    assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM assessment_attempt WHERE task_id=?", Integer.class, exam));
    var stats = json.readTree(mvc.perform(get("/management/assessments/" + exam + "/statistics").header("Authorization", authorization)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
    assertEquals(1, stats.path("totalCount").asInt());
    assertEquals(0, stats.path("averageScore").asDouble());
    assertEquals(0, stats.path("passedCount").asInt());
    var allStats = json.readTree(mvc.perform(get("/management/assessments/" + exam + "/statistics").param("includeRetake", "true").header("Authorization", authorization)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
    assertEquals(2, allStats.path("totalCount").asInt());
    assertEquals(15, allStats.path("averageScore").asDouble());
    assertEquals(1, allStats.path("passedCount").asInt());
    jdbc.update("UPDATE assessment_attempt SET started_at='2026-11-12 10:00:00',submitted_at='2026-11-12 10:02:00' WHERE id=?", first);
    jdbc.update("UPDATE assessment_attempt SET started_at='2026-11-12 10:03:00',submitted_at='2026-11-12 10:06:00' WHERE id=?", second);
    var detail = statisticsDetail(exam, false);
    assertEquals(1, detail.path("overview").path("participantCount").asInt());
    assertEquals(0, detail.path("overview").path("averageScore").asDouble());
    assertEquals(0, detail.path("overview").path("passRate").asDouble());
    assertEquals(180, detail.path("overview").path("averageDurationSeconds").asDouble());
    assertEquals(1, detail.path("submissionTrend").size());
    assertEquals(3, detail.path("typeScore").size());
    assertEquals(3, detail.path("difficultQuestions").size());
    for (var type : detail.path("typeScore")) assertEquals(0, type.path("correctRate").asDouble());
    for (var question : detail.path("difficultQuestions")) assertEquals(0, question.path("correctRate").asDouble());
    var allDetail = statisticsDetail(exam, true);
    assertEquals(2, allDetail.path("overview").path("participantCount").asInt());
    assertEquals(15, allDetail.path("overview").path("averageScore").asDouble());
    assertEquals(50, allDetail.path("overview").path("passRate").asDouble());
    assertEquals(30, allDetail.path("overview").path("highestScore").asDouble());
    assertEquals(0, allDetail.path("overview").path("lowestScore").asDouble());
    assertEquals(150, allDetail.path("overview").path("averageDurationSeconds").asDouble());
    assertEquals(2, allDetail.path("submissionTrend").size());
    assertEquals(2, allDetail.path("passDistribution").size());
    assertEquals(2, allDetail.path("scoreDistribution").size());
    for (var type : allDetail.path("typeScore")) assertEquals(50, type.path("correctRate").asDouble());
    for (var question : allDetail.path("difficultQuestions")) assertEquals(50, question.path("correctRate").asDouble());
    long otherTask = insert("INSERT INTO assessment_task(name,paper_id,created_by,start_at,end_at) VALUES('另一期',?,?,CURRENT_TIMESTAMP(3),DATE_ADD(CURRENT_TIMESTAMP(3),INTERVAL 1 DAY))", paper, owner);
    assertEquals(0, statisticsDetail(otherTask, true).path("overview").path("participantCount").asInt());

  }

  @Test void completedEmployeeIsExcludedFromOverdueRemindersDespiteDifferentHistoricalContactDetails() throws Exception {
    long training = createTraining(null, false);
    learning.learning(-training, "测试学员", phone);
    learning.requireComplete(-training, employee);
    jdbc.update("UPDATE candidate_learning_session SET candidate_name='历史姓名' WHERE training_id=? AND employee_id=?", training, employee);
    jdbc.update("UPDATE training SET end_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 1 HOUR) WHERE id=?", training);
    assertTrue(trainingLogs.completedParticipants(training, owner).contains(employee));
    String url = "/management/trainings/" + training + "/reminders";
    var preview = mvc.perform(get(url).header("Authorization", authorization)).andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString();
    assertTrue(json.readTree(preview).path("data").get("recipients").isEmpty());
    var result = request(post(url).header("Authorization", authorization),
        Map.of("requestId", UUID.randomUUID().toString(), "employeeIds", List.of(employee)));
    assertEquals("SKIPPED", result.get(0).path("status").asText());
    verify(mailer, never()).send(anyString(), anyString(), anyLong(), anyString(), anyList(), any(), any());
  }

  @Test void bulkReminderRechecksEachRecipientAfterThePreviousDelivery() throws Exception {
    var employees = new ArrayList<>(List.of(employee));
    for (String name : List.of("完课", "移出", "换邮箱")) {
      String newPhone = "137" + String.format("%08d", SEQUENCE.incrementAndGet());
      employees.add(insert("INSERT INTO organization_employee(created_by,department_id,name,phone,email) VALUES(?,?,?,?,?)",
          owner, department, name, newPhone, newPhone + "@example.invalid"));
    }
    var command = trainingCommand(null, false);
    command.put("audience", Map.of("type", "USERS", "ids", employees));
    long training = request(post("/management/trainings").header("Authorization", authorization), command).path("id").asLong();
    long completed = employees.get(1), removed = employees.get(2), movedEmail = employees.get(3);
    String learnerPhone = jdbc.queryForObject("SELECT phone FROM organization_employee WHERE id=?", String.class, completed);
    learning.learning(-training, "完课", learnerPhone);
    jdbc.update("UPDATE training SET end_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 1 HOUR) WHERE id=?", training);
    jdbc.update("UPDATE organization_employee SET email='first@example.invalid' WHERE id=?", employee);
    doAnswer(call -> {
      jdbc.update("UPDATE candidate_learning_session SET completed_at=CURRENT_TIMESTAMP(3) WHERE training_id=? AND employee_id=?", training, completed);
      jdbc.update("DELETE FROM training_audience WHERE training_id=? AND employee_id=?", training, removed);
      jdbc.update("UPDATE organization_employee SET email='new@example.invalid' WHERE id=?", movedEmail);
      return null;
    }).when(mailer).send(eq("first@example.invalid"), anyString(), eq(training), anyString(), anyList(), anyString(), anyString());

    var results = request(post("/management/trainings/" + training + "/reminders").header("Authorization", authorization),
        Map.of("requestId", UUID.randomUUID().toString(), "employeeIds", employees));
    assertEquals(List.of("SENT", "SKIPPED", "SKIPPED", "SENT"), results.findValuesAsText("status"));
    verify(mailer).send(eq("new@example.invalid"), anyString(), eq(training), anyString(), anyList(), anyString(), anyString());
    assertEquals(List.of("first@example.invalid", "new@example.invalid"), jdbc.queryForList(
        "SELECT email FROM training_reminder_delivery WHERE training_id=? ORDER BY id", String.class, training));
  }

  @Test void reminderDeliveryIsIdempotentAndStoresFailureWithoutSendingRealMail() throws Exception {
    long training = createTraining(null, false);
    jdbc.update("UPDATE training SET end_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 1 HOUR) WHERE id=?", training);
    jdbc.update("UPDATE organization_employee SET email='learner@example.invalid' WHERE id=?", employee);
    when(mailer.configured()).thenReturn(true);
    String requestId = UUID.randomUUID().toString();
    var command = Map.of("requestId", requestId, "employeeIds", List.of(employee));
    var first = request(post("/management/trainings/" + training + "/reminders").header("Authorization", authorization), command);
    assertEquals("SENT", first.get(0).path("status").asText());
    var repeated = request(post("/management/trainings/" + training + "/reminders").header("Authorization", authorization), command);
    assertEquals("SKIPPED", repeated.get(0).path("status").asText());
    verify(mailer, times(1)).send(anyString(), anyString(), eq(training), anyString(), anyList(), anyString(), anyString());
    doThrow(new org.springframework.mail.MailSendException("test transport failure")).when(mailer).send(anyString(), anyString(), eq(training), anyString(), anyList(), anyString(), anyString());
    var failed = request(post("/management/trainings/" + training + "/reminders").header("Authorization", authorization), Map.of("requestId", UUID.randomUUID().toString(), "employeeIds", List.of(employee)));
    assertEquals("FAILED", failed.get(0).path("status").asText());
    assertEquals(List.of("SENT", "FAILED"), jdbc.queryForList("SELECT status FROM training_reminder_delivery WHERE training_id=? ORDER BY id", String.class, training));
  }

  @Test void importedShortAnswerCanBeDrawnInCopiedRandomPaper() throws Exception {
    long bank = request(post("/management/banks").header("Authorization", authorization),
        Map.of("name", "问答题回归", "category", "安全", "published", true)).path("id").asLong();
    String reference = "  Stop, then report.\n记录时间、地点。 ";
    byte[] bytes;
    try (var book = new org.apache.poi.xssf.usermodel.XSSFWorkbook(); var output = new java.io.ByteArrayOutputStream()) {
      var sheet = book.createSheet();
      sheet.createRow(0).createCell(0).setCellValue("题型");
      var row = sheet.createRow(1);
      row.createCell(0).setCellValue("问答题");
      row.createCell(1).setCellValue("如何处理事故？");
      row.createCell(6).setCellValue(reference);
      row.createCell(7).setCellValue("解析包含评分要点");
      book.write(output);
      bytes = output.toByteArray();
    }
    var file = new org.springframework.mock.web.MockMultipartFile("file", "short.xlsx", null, bytes);
    mvc.perform(multipart("/management/questions/import").file(file).param("bankId", Long.toString(bank))
        .header("Authorization", authorization)).andExpect(status().isOk());
    assertEquals(reference, jdbc.queryForObject("SELECT answer_text FROM question_item WHERE bank_id=?", String.class, bank));
    var publicQuestion = request(get("/public/banks/" + bank + "/questions"), Map.of()).path("records").get(0);
    assertEquals("SHORT_ANSWER", publicQuestion.path("questionType").asText());
    assertNull(publicQuestion.path("answerText").textValue());
    assertNull(publicQuestion.path("analysis").textValue());
    assertEquals(0, publicQuestion.path("options").size());
    long paper = request(post("/management/papers").header("Authorization", authorization),
        Map.of("name", "随机问答卷", "mode", "RANDOM", "totalScore", 10, "passScore", 6)).path("id").asLong();
    String paperUrl = "/management/papers/" + paper;
    request(post(paperUrl + "/random-config/banks").header("Authorization", authorization), Map.of("bankId", bank));
    var config = request(get(paperUrl + "/random-config").header("Authorization", authorization), Map.of()).get(0);
    assertEquals(1, config.path("availableShortAnswerCount").asInt());
    var draw = Map.of("bankId", bank, "shortAnswerCount", 1, "shortAnswerScore", 10);
    request(put(paperUrl + "/random-config").header("Authorization", authorization), List.of(draw));
    var published = request(patch(paperUrl + "/status").param("value", "PUBLISHED").header("Authorization", authorization), Map.of());
    assertEquals(1, published.path("questionCount").asInt());
    var copy = request(post(paperUrl + "/copy").header("Authorization", authorization), Map.of("name", "副本"));
    var copied = request(get("/management/papers/" + copy.path("id").asLong() + "/random-config")
        .header("Authorization", authorization), Map.of()).get(0);
    assertEquals(1, copied.path("shortAnswerCount").asInt());
    assertEquals(10, copied.path("shortAnswerScore").asInt());
  }

  @Test void questionTemplateImportsIntoOwnedBankAndRejectsForeignBank() throws Exception {
    long bank = request(post("/management/banks").header("Authorization", authorization), Map.of("name", "导入回归", "category", "安全")).path("id").asLong();
    byte[] template = mvc.perform(get("/management/questions/template").header("Authorization", authorization)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
    assertTrue(template.length > 100);
    var file = new org.springframework.mock.web.MockMultipartFile("file", "template.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", template);
    mvc.perform(multipart("/management/questions/import").file(file).param("bankId", Long.toString(bank)).header("Authorization", authorization)).andExpect(status().isOk());
    assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM question_item WHERE bank_id=?", Integer.class, bank) > 0);
    mvc.perform(multipart("/management/questions/import").file(file).param("bankId", "999999999").header("Authorization", authorization)).andExpect(status().isNotFound());
  }

  @Test void boundButUnsubmittedLearnerCannotBeAssignedToCopiedTraining() throws Exception {
    long exam = createExam();
    long original = createTraining(exam, false);
    var copy = copies.copy(original, owner);
    long copied = ((Number) copy.get("id")).longValue();
    var command = trainingCommand(samePaperExam(exam), false);
    command.put("version", copy.get("version"));
    mvc.perform(put("/management/trainings/" + copied).header("Authorization", authorization)
        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(command))).andExpect(status().isBadRequest());
    assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM training_audience WHERE training_id=?", Integer.class, copied));
  }

  @Test void changingOnlyDeadlineDoesNotRebuildAudienceEvenBeforeLearning() throws Exception {
    long training = createTraining(null, false);
    var saved = trainings.get(training, owner);
    var assigned = jdbc.queryForObject("SELECT assigned_at FROM training_audience WHERE training_id=? AND employee_id=?", Object.class, training, employee);
    jdbc.update("UPDATE organization_employee SET status='INACTIVE' WHERE id=?", employee);
    var command = trainingCommand(null, false);
    command.put("version", saved.get("version"));
    command.put("endAt", LocalDateTime.now(ZoneOffset.UTC).plusDays(9).toString());
    request(put("/management/trainings/" + training).header("Authorization", authorization), command);
    assertEquals(assigned, jdbc.queryForObject("SELECT assigned_at FROM training_audience WHERE training_id=? AND employee_id=?", Object.class, training, employee));
  }

  @Test void originalTrainingIsEligibleOtherTrainingExcludedAndUnusedDeletionReleasesBinding() throws Exception {
    long exam = createExam();
    long first = createTraining(exam, true);
    var own = json.readTree(mvc.perform(get("/management/trainings/audience-eligibility")
        .param("assessmentId", "" + exam).param("trainingId", "" + first).header("Authorization", authorization))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
    assertEquals(0, own.size());
    long nextExam = samePaperExam(exam);
    mvc.perform(get("/management/trainings/audience-eligibility").param("assessmentId", "" + nextExam)
        .param("trainingId", "999999999").header("Authorization", authorization)).andExpect(status().isNotFound());
    var excluded = json.readTree(mvc.perform(get("/management/trainings/audience-eligibility")
        .param("assessmentId", "" + nextExam).header("Authorization", authorization))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
    assertEquals(employee, excluded.get(0).asLong());
    mvc.perform(post("/management/trainings").header("Authorization", authorization)
        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(trainingCommand(nextExam, true))))
        .andExpect(status().isBadRequest());
    // Draft/pre-start deletion now intentionally releases an unused binding (dcd1a12).
    trainings.delete(first, owner);
    var released = json.readTree(mvc.perform(get("/management/trainings/audience-eligibility")
        .param("assessmentId", "" + nextExam).header("Authorization", authorization))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
    assertEquals(0,released.size());
    mvc.perform(post("/management/trainings").header("Authorization", authorization)
        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(trainingCommand(nextExam, true))))
        .andExpect(status().isOk());
  }

  @Test void departmentScopeExcludesBoundLearnerAndAutomaticallyAssignsNewLearnerOnlyOnce() throws Exception {
    long exam = createExam();
    long first = createTraining(exam, false);
    long secondEmployee = insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'新同事',?)", owner, department, "137" + String.format("%08d", SEQUENCE.incrementAndGet()));
    var command = trainingCommand(samePaperExam(exam), false);
    command.put("audience", Map.of("type", "DEPARTMENT", "ids", List.of(department)));
    long second = request(post("/management/trainings").header("Authorization", authorization), command).path("id").asLong();
    assertEquals(List.of(secondEmployee), jdbc.queryForList("SELECT employee_id FROM training_audience WHERE training_id=?", Long.class, second));
    var third = request(post("/management/employees").header("Authorization", authorization),
        Map.of("name", "自动分配同事", "phone", "137" + String.format("%08d", SEQUENCE.incrementAndGet()), "departmentId", department));
    assertEquals(List.of(first), jdbc.queryForList("SELECT training_id FROM training_audience WHERE employee_id=?", Long.class, third.path("id").asLong()));
    var current = trainings.get(first, owner);
    var edit = trainingCommand(exam, false);
    edit.put("version", current.get("version"));
    edit.put("audience", Map.of("type", "USERS", "ids", List.of(employee)));
    var before = jdbc.queryForList("SELECT employee_id FROM training_audience WHERE training_id=? ORDER BY employee_id", Long.class, first);
    mvc.perform(put("/management/trainings/" + first).header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(edit))).andExpect(status().isBadRequest());
    assertEquals(before, jdbc.queryForList("SELECT employee_id FROM training_audience WHERE training_id=? ORDER BY employee_id", Long.class, first));
  }

  @Test void concurrentTrainingSavesCannotBindSameLearnerAndPaperTwice() throws Exception {
    long exam = createExam(), secondExam = samePaperExam(exam);
    var gate = new java.util.concurrent.CountDownLatch(1);
    var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      var futures = new ArrayList<java.util.concurrent.Future<Boolean>>();
      for (long task : List.of(exam, secondExam)) {
        var command = json.convertValue(trainingCommand(task, true), TrainingService.SaveTraining.class);
        futures.add(pool.submit(() -> {
          gate.await();
          try { trainings.save(null, command, owner); return true; }
          catch (BusinessException expected) { return false; }
        }));
      }
      gate.countDown();
      int successes = 0;
      for (var future : futures) if (future.get(15, java.util.concurrent.TimeUnit.SECONDS)) successes++;
      assertEquals(1, successes);
      assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM training_audience WHERE employee_id=?", Integer.class, employee));
      assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM learner_paper_binding WHERE owner_id=? AND employee_id=?", Integer.class, owner, employee));
    } finally { pool.shutdownNow(); }
  }

  @Test void migrationRetainsAllHistoricalSourcesAndFlagsDuplicateBindings() throws Exception {
    try (var connection = java.sql.DriverManager.getConnection(System.getenv("MYBATIS_TEST_URL"), "root", System.getenv("MYBATIS_TEST_PASSWORD"));
         var statement = connection.createStatement()) {
      statement.execute("CREATE TEMPORARY TABLE training(id BIGINT,created_by BIGINT,assessment_id BIGINT)");
      statement.execute("CREATE TEMPORARY TABLE training_audience(training_id BIGINT,employee_id BIGINT,assigned_at DATETIME(3))");
      statement.execute("CREATE TEMPORARY TABLE assessment_task(id BIGINT,paper_id BIGINT,created_by BIGINT)");
      statement.execute("CREATE TEMPORARY TABLE organization_employee(id BIGINT,created_by BIGINT)");
      statement.execute("INSERT INTO training VALUES(1,100,10),(2,100,11),(3,200,20)");
      statement.execute("INSERT INTO assessment_task VALUES(10,50,100),(11,50,100),(20,50,200)");
      statement.execute("INSERT INTO organization_employee VALUES(5,100),(6,100),(7,200),(8,200)");
      statement.execute("INSERT INTO training_audience VALUES(1,5,'2026-01-01'),(2,5,'2026-02-01'),(1,6,'2026-01-01'),(3,7,'2026-01-01'),(3,8,NULL)");
      var resource = new org.springframework.core.io.ClassPathResource("db/migration/V46__learner_paper_binding.sql");
      String sql = resource.getContentAsString(java.nio.charset.StandardCharsets.UTF_8).replace("CREATE TABLE ", "CREATE TEMPORARY TABLE ");
      org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(connection,
          new org.springframework.core.io.ByteArrayResource(sql.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
      try (var result = statement.executeQuery("SELECT legacy_conflict,JSON_LENGTH(training_ids),JSON_CONTAINS(training_ids,'1'),JSON_CONTAINS(training_ids,'2'),DATE_FORMAT(bound_at,'%Y-%m-%d %H:%i:%s') FROM learner_paper_binding WHERE owner_id=100 AND employee_id=5")) {
        assertTrue(result.next()); assertTrue(result.getBoolean(1)); assertEquals(2,result.getInt(2));
        assertTrue(result.getBoolean(3)); assertTrue(result.getBoolean(4));
        assertEquals("2026-01-01 00:00:00", result.getString(5));
      }
      try (var result = statement.executeQuery("SELECT COUNT(*),SUM(legacy_conflict) FROM learner_paper_binding")) {
        assertTrue(result.next()); assertEquals(4,result.getInt(1)); assertEquals(1,result.getInt(2));
      }
    }
  }

  @Test void changingDeadlineAfterLearningPreservesSessionAndAssignments() throws Exception {
    long exam = createExam();
    long course = createTraining(exam, false);
    learning.learning(exam, "测试学员", phone);
    var session = jdbc.queryForObject("SELECT id FROM candidate_learning_session WHERE task_id=?", Long.class, exam);
    var assigned = jdbc.queryForObject("SELECT assigned_at FROM training_audience WHERE training_id=?", Object.class, course);
    var command = trainingCommand(exam, false);
    command.put("version", trainings.get(course, owner).get("version"));
    command.put("endAt", LocalDateTime.now(ZoneOffset.UTC).plusDays(10).toString());
    request(put("/management/trainings/" + course).header("Authorization", authorization), command);
    assertEquals(session, jdbc.queryForObject("SELECT id FROM candidate_learning_session WHERE task_id=?", Long.class, exam));
    assertEquals(assigned, jdbc.queryForObject("SELECT assigned_at FROM training_audience WHERE training_id=?", Object.class, course));
  }

  @Test void automaticAndManualAllocationSerializeWithoutDuplicatingOrDeadlocking() throws Exception {
    long exam = createExam();
    createTraining(exam, false);
    long secondEmployee = insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'第二人',?)", owner, department, "137" + String.format("%08d", SEQUENCE.incrementAndGet()));
    long secondExam = samePaperExam(exam);
    var initial = trainingCommand(secondExam, false);
    initial.put("audience", Map.of("type", "USERS", "ids", List.of(secondEmployee)));
    long second = request(post("/management/trainings").header("Authorization", authorization), initial).path("id").asLong();
    long newcomer = insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'竞争分配',?)", owner, department, "137" + String.format("%08d", SEQUENCE.incrementAndGet()));
    var body = trainingCommand(secondExam, false);
    body.put("version", trainings.get(second, owner).get("version"));
    body.put("audience", Map.of("type", "USERS", "ids", List.of(secondEmployee, newcomer)));
    var command = json.convertValue(body, TrainingService.SaveTraining.class);
    var gate = new java.util.concurrent.CountDownLatch(1);
    var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      var manual = pool.submit(() -> { gate.await(); try { trainings.save(second, command, owner); } catch (BusinessException conflict) { assertTrue(conflict.getMessage().contains("试卷")); } return true; });
      var automatic = pool.submit(() -> { gate.await(); automaticAssignments.assignEmployee(newcomer, owner); return true; });
      gate.countDown();
      assertTrue(manual.get(15, java.util.concurrent.TimeUnit.SECONDS));
      assertTrue(automatic.get(15, java.util.concurrent.TimeUnit.SECONDS));
      assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM training_audience WHERE employee_id=?", Integer.class, newcomer));
    } finally { pool.shutdownNow(); }
  }

  private long samePaperExam(long exam) {
    long paper = jdbc.queryForObject("SELECT paper_id FROM assessment_task WHERE id=?", Long.class, exam);
    return insert("INSERT INTO assessment_task(name,paper_id,start_at,end_at,status,created_by) VALUES('同卷新考试',?,DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 1 DAY),DATE_ADD(CURRENT_TIMESTAMP(3),INTERVAL 7 DAY),'STARTED',?)", paper, owner);
  }

  private String learnerToken(long training) throws Exception {
    var identity = request(post("/learner/session"), Map.of("type", "TRAINING", "id", training, "name", "测试学员", "phone", phone));
    return "Bearer " + identity.path("token").path("accessToken").asText();
  }

  @Test void anExamCannotBeAttachedToAnotherTrainingEvenWhenLegacyUnmanaged() throws Exception {
    long exam = createExam();
    long first = createTraining(exam, false);
    var body = trainingCommand(exam, true);
    mvc.perform(post("/management/trainings").header("Authorization", authorization)
        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
        .andExpect(status().isBadRequest());
    long second = createTraining(null, true);
    body.put("version", trainings.get(second, owner).get("version"));
    mvc.perform(put("/management/trainings/" + second).header("Authorization", authorization)
        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
        .andExpect(status().isBadRequest());
    assertEquals(exam, ((Number)trainings.get(first, owner).get("assessmentId")).longValue());
    assertNull(trainings.get(second, owner).get("assessmentId"));
  }

  @Test void databaseRejectsSharedExamButAllowsIndependentExamsUsingSamePaper() throws Exception {
    long exam = createExam();
    long first = createTraining(exam, false);
    long secondExam = samePaperExam(exam);
    jdbc.update("UPDATE assessment_task SET training_managed=TRUE WHERE id IN (?,?)", exam, secondExam);
    long second = createTraining(secondExam, true);
    assertThrows(org.springframework.dao.DuplicateKeyException.class,
        () -> jdbc.update("UPDATE training SET assessment_id=? WHERE id=?", exam, second));
    assertDoesNotThrow(() -> learning.learning(exam, "测试学员", phone));
    jdbc.update("UPDATE training SET end_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 1 DAY) WHERE id=?", second);
    assertDoesNotThrow(() -> learning.learning(exam, "测试学员", phone));
    assertEquals(exam, ((Number)trainings.get(first, owner).get("assessmentId")).longValue());
  }

  @Test void reviewVideosUseConfiguredOrderAndDoNotExposeStoragePaths() throws Exception {
    long training = createTraining(null, false);
    insert("INSERT INTO training_video(training_id,title,storage_path,content_type,sort_order) VALUES(?,'later','private1','video/mp4',2)", training);
    insert("INSERT INTO training_video(training_id,title,storage_path,content_type,sort_order) VALUES(?,'first','private2','video/mp4',1)", training);
    var result = json.readTree(mvc.perform(get("/learner/trainings/" + training + "/review")
        .header("Authorization", learnerToken(training))).andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString()).path("data");
    assertEquals("first", result.path("videos").get(0).path("title").asText());
    assertEquals("later", result.path("videos").get(1).path("title").asText());
    assertFalse(result.toString().contains("private"));
  }

  @Test void copyFormOnlyCreatesOnValidFinalSubmission() throws Exception {
    long source = createTraining(null, false);
    material(source);
    when(files.copyMaterial(anyMap())).thenReturn("eds:training-materials/form-copy.pdf");
    long before = jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner);
    mvc.perform(get("/management/trainings/" + source).header("Authorization", authorization)).andExpect(status().isOk());
    assertEquals(before, jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner));
    var command = trainingCommand(null, true);
    command.put("name", "表单修改后的副本");
    command.put("audience", Map.of("type", "USERS", "ids", List.of(employee)));
    var saved = request(post("/management/trainings/" + source + "/copy").header("Authorization", authorization), Map.of("sourceVersion", trainings.get(source, owner).get("version"), "training", command));
    assertEquals("表单修改后的副本", saved.path("name").asText());
    assertEquals(before + 1, jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner));
    assertEquals(List.of(employee), jdbc.queryForList("SELECT employee_id FROM training_audience WHERE training_id=?", Long.class, saved.path("id").asLong()));
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM training_material WHERE training_id=?", Integer.class, saved.path("id").asLong()));
    assertNotEquals("表单修改后的副本", trainings.get(source, owner).get("name"));
    command.put("name", "");
    mvc.perform(post("/management/trainings/" + source + "/copy").header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("sourceVersion", trainings.get(source, owner).get("version"), "training", command)))).andExpect(status().isBadRequest());
    assertEquals(before + 1, jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner));
  }

  @Test void copyDraftEditsMaterialsBeforeCreatingAndKeepsSourceUnchanged() throws Exception {
    long source = createTraining(null, false);
    long first = material(source), removed = material(source), last = material(source);
    when(files.copyMaterial(anyMap())).thenAnswer(call -> "eds:copy/" + ((Map<?, ?>) call.getArgument(0)).get("id"));
    when(storage.uploadMaterial(any(), anyString(), anyString(), anyString())).thenReturn("eds:copy/new.png");
    var imageBytes = new java.io.ByteArrayOutputStream();
    javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", imageBytes);
    var upload = new org.springframework.mock.web.MockMultipartFile("files", "new.png", "image/png", imageBytes.toByteArray());
    var times = List.of(Map.of("pageNumber", 1, "requiredSeconds", 45), Map.of("pageNumber", 2, "requiredSeconds", 90));
    var items = List.of(Map.of("kind", "materials", "sourceId", last, "pages", times),
      Map.of("kind", "materials", "uploadIndex", 0, "pages", List.of(Map.of("pageNumber", 1, "requiredSeconds", 30))),
      Map.of("kind", "materials", "sourceId", first, "pages", times));
    var copy = Map.of("sourceVersion", trainings.get(source, owner).get("version"), "training", trainingCommand(null, false));
    var draft = new org.springframework.mock.web.MockMultipartFile("draft", "draft.json", "application/json", json.writeValueAsBytes(Map.of("copy", copy, "items", items)));
    long before = jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner);
    var response = mvc.perform(multipart("/management/trainings/" + source + "/copy-with-materials").file(draft).file(upload).header("Authorization", authorization)).andExpect(status().isOk()).andReturn();
    long created = json.readTree(response.getResponse().getContentAsString()).path("data").path("id").asLong();
    assertTrue(created > 0);
    assertEquals(before + 1, jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner));
    assertEquals(List.of("eds:copy/" + last, "eds:copy/new.png", "eds:copy/" + first), jdbc.queryForList("SELECT storage_key FROM training_material WHERE training_id=? ORDER BY sort_order,id", String.class, created));
    assertEquals(List.of(45,90,30,45,90), jdbc.queryForList("SELECT p.required_seconds FROM training_material m JOIN training_material_page p ON p.material_id=m.id WHERE m.training_id=? ORDER BY m.sort_order,p.page_number", Integer.class, created));
    assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM training_material WHERE training_id=?", Integer.class, source));
    assertEquals(List.of(5,5), jdbc.queryForList("SELECT required_seconds FROM training_material_page WHERE material_id=? ORDER BY page_number", Integer.class, removed));
    assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM candidate_learning_session WHERE training_id=?", Integer.class, created));
  }

  @Test void copyDraftMixesExistingAndUploadedVideosInSelectedOrder() throws Exception {
    long source = createTraining(null, false);
    trainings.addVideo(source, owner, "original.mp4", "old.mp4", "video/mp4");
    long video = jdbc.queryForObject("SELECT id FROM training_video WHERE training_id=?", Long.class, source);
    when(storage.uploadMaterial(any(), anyString(), anyString(), anyString())).thenReturn("eds:training-videos/22222222-2222-2222-2222-222222222222.mp4");
    var upload = new org.springframework.mock.web.MockMultipartFile("files", "new.mp4", "video/mp4", new byte[]{0,0,0,12,'f','t','y','p',0,0,0,0});
    var request = new TrainingCopyService.CopyRequest(((Number) trainings.get(source, owner).get("version")).intValue(), json.convertValue(trainingCommand(null, false), TrainingService.SaveTraining.class));
    var result = copies.copyDraft(source, owner, request, List.of(
      new TrainingCopyService.MaterialSelection("videos", null, 0, null),
      new TrainingCopyService.MaterialSelection("videos", video, null, null)), List.of(upload), authorization);
    assertEquals(List.of("new.mp4", "original.mp4"), jdbc.queryForList("SELECT title FROM training_video WHERE training_id=? ORDER BY sort_order,id", String.class, result.get("id")));
    assertEquals("old.mp4", jdbc.queryForObject("SELECT storage_path FROM training_video WHERE training_id=? AND title='original.mp4'", String.class, result.get("id")));
    assertEquals(List.of("old.mp4"), jdbc.queryForList("SELECT storage_path FROM training_video WHERE training_id=?", String.class, source));
  }

  @Test void copyDraftRejectsForeignMaterialAndRollsBackEarlierCopies() throws Exception {
    long source = createTraining(null, false), other = createTraining(null, false);
    long ownMaterial = material(source), foreign = material(other);
    when(files.copyMaterial(anyMap())).thenReturn("eds:copy/rollback.pdf");
    var times = List.of(new TrainingMaterialService.PageTime(1,45), new TrainingMaterialService.PageTime(2,90));
    var request = new TrainingCopyService.CopyRequest(((Number) trainings.get(source, owner).get("version")).intValue(), json.convertValue(trainingCommand(null, false), TrainingService.SaveTraining.class));
    long before = jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner);
    assertThrows(BusinessException.class, () -> copies.copyDraft(source, owner, request, List.of(
      new TrainingCopyService.MaterialSelection("materials", ownMaterial, null, times),
      new TrainingCopyService.MaterialSelection("materials", foreign, null, times)), List.of(), authorization));
    assertEquals(before, jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner));
    verify(storage).delete("eds:copy/rollback.pdf");
    var empty = copies.copyDraft(source, owner, request, List.of(), List.of(), authorization);
    assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM training_material WHERE training_id=?", Integer.class, empty.get("id")));
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM training_material WHERE training_id=?", Integer.class, source));
  }

  @Test void copyFormStorageFailureRollsBackTrainingRosterAndBinding() throws Exception {
    long source = createTraining(null, false);
    material(source); material(source);
    long exam = createExam();
    long before = jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner);
    var command = json.convertValue(trainingCommand(exam, true), TrainingService.SaveTraining.class);
    var request = new TrainingCopyService.CopyRequest(((Number)trainings.get(source, owner).get("version")).intValue(), command);
    when(files.copyMaterial(anyMap())).thenReturn("eds:training-materials/form-rollback.pdf").thenThrow(new IllegalStateException("copy failed"));
    assertThrows(IllegalStateException.class, () -> copies.copyAndSave(source, owner, request));
    assertEquals(before, jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner));
    assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM learner_paper_binding WHERE owner_id=?", Integer.class, owner));
    verify(storage).delete("eds:training-materials/form-rollback.pdf");
    assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM training_material WHERE training_id=?", Integer.class, source));
  }

  @Test void copyFormRejectsMissingConfigurationStaleSourceAndOtherOwner() throws Exception {
    long source = createTraining(null, false);
    long before = jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner);
    mvc.perform(post("/management/trainings/" + source + "/copy").header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
    mvc.perform(post("/management/trainings/" + source + "/copy").header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("sourceVersion", -1, "training", trainingCommand(null, true))))).andExpect(status().isBadRequest());
    var request = new TrainingCopyService.CopyRequest(((Number)trainings.get(source, owner).get("version")).intValue(), json.convertValue(trainingCommand(null, true), TrainingService.SaveTraining.class));
    assertThrows(BusinessException.class, () -> copies.copyAndSave(source, owner + 100000, request));
    assertEquals(before, jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner));
    verifyNoInteractions(files);
  }

  @Test void trainingExamIsSavedAtomicallyAndReusesPaperAcrossTrainings() throws Exception {
    long original = createExam();
    long paper = jdbc.queryForObject("SELECT paper_id FROM assessment_task WHERE id=?", Long.class, original);
    jdbc.update("UPDATE test_paper SET status='PUBLISHED' WHERE id=?", paper);
    var body = trainingCommand(null, false);
    body.put("exam", examSettings(paper));
    var first = request(post("/management/trainings").header("Authorization", authorization), body);
    assertTrue(first.path("assessmentId").asLong() > 0, "Final save must create a training-specific exam");
    assertEquals(paper, first.path("exam").path("paperId").asLong());
    var second = request(post("/management/trainings").header("Authorization", authorization), body);
    assertNotEquals(first.path("assessmentId").asLong(), second.path("assessmentId").asLong());
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM test_paper WHERE id=?", Integer.class, paper));
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM training_audience WHERE training_id=? AND employee_id=?", Integer.class, second.path("id").asLong(), employee));
    long tasks = jdbc.queryForObject("SELECT COUNT(*) FROM assessment_task WHERE created_by=?", Long.class, owner);
    body.put("audience", Map.of("type", "USERS", "ids", List.of()));
    mvc.perform(post("/management/trainings").header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
        .andExpect(status().isBadRequest());
    assertEquals(tasks, jdbc.queryForObject("SELECT COUNT(*) FROM assessment_task WHERE created_by=?", Long.class, owner));
    body.put("audience", Map.of("type", "ALL", "ids", List.of()));
    body.put("version", first.path("version").asInt());
    var updated = request(put("/management/trainings/" + first.path("id").asLong()).header("Authorization", authorization), body);
    assertEquals(first.path("assessmentId").asLong(), updated.path("assessmentId").asLong());
    assertEquals(tasks, jdbc.queryForObject("SELECT COUNT(*) FROM assessment_task WHERE created_by=?", Long.class, owner));
  }

  @Test void trainingExamRejectsInvalidSettingsForeignPapersAndStaleUpdates() throws Exception {
    long original = createExam();
    long paper = jdbc.queryForObject("SELECT paper_id FROM assessment_task WHERE id=?", Long.class, original);
    jdbc.update("UPDATE test_paper SET status='PUBLISHED' WHERE id=?", paper);
    var body = trainingCommand(null, false);
    var settings = new HashMap<>(examSettings(paper));
    settings.put("durationMinutes", 0); body.put("exam", settings);
    mvc.perform(post("/management/trainings").header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))).andExpect(status().isBadRequest());
    settings.put("durationMinutes", 30); settings.put("paperId", 999999999L);
    mvc.perform(post("/management/trainings").header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))).andExpect(status().isNotFound());
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM assessment_task WHERE created_by=?", Integer.class, owner));
    settings.put("paperId", paper);
    var saved = request(post("/management/trainings").header("Authorization", authorization), body);
    body.put("version", 0); settings.put("durationMinutes", 45);
    mvc.perform(put("/management/trainings/" + saved.path("id").asLong()).header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))).andExpect(status().isBadRequest());
    assertEquals(30, jdbc.queryForObject("SELECT duration_minutes FROM assessment_task WHERE id=?", Integer.class, saved.path("assessmentId").asLong()));
    var steal = trainingCommand(saved.path("assessmentId").asLong(), false);
    mvc.perform(post("/management/trainings").header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(steal))).andExpect(status().isBadRequest());
  }

  @Test void copyingTrainingCreatesItsOwnExamOnlyOnFinalSaveAndRollsBackOnFileFailure() throws Exception {
    long original = createExam();
    long paper = jdbc.queryForObject("SELECT paper_id FROM assessment_task WHERE id=?", Long.class, original);
    jdbc.update("UPDATE test_paper SET status='PUBLISHED' WHERE id=?", paper);
    var body = trainingCommand(null, false); body.put("exam", examSettings(paper));
    var source = request(post("/management/trainings").header("Authorization", authorization), body);
    long sourceId = source.path("id").asLong();
    var copied = request(post("/management/trainings/" + sourceId + "/copy").header("Authorization", authorization), Map.of("sourceVersion", source.path("version").asInt(), "training", body));
    assertNotEquals(source.path("assessmentId").asLong(), copied.path("assessmentId").asLong());
    assertEquals(paper, copied.path("exam").path("paperId").asLong());
    material(sourceId);
    when(files.copyMaterial(anyMap())).thenThrow(new IllegalStateException("test storage failure"));
    long count = jdbc.queryForObject("SELECT COUNT(*) FROM assessment_task WHERE created_by=?", Long.class, owner);
    mvc.perform(post("/management/trainings/" + sourceId + "/copy").header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON)
        .content(json.writeValueAsString(Map.of("sourceVersion", source.path("version").asInt(), "training", body)))).andExpect(status().is5xxServerError());
    assertEquals(count, jdbc.queryForObject("SELECT COUNT(*) FROM assessment_task WHERE created_by=?", Long.class, owner));
  }

  @Test void trainingExamLocksRulesAfterParticipationAndRetiresUnlinkedTasks() throws Exception {
    long original = createExam();
    long paper = jdbc.queryForObject("SELECT paper_id FROM assessment_task WHERE id=?", Long.class, original);
    jdbc.update("UPDATE test_paper SET status='PUBLISHED' WHERE id=?", paper);
    var body = trainingCommand(null, false); body.put("exam", examSettings(paper));
    var saved = request(post("/management/trainings").header("Authorization", authorization), body);
    long training = saved.path("id").asLong(), exam = saved.path("assessmentId").asLong();
    long participant = insert("INSERT INTO assessment_participant(task_id,candidate_name,phone,employee_id) VALUES(?,'测试学员',?,?)", exam, phone, employee);
    body.put("version", saved.path("version").asInt());
    var beforeExam = json.convertValue(saved.path("exam"), new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>() {});
    beforeExam.put("durationMinutes", 45); body.put("exam", beforeExam);
    saved = request(put("/management/trainings/" + training).header("Authorization", authorization), body);
    assertEquals(45, saved.path("exam").path("durationMinutes").asInt());
    insert("INSERT INTO assessment_attempt(task_id,participant_id,attempt_no,status,started_at) VALUES(?,?,1,'IN_PROGRESS',CURRENT_TIMESTAMP(3))", exam, participant);
    body.put("version", saved.path("version").asInt());
    var settings = json.convertValue(saved.path("exam"), new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>() {});
    settings.put("durationMinutes", 60); body.put("exam", settings);
    mvc.perform(put("/management/trainings/" + training).header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))).andExpect(status().isBadRequest());
    settings.put("durationMinutes", 45); body.put("endAt", LocalDateTime.now().plusDays(4).toString());
    request(put("/management/trainings/" + training).header("Authorization", authorization), body);
    var anotherBody = trainingCommand(null, false); anotherBody.put("exam", examSettings(paper));
    var another = request(post("/management/trainings").header("Authorization", authorization), anotherBody);
    anotherBody.put("version", another.path("version").asInt()); anotherBody.put("exam", Map.of("enabled", false));
    var unlinked = request(put("/management/trainings/" + another.path("id").asLong()).header("Authorization", authorization), anotherBody);
    assertTrue(unlinked.path("assessmentId").isNull());
    assertEquals("DISABLED", jdbc.queryForObject("SELECT status FROM assessment_task WHERE id=?", String.class, another.path("assessmentId").asLong()));
  }

  @Test void questionKeywordSearchSupportsBankFilteringAndEmptyResults() throws Exception {
    long bank = insert("INSERT INTO question_bank(name,category,created_by,created_at,updated_at) VALUES('搜索回归','安全',?,CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))", owner);
    insert("INSERT INTO question_item(bank_id,question_type,stem,answer_text,score,created_by) VALUES(?,'SINGLE','选择 A','A',100,?)", bank, owner);
    var query = new com.aiquestion.common.PageQuery();
    query.setKeyword("选择");
    assertEquals(1, questionItems.count(bank, query));
    assertEquals(1, questionItems.findPage(bank, query).size());
    query.setPageNo(2);
    assertTrue(questionItems.findPage(bank, query).isEmpty());
    query.setKeyword("不存在的题目");
    assertEquals(0, questionItems.count(bank, query));
    assertTrue(questionItems.findPage(bank, query).isEmpty());
  }

  @Test void endingTrainingExamOnlyStopsItsOwnTask() throws Exception {
    long original = createExam();
    long paper = jdbc.queryForObject("SELECT paper_id FROM assessment_task WHERE id=?", Long.class, original);
    jdbc.update("UPDATE test_paper SET status='PUBLISHED' WHERE id=?", paper);
    var body = trainingCommand(null, false); body.put("exam", examSettings(paper));
    var first = request(post("/management/trainings").header("Authorization", authorization), body);
    var second = request(post("/management/trainings").header("Authorization", authorization), body);
    long firstTask = first.path("assessmentId").asLong();
    long participant = insert("INSERT INTO assessment_participant(task_id,candidate_name,phone,employee_id) VALUES(?,'测试学员',?,?)", firstTask, phone, employee);
    long activeAttempt = insert("INSERT INTO assessment_attempt(task_id,participant_id,attempt_no,status,started_at) VALUES(?,?,1,'IN_PROGRESS',CURRENT_TIMESTAMP(3))", firstTask, participant);
    var ended = request(post("/management/trainings/" + first.path("id").asLong() + "/end").header("Authorization", authorization), Map.of());
    assertTrue(jdbc.queryForObject("SELECT end_at <= CURRENT_TIMESTAMP(3) FROM training WHERE id=?", Boolean.class, first.path("id").asLong()));
    assertEquals(jdbc.queryForObject("SELECT end_at FROM training WHERE id=?", java.sql.Timestamp.class, first.path("id").asLong()),
        jdbc.queryForObject("SELECT end_at FROM assessment_task WHERE id=?", java.sql.Timestamp.class, firstTask));
    body.put("version", ended.path("version").asInt());
    body.put("startAt", ended.path("startAt").asText());
    body.put("endAt", ended.path("endAt").asText());
    request(put("/management/trainings/" + first.path("id").asLong()).header("Authorization", authorization), body);
    // Historical force-ended trainings may still have the original future exam deadline.
    jdbc.update("UPDATE assessment_task SET end_at=DATE_ADD(end_at,INTERVAL 1 DAY) WHERE id=?", firstTask);
    body.put("version", jdbc.queryForObject("SELECT version FROM training WHERE id=?", Integer.class, first.path("id").asLong()));
    request(put("/management/trainings/" + first.path("id").asLong()).header("Authorization", authorization), body);
    assertEquals("DISABLED", jdbc.queryForObject("SELECT status FROM assessment_task WHERE id=?", String.class, firstTask));
    assertEquals(jdbc.queryForObject("SELECT end_at FROM training WHERE id=?", java.sql.Timestamp.class, first.path("id").asLong()),
        jdbc.queryForObject("SELECT end_at FROM assessment_task WHERE id=?", java.sql.Timestamp.class, firstTask));
    long pure = createTraining(null, false);
    request(post("/management/trainings/" + pure + "/end").header("Authorization", authorization), Map.of());
    assertTrue(jdbc.queryForObject("SELECT end_at <= CURRENT_TIMESTAMP(3) FROM training WHERE id=?", Boolean.class, pure));
    assertEquals("SUBMITTED", jdbc.queryForObject("SELECT status FROM assessment_attempt WHERE id=?", String.class, activeAttempt));
    assertNotNull(jdbc.queryForObject("SELECT submitted_at FROM assessment_attempt WHERE id=?", java.sql.Timestamp.class, activeAttempt));
    assertEquals("DISABLED", jdbc.queryForObject("SELECT status FROM assessment_task WHERE id=?", String.class, first.path("assessmentId").asLong()));
    assertNotEquals("DISABLED", jdbc.queryForObject("SELECT status FROM assessment_task WHERE id=?", String.class, second.path("assessmentId").asLong()));
    var list = json.readTree(mvc.perform(get("/management/trainings").header("Authorization", authorization)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
    assertTrue(java.util.stream.StreamSupport.stream(list.spliterator(), false).anyMatch(t -> t.path("id").asLong()==first.path("id").asLong() && "DISABLED".equals(t.path("examStatus").asText())));

  }

  @Test void unpublishedPaperCannotBeUsedForNewTrainingExam() throws Exception {
    long original = createExam();
    long paper = jdbc.queryForObject("SELECT paper_id FROM assessment_task WHERE id=?", Long.class, original);
    var body = trainingCommand(null, false); body.put("exam", examSettings(paper));
    mvc.perform(post("/management/trainings").header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))).andExpect(status().isBadRequest());
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM assessment_task WHERE created_by=?", Integer.class, owner));
  }

  @Test void cleanupRechecksTheLockedRowAfterSelectingAnExpiredTicket() throws Exception {
    String id = UUID.randomUUID().toString();
    String key = "eds:training-videos/" + id + ".mp4";
    preparedRepo.reserve(new PreparedVideoRepository.Ticket(id, owner, "intro.mp4", 12, key, "READY", 1));
    var tx = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
    var selected = new CountDownLatch(1);
    var observedRepo = mock(PreparedVideoRepository.class, org.mockito.AdditionalAnswers.delegatesTo(preparedRepo));
    doAnswer(i -> {
      var candidates = preparedRepo.expired(i.getArgument(0));
      assertTrue(candidates.contains(id));
      selected.countDown();
      return candidates;
    }).when(observedRepo).expired(anyLong());
    var videoFiles = mock(TrainingVideoStorage.class);
    var cleaner = new PreparedTrainingVideos(mock(TrainingVideoUploads.class), observedRepo, videoFiles, tx);
    var executor = Executors.newSingleThreadExecutor();
    try {
      var cleanup = tx.execute(status -> {
        preparedRepo.lock(id);
        preparedRepo.advance(id, "READY", System.currentTimeMillis() + 60000);
        var task = executor.submit(cleaner::expire);
        assertDoesNotThrow(() -> assertTrue(selected.await(5, TimeUnit.SECONDS)));
        return task;
      });
      cleanup.get(5, TimeUnit.SECONDS);
      verify(videoFiles, never()).delete(key);
      assertEquals("READY", preparedRepo.find(id).phase());
    } finally {
      executor.shutdownNow();
    }
  }

  @Test void overlappingDirectCompletionsMergeOnlyOnceAndVerifyOutsideTransaction() throws Exception {
    var tx = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
    var first = new DirectTrainingVideoUploads(preparedRepo, storage, tx, true);
    var second = new DirectTrainingVideoUploads(preparedRepo, storage, tx, true);
    String key = "training-videos/" + UUID.randomUUID() + ".mp4";
    String ref = "eds:" + key;
    var provider = mock(com.aiquestion.storage.VideoMultipartStorage.class);
    when(storage.reserveVideo("video/mp4")).thenReturn(ref);
    when(storage.videoMultipart(ref)).thenReturn(provider);
    when(provider.beginVideo(key, "video/mp4")).thenReturn("upload");
    String id = first.create(owner, "intro.mp4", 12).id();
    var parts = List.of(new com.aiquestion.storage.VideoMultipartStorage.Part(1, 12, "etag"));
    when(provider.videoParts(key, "upload")).thenReturn(parts);
    when(provider.videoLength(key)).thenAnswer(i -> {
      assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
      return 12L;
    });
    when(provider.videoHeader(key)).thenReturn(new byte[]{0,0,0,12,'f','t','y','p',0,0,0,0});
    var merging = new CountDownLatch(1);
    var secondStarted = new CountDownLatch(1);
    doAnswer(i -> {
      merging.countDown();
      assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
      return null;
    }).when(provider).finishVideo(key, "upload", parts);
    var executor = Executors.newFixedThreadPool(2);
    try {
      var one = executor.submit(() -> first.complete(owner, id));
      assertTrue(merging.await(5, TimeUnit.SECONDS));
      var two = executor.submit(() -> {
        secondStarted.countDown();
        second.complete(owner, id);
      });
      one.get(5, TimeUnit.SECONDS);
      two.get(5, TimeUnit.SECONDS);
      verify(provider).finishVideo(key, "upload", parts);
      assertEquals("READY", preparedRepo.find(id).phase());
    } finally {
      executor.shutdownNow();
    }
  }

  @Test void preparedVideoSurvivesRollbackAndRestartAndIsConsumedOnlyOnce() throws Exception {
    String id = UUID.randomUUID().toString();
    String key = "eds:training-videos/" + UUID.randomUUID() + ".mp4";
    preparedRepo.reserve(new PreparedVideoRepository.Ticket(id, owner, "intro.mp4", 12, key, "READY", System.currentTimeMillis() + 60000));
    String upload = "/management/video-uploads/" + id;
    assertThrows(BusinessException.class, () -> preparedVideos.prepare(owner + 1, id));
    mvc.perform(post(upload + "/prepare").header("Authorization", authorization)).andExpect(status().isOk());
    var progress = mvc.perform(get(upload + "/progress").header("Authorization", authorization)).andExpect(status().isOk()).andReturn();
    assertEquals(12, json.readTree(progress.getResponse().getContentAsString()).path("data").path("storedBytes").asInt());
    var command = new org.springframework.mock.web.MockMultipartFile("training", "training.json", "application/json",
            json.writeValueAsBytes(trainingCommand(null, false)));
    var descriptor = new org.springframework.mock.web.MockMultipartFile("videos", "ticket", TrainingVideoUploads.DESCRIPTOR,
            id.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    var invalid = new org.springframework.mock.web.MockMultipartFile("materials", "bad.exe", "application/octet-stream", new byte[]{1});
    mvc.perform(multipart("/management/trainings/with-materials").file(command).file(descriptor).file(invalid)
            .header("Authorization", authorization)).andExpect(status().isBadRequest());
    assertEquals("READY", preparedRepo.find(id).phase());
    mvc.perform(multipart("/management/trainings/with-materials").file(command).file(descriptor)
            .header("Authorization", authorization)).andExpect(status().isOk());
    assertNull(preparedRepo.find(id));
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM training_video WHERE storage_path=?", Integer.class, key));
    mvc.perform(multipart("/management/trainings/with-materials").file(command).file(descriptor)
            .header("Authorization", authorization)).andExpect(status().isNotFound());
    verify(storage, never()).uploadMaterial(any(), any(), any(), any());
    verify(storage, never()).delete(key);
    String orphan = "eds:training-videos/" + UUID.randomUUID() + ".mp4";
    preparedRepo.reserve(new PreparedVideoRepository.Ticket(id, owner, "orphan.mp4", 12, orphan, "NEW", 1));
    preparedVideos.expire();
    verify(storage).delete(orphan);
    verify(storage, never()).delete(key);
    assertNull(preparedRepo.find(id));
  }

  @Test void createTrainingWithFilesIsAtomic() throws Exception {
    when(storage.uploadMaterial(any(), anyString(), anyString(), anyString())).thenReturn("eds:training-videos/11111111-1111-1111-1111-111111111111.mp4");
    var command = new org.springframework.mock.web.MockMultipartFile("training", "training.json", "application/json", json.writeValueAsBytes(trainingCommand(null, false)));
    var video = new org.springframework.mock.web.MockMultipartFile("videos", "intro.mp4", "video/mp4", new byte[]{0,0,0,12,'f','t','y','p',0,0,0,0});
    var imageBytes = new java.io.ByteArrayOutputStream();
    javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", imageBytes);
    var image = new org.springframework.mock.web.MockMultipartFile("materials", "guide.png", "image/png", imageBytes.toByteArray());
    var response = mvc.perform(multipart("/management/trainings/with-materials").file(command).file(video).file(image).header("Authorization", authorization)).andExpect(status().isOk()).andReturn();
    long id = json.readTree(response.getResponse().getContentAsString()).path("data").path("id").asLong();
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM training_video WHERE training_id=?", Integer.class, id));
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM training_material WHERE training_id=?", Integer.class, id));
    long before = jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner);
    var invalid = new org.springframework.mock.web.MockMultipartFile("materials", "bad.pdf", "application/pdf", new byte[]{1,2,3});
    mvc.perform(multipart("/management/trainings/with-materials").file(command).file(video).file(invalid).header("Authorization", authorization)).andExpect(result -> assertTrue(result.getResponse().getStatus() >= 400));
    assertEquals(before, jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner));
    verify(storage).delete("eds:training-videos/11111111-1111-1111-1111-111111111111.mp4");
  }

  @Test void draftPdfInspectionAndPageTimingsPersistOnCreate() throws Exception {
    var bytes = new java.io.ByteArrayOutputStream();
    try (var pdf = new org.apache.pdfbox.pdmodel.PDDocument()) {
      pdf.addPage(new org.apache.pdfbox.pdmodel.PDPage()); pdf.addPage(new org.apache.pdfbox.pdmodel.PDPage()); pdf.save(bytes);
    }
    var inspection = new org.springframework.mock.web.MockMultipartFile("file", "guide.pdf", "application/pdf", bytes.toByteArray());
    var checked = mvc.perform(multipart("/management/trainings/materials/inspect").file(inspection).header("Authorization", authorization)).andExpect(status().isOk()).andReturn();
    assertEquals(2, json.readTree(checked.getResponse().getContentAsString()).path("data").path("pageCount").asInt());
    verifyNoInteractions(storage);
    when(storage.uploadMaterial(any(), anyString(), anyString(), anyString())).thenReturn("eds:training-materials/test.pdf");
    var file = new org.springframework.mock.web.MockMultipartFile("materials", "guide.pdf", "application/pdf", bytes.toByteArray());
    var command = new org.springframework.mock.web.MockMultipartFile("training", "training.json", "application/json", json.writeValueAsBytes(trainingCommand(null, false)));
    var timings = new org.springframework.mock.web.MockMultipartFile("materialTimings", "times.json", "application/json", "[[{\"pageNumber\":1,\"requiredSeconds\":45},{\"pageNumber\":2,\"requiredSeconds\":90}]]".getBytes());
    var result = mvc.perform(multipart("/management/trainings/with-materials").file(command).file(file).file(timings).header("Authorization", authorization)).andExpect(status().isOk()).andReturn();
    long id = json.readTree(result.getResponse().getContentAsString()).path("data").path("id").asLong();
    assertEquals(List.of(45,90), jdbc.queryForList("SELECT p.required_seconds FROM training_material_page p JOIN training_material m ON m.id=p.material_id WHERE m.training_id=? ORDER BY p.page_number", Integer.class, id));
    long before = jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner);
    var invalid = new org.springframework.mock.web.MockMultipartFile("materialTimings", "times.json", "application/json", "[[{\"pageNumber\":1,\"requiredSeconds\":0}]]".getBytes());
    mvc.perform(multipart("/management/trainings/with-materials").file(command).file(file).file(invalid).header("Authorization", authorization)).andExpect(status().isBadRequest());
    assertEquals(before, jdbc.queryForObject("SELECT COUNT(*) FROM training WHERE created_by=?", Long.class, owner));
  }

  @Test void trainingStatisticsSumOnlyOwnMaterialsAndDoNotDuplicateReentry() throws Exception {
    long first = createTraining(null, false), second = createTraining(null, false);
    long material = material(first), otherMaterial = material(second);
    long video = insert("INSERT INTO training_video(training_id,title,storage_path,content_type) VALUES(?,'统计视频','stats.mp4','video/mp4')", first);
    var entry = learning.learning(-first, "测试学员", phone);
    learning.learning(-first, "测试学员", phone);
    long session = jdbc.queryForObject("SELECT id FROM candidate_learning_session WHERE token=?", Long.class, entry.get("token"));
    jdbc.update("UPDATE candidate_video_progress SET studied_seconds=45,completed=TRUE WHERE session_id=? AND video_id=?", session, video);
    jdbc.update("INSERT INTO candidate_material_progress(session_id,material_id,page_number,studied_seconds,completed) VALUES(?,?,1,60,TRUE),(?,?,2,120,FALSE)", session, material, session, material);
    var otherEntry = learning.learning(-second, "测试学员", phone);
    long otherSession = jdbc.queryForObject("SELECT id FROM candidate_learning_session WHERE token=?", Long.class, otherEntry.get("token"));
    jdbc.update("INSERT INTO candidate_material_progress(session_id,material_id,page_number,studied_seconds,completed) VALUES(?,?,1,999,TRUE)", otherSession, otherMaterial);
    var rows = trainingLogs.list(first, owner);
    assertEquals(1, rows.size());
    assertEquals(225.0, ((Number) rows.get(0).get("studiedSeconds")).doubleValue(), 0.001);
    assertEquals(false, rows.get(0).get("completed"));
    assertFalse(trainingLogs.completedParticipants(first, owner).contains(employee));
    jdbc.update("UPDATE candidate_material_progress SET completed=TRUE WHERE session_id=?", session);
    assertEquals(true, trainingLogs.list(first, owner).get(0).get("completed"));
    assertTrue(trainingLogs.completedParticipants(first, owner).contains(employee));
    jdbc.update("UPDATE candidate_video_progress SET studied_seconds=NULL WHERE session_id=?", session);
    assertEquals(180.0, ((Number) trainingLogs.list(first, owner).get(0).get("studiedSeconds")).doubleValue(), 0.001);
    long empty = createTraining(null, false);
    assertTrue(trainingLogs.list(empty, owner).isEmpty());
    learning.learning(-empty, "测试学员", phone);
    assertEquals(false, trainingLogs.list(empty, owner).get(0).get("completed"));
    learning.requireComplete(-empty, "测试学员", phone);
    assertEquals(true, trainingLogs.list(empty, owner).get(0).get("completed"));
  }

  @Test void trainingStatisticsKeepSamePaperExamTrainingsIndependent() throws Exception {
    long original = createExam();
    long paper = jdbc.queryForObject("SELECT paper_id FROM assessment_task WHERE id=?", Long.class, original);
    jdbc.update("UPDATE test_paper SET status='PUBLISHED' WHERE id=?", paper);
    var body = trainingCommand(null, false); body.put("exam", examSettings(paper));
    var first = request(post("/management/trainings").header("Authorization", authorization), body);
    var second = request(post("/management/trainings").header("Authorization", authorization), body);
    long training = first.path("id").asLong(), other = second.path("id").asLong();
    long material = material(training); material(other);
    var entry = learning.learning(first.path("assessmentId").asLong(), "测试学员", phone);
    long session = jdbc.queryForObject("SELECT id FROM candidate_learning_session WHERE token=?", Long.class, entry.get("token"));
    jdbc.update("INSERT INTO candidate_material_progress(session_id,material_id,page_number,studied_seconds,completed) VALUES(?,?,1,30,TRUE)", session, material);
    assertEquals(30.0, ((Number) trainingLogs.list(training, owner).get(0).get("studiedSeconds")).doubleValue(), 0.001);
    assertTrue(trainingLogs.list(other, owner).isEmpty());
    learning.learning(second.path("assessmentId").asLong(), "测试学员", phone);
    assertEquals(0.0, ((Number) trainingLogs.list(other, owner).get(0).get("studiedSeconds")).doubleValue(), 0.001);
    assertEquals(false, trainingLogs.list(other, owner).get(0).get("completed"));
  }

  @Test void trainingTimesAreRequiredAndOverrideExamTimes() throws Exception {
    var missing = trainingCommand(null, false); missing.remove("startAt");
    mvc.perform(post("/management/trainings").header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(missing))).andExpect(status().isBadRequest());
    long original = createExam();
    long paper = jdbc.queryForObject("SELECT paper_id FROM assessment_task WHERE id=?", Long.class, original);
    jdbc.update("UPDATE test_paper SET status='PUBLISHED' WHERE id=?", paper);
    var body = trainingCommand(null, false);
    var namedExam = new HashMap<String,Object>(examSettings(paper));
    namedExam.put("name", "独立考试名称");
    body.put("exam", namedExam);
    var created = request(post("/management/trainings").header("Authorization", authorization), body);
    assertEquals("独立考试名称", created.path("exam").path("name").asText());
    body.put("name", "修改后的培训名称");
    assertEquals(created.path("startAt").asText(), created.path("exam").path("startAt").asText());
    assertEquals(created.path("endAt").asText(), created.path("exam").path("endAt").asText());
    body.put("version", created.path("version").asInt()); body.put("endAt", LocalDateTime.now().plusDays(8).toString());
    var edited = request(put("/management/trainings/" + created.path("id").asLong()).header("Authorization", authorization), body);
    assertEquals(edited.path("endAt").asText(), edited.path("exam").path("endAt").asText());
    assertEquals("独立考试名称", edited.path("exam").path("name").asText());
    assertEquals("独立考试名称", jdbc.queryForObject("SELECT name FROM assessment_task WHERE id=?", String.class, edited.path("assessmentId").asLong()));
    body.remove("endAt");
    mvc.perform(put("/management/trainings/" + created.path("id").asLong()).header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))).andExpect(status().isBadRequest());
  }

  @Test void trainingSwitchCombinationsPersistAndClearAfterReload() throws Exception {
    long original = createExam();
    long paper = jdbc.queryForObject("SELECT paper_id FROM assessment_task WHERE id=?", Long.class, original);
    jdbc.update("UPDATE test_paper SET status='PUBLISHED' WHERE id=?", paper);
    var question = Map.of("id", "toggle-question", "type", "TEXT", "title", "评价", "required", false, "options", List.of());
    for (boolean examEnabled : List.of(false, true)) {
      for (boolean surveyEnabled : List.of(false, true)) {
        var body = trainingCommand(null, true);
        var exam = new HashMap<String, Object>(examSettings(paper));
        exam.put("enabled", examEnabled);
        body.put("exam", exam);
        body.put("surveyEnabled", surveyEnabled);
        body.put("questions", List.of(question)); // Disabled requests may contain stale drafts.
        var created = request(post("/management/trainings").header("Authorization", authorization), body);
        long id = created.path("id").asLong();
        var reloaded = json.readTree(mvc.perform(get("/management/trainings/" + id).header("Authorization", authorization))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
        assertEquals(examEnabled, reloaded.path("exam").path("enabled").asBoolean());
        assertEquals(surveyEnabled, reloaded.path("surveyEnabled").asBoolean());
        assertEquals(surveyEnabled ? 1 : 0, reloaded.path("questions").size());
        exam.put("enabled", false);
        body.put("surveyEnabled", false);
        body.put("version", reloaded.path("version").asInt());
        request(put("/management/trainings/" + id).header("Authorization", authorization), body);
        var cleared = json.readTree(mvc.perform(get("/management/trainings/" + id).header("Authorization", authorization))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
        assertFalse(cleared.path("exam").path("enabled").asBoolean());
        assertTrue(cleared.path("exam").path("paperId").isNull());
        assertFalse(cleared.path("surveyEnabled").asBoolean());
        assertEquals(0, cleared.path("questions").size());
        assertEquals("[]", jdbc.queryForObject("SELECT questions_json FROM training WHERE id=?", String.class, id));
        assertNull(jdbc.queryForObject("SELECT assessment_id FROM training WHERE id=?", Long.class, id));
        exam.put("enabled", true);
        body.put("surveyEnabled", true);
        body.put("version", cleared.path("version").asInt());
        var reopened = request(put("/management/trainings/" + id).header("Authorization", authorization), body);
        assertTrue(reopened.path("exam").path("enabled").asBoolean());
        assertTrue(reopened.path("surveyEnabled").asBoolean());
        assertEquals(1, reopened.path("questions").size());
      }
    }
  }

  private Map<String, Object> examSettings(long paper) {
    return Map.of("enabled", true, "paperId", paper, "startAt", LocalDateTime.now().plusDays(1).toString(),
        "endAt", LocalDateTime.now().plusDays(2).toString(), "durationMinutes", 30,
        "allowRetake", true, "maxAttempts", 2, "shuffleQuestions", true, "shuffleOptions", true, "showResultImmediately", true);
  }

  @Test void aggregatedTimesKeepAbsoluteInstantsAndTrainingDeadlineBlocksLearning() throws Exception {
    long exam = createExam(), course = createTraining(exam, false);
    var task = publicExams.get(exam, false, null).data();
    var expectedStart = jdbc.queryForObject("SELECT start_at FROM training WHERE id=?", java.sql.Timestamp.class, course);
    assertEquals(expectedStart.toInstant(), ((java.sql.Timestamp) task.get("trainingStartAt")).toInstant());
    long doc = material(course);
    long video = insert("INSERT INTO training_video(training_id,title,storage_path,content_type) VALUES(?,'时区视频','time.mp4','video/mp4')", course);
    var entry = learning.learning(exam, "测试学员", phone);
    long session = jdbc.queryForObject("SELECT id FROM candidate_learning_session WHERE token=?", Long.class, entry.get("token"));
    var completed = java.sql.Timestamp.from(java.time.Instant.parse("2026-11-12T09:02:21Z"));
    jdbc.update("UPDATE candidate_video_progress SET completed=TRUE,completed_at=? WHERE session_id=? AND video_id=?", completed, session, video);
    jdbc.update("INSERT INTO candidate_material_progress(session_id,material_id,page_number,studied_seconds,completed,completed_at) VALUES(?,?,1,5,TRUE,?),(?,?,2,5,TRUE,?)", session, doc, completed, session, doc, completed);
    var identity = new AccountIdentity(employee, AccountType.EMPLOYEE, owner);
    var row = learnerRecords.trainings(identity).stream().filter(r -> ((Number)r.get("id")).longValue()==course).findFirst().orElseThrow();
    assertEquals(completed.toInstant(), ((java.sql.Timestamp)row.get("completedAt")).toInstant());
    var detail = learnerRecords.detail(identity, course);
    for (var part : (List<Map<String,Object>>)detail.get("materials"))
      assertEquals(completed.toInstant(), ((java.sql.Timestamp)part.get("completedAt")).toInstant());
    jdbc.update("UPDATE training SET end_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 1 SECOND) WHERE id=?", course);
    assertThrows(BusinessException.class, () -> learning.learning(exam, "测试学员", phone));
    assertThrows(BusinessException.class, () -> learning.progress(exam, video, (String)entry.get("token"), 0, 20, false));
    assertThrows(BusinessException.class, () -> reading.session(exam, (String)entry.get("token")));
    assertDoesNotThrow(() -> learnerRecords.detail(identity, course));
  }

  private long createTraining(Long exam, boolean future) throws Exception {
    return request(post("/management/trainings").header("Authorization", authorization), trainingCommand(exam, future)).path("id").asLong();
  }

  private Map<String, Object> trainingCommand(Long exam, boolean future) {
    var body = new HashMap<String, Object>();
    body.put("name", "映射回归培训"); body.put("description", "SQL migration");
    body.put("surveyEnabled", false); body.put("questions", List.of());
    body.put("assessmentId", exam); body.put("audience", Map.of("type", "ALL", "ids", List.of()));
    body.put("startAt", LocalDateTime.now(ZoneOffset.UTC).plusDays(future ? 1 : -1).toString());
    body.put("endAt", LocalDateTime.now(ZoneOffset.UTC).plusDays(3).toString());
    return body;
  }

  @Test void editingAudienceOnlyAppendsAndPreservesExistingLearningAndRosterSnapshots() throws Exception {
    for (Long exam : Arrays.asList(null, createExam())) {
      var body = trainingCommand(exam, false);
      body.put("audience", Map.of("type", "USERS", "ids", List.of(employee)));
      long training = request(post("/management/trainings").header("Authorization", authorization), body).path("id").asLong();
      var entry = learning.learning(exam == null ? -training : exam, "测试学员", phone);
      var original = jdbc.queryForMap("SELECT * FROM training_audience WHERE training_id=? AND employee_id=?", training, employee);
      String extraPhone = "136" + String.format("%08d", SEQUENCE.incrementAndGet());
      long extra = insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'追加学员',?)", owner, department, extraPhone);
      body.put("version", trainings.get(training, owner).get("version"));
      body.put("audience", Map.of("type", "USERS", "ids", List.of(employee, extra)));
      request(put("/management/trainings/" + training).header("Authorization", authorization), body);
      assertEquals(original, jdbc.queryForMap("SELECT * FROM training_audience WHERE training_id=? AND employee_id=?", training, employee));
      assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM training_audience WHERE training_id=?", Integer.class, training));
      assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM candidate_learning_session WHERE token=?", Integer.class, entry.get("token")));
      assertNotNull(learning.learning(exam == null ? -training : exam, "追加学员", extraPhone).get("token"));
      body.put("version", trainings.get(training, owner).get("version"));
      body.put("audience", Map.of("type", "USERS", "ids", List.of(extra)));
      mvc.perform(put("/management/trainings/" + training).header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))).andExpect(status().isBadRequest());
      assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM training_audience WHERE training_id=?", Integer.class, training));
      // A stale browser cannot reopen an ended training and append in one save.
      jdbc.update("UPDATE training SET end_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 1 SECOND) WHERE id=?", training);
      body.put("audience", Map.of("type", "ALL", "ids", List.of()));
      mvc.perform(put("/management/trainings/" + training).header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))).andExpect(status().isBadRequest());
    }
  }

  @Test void appendingDepartmentKeepsInactiveOriginalAssignments() throws Exception {
    var body = trainingCommand(null, false);
    body.put("audience", Map.of("type", "DEPARTMENT", "ids", List.of(department)));
    long training = request(post("/management/trainings").header("Authorization", authorization), body).path("id").asLong();
    var original = jdbc.queryForMap("SELECT * FROM training_audience WHERE training_id=? AND employee_id=?", training, employee);
    jdbc.update("UPDATE organization_employee SET status='INACTIVE' WHERE id=?", employee);
    long extraDepartment = insert("INSERT INTO organization_department(created_by,name) VALUES(?,'追加部门')", owner);
    long extra = insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'追加人员',?)", owner, extraDepartment, "135" + String.format("%08d", SEQUENCE.incrementAndGet()));
    body.put("version", trainings.get(training, owner).get("version"));
    body.put("audience", Map.of("type", "DEPARTMENT", "ids", List.of(department, extraDepartment)));
    request(put("/management/trainings/" + training).header("Authorization", authorization), body);
    assertEquals(original, jdbc.queryForMap("SELECT * FROM training_audience WHERE training_id=? AND employee_id=?", training, employee));
    assertEquals(List.of(employee, extra), jdbc.queryForList("SELECT employee_id FROM training_audience WHERE training_id=? ORDER BY employee_id", Long.class, training));
    body.put("version", trainings.get(training, owner).get("version"));
    body.put("audience", Map.of("type", "DEPARTMENT", "ids", List.of(extraDepartment)));
    mvc.perform(put("/management/trainings/" + training).header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))).andExpect(status().isBadRequest());
  }

  private JsonNode statisticsDetail(long task, boolean includeRetake) throws Exception {
    return json.readTree(mvc.perform(get("/management/assessments/" + task + "/statistics/detail").param("includeRetake", Boolean.toString(includeRetake)).header("Authorization", authorization)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
  }

  @Test void mixedExamRequiresOwnerReviewBeforeScoresOrRetakes() throws Exception {
    long exam = createExam();
    long paper = jdbc.queryForObject("SELECT paper_id FROM assessment_task WHERE id=?", Long.class, exam);
    jdbc.update("UPDATE assessment_task SET allow_retake=TRUE,max_attempts=3,show_result_immediately=TRUE WHERE id=?", exam);
    jdbc.update("UPDATE test_paper SET total_score=100,pass_score=60 WHERE id=?", paper);
    long bank = insert("INSERT INTO question_bank(name,category,created_by,created_at,updated_at) VALUES('阅卷验收','培训',?,CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))", owner);
    long choice = insert("INSERT INTO question_item(bank_id,question_type,stem,answer_text,created_by) VALUES(?,'SINGLE','选择','A',?)", bank,owner);
    long essay = insert("INSERT INTO question_item(bank_id,question_type,stem,answer_text,created_by) VALUES(?,'SHORT_ANSWER','原题','Alpha beta',?)", bank,owner);
    jdbc.update("INSERT INTO test_paper_question(paper_id,question_id,score) VALUES(?,?,45),(?,?,55)",paper,choice,paper,essay);
    var candidate = Map.of("name","测试学员","phone",phone);
    String token = "Bearer " + request(post("/learner/session"),Map.of("type","EXAM","id",exam,"name","测试学员","phone",phone)).path("token").path("accessToken").asText();
    String start = "/public/exams/" + exam + "/start";
    long attempt = request(post(start).header("Authorization",token),candidate).path("attemptId").asLong();
    String path = "/public/exams/attempts/" + attempt;
    String queue = "/management/assessments/" + exam + "/grading";
    jdbc.update("UPDATE question_item SET stem='修改后',answer_text='修改后参考答案' WHERE id=?",essay);
    request(put(path+"/answers/"+essay).header("Authorization",token), Map.of("answer","My Answer, a B!"));
    request(put(path+"/answers/"+choice).header("Authorization",token), Map.of("answer","A"));
    JsonNode pending = request(post(path+"/submit").header("Authorization",token),Map.of());
    assertTrue(pending.path("pendingReview").asBoolean());
    assertFalse(pending.has("score"));
    assertEquals(attempt,request(post(start).header("Authorization",token),candidate).path("attemptId").asLong());
    var queued = json.readTree(mvc.perform(get(queue).header("Authorization",authorization)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
    assertEquals(attempt,queued.get(0).path("attemptId").asLong());
    mvc.perform(get(queue+"/"+attempt).header("Authorization",token)).andExpect(status().isForbidden());
    var qs=json.readTree(mvc.perform(get(queue+"/"+attempt).header("Authorization",authorization)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
    assertEquals("My Answer, a B!",qs.get(0).path("answer").asText());
    assertEquals("Alpha beta",qs.get(0).path("referenceAnswer").asText());
    assertEquals("原题",qs.get(0).path("stem").asText());
    linkHrTraining(exam);
    mvc.perform(put(queue+"/"+attempt).header("Authorization",authorization).contentType(MediaType.APPLICATION_JSON)
        .content(json.writeValueAsString(Map.of(essay,56)))).andExpect(status().isBadRequest());
    request(put(queue+"/"+attempt).header("Authorization",authorization),Map.of(essay,25));
    assertEquals(List.of("PASS"), hrCallbacks());
    var result=publicExams.result(attempt).data();
    assertEquals(70,((Number)result.get("score")).intValue());
    assertEquals(70,statisticsDetail(exam,false).path("overview").path("averageScore").asInt());
    mvc.perform(put(queue+"/"+attempt).header("Authorization",authorization).contentType(MediaType.APPLICATION_JSON)
        .content(json.writeValueAsString(Map.of(essay,0)))).andExpect(status().isBadRequest());
    long next=request(post(start).header("Authorization",token),candidate).path("attemptId").asLong();
    assertNotEquals(attempt,next);
    jdbc.update("UPDATE assessment_attempt SET started_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 2 DAY) WHERE id=?",next);
    var expired=request(post("/public/exams/attempts/"+next+"/submit").header("Authorization",token),Map.of());
    assertTrue(expired.path("pendingReview").asBoolean());
    var summary=statisticsDetail(exam,false).path("overview");
    assertEquals(1,summary.path("participantCount").asInt());
    assertTrue(summary.path("averageScore").asDouble()==0);
    request(put(queue+"/"+next).header("Authorization",authorization),Map.of(essay,0));
    assertEquals(0,((Number)publicExams.result(next).data().get("score")).intValue());
  }

  private long createExam() {
    long paper = insert("INSERT INTO test_paper(name,created_by) VALUES('映射试卷',?)", owner);
    return insert("INSERT INTO assessment_task(name,paper_id,start_at,end_at,status,created_by) VALUES('映射考试',?,DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 1 DAY),DATE_ADD(CURRENT_TIMESTAMP(3),INTERVAL 7 DAY),'STARTED',?)", paper, owner);
  }

  @Test void examTransferPreservesHistoryAndLetsNewTargetLearnerStart() throws Exception {
    long exam = createExam();
    examQuestion(exam);
    long source = createTraining(exam, false);
    String newPhone = createConcurrentExamEmployee();
    long newcomer = jdbc.queryForObject("SELECT id FROM organization_employee WHERE created_by=? AND phone=?", Long.class, owner, newPhone);
    var command = trainingCommand(null, false);
    command.put("audience", Map.of("type", "USERS", "ids", List.of(newcomer)));
    long target = request(post("/management/trainings").header("Authorization", authorization), command).path("id").asLong();
    var sourceToken = learning.learning(exam, "测试学员", phone).get("token");
    var targetToken = learning.learning(-target, "另一学员", newPhone).get("token");
    long attempt = hrAttempt(exam, "SUBMITTED", true);
    jdbc.update("UPDATE assessment_task SET status='DISABLED' WHERE id=?", exam);
    var original = jdbc.queryForMap("SELECT * FROM assessment_attempt WHERE id=?", attempt);

    var preview = examTransfers.preview(owner, new TrainingExamTransferService.Selection(source, target));
    assertNotNull(preview.id(), () -> preview.impact().blockers().toString());
    var applied = examTransfers.execute(owner, preview.id(), preview.confirmation());

    assertEquals(applied, examTransfers.execute(owner, preview.id(), preview.confirmation()));
    assertNull(jdbc.queryForObject("SELECT assessment_id FROM training WHERE id=?", Long.class, source));
    assertEquals(exam, jdbc.queryForObject("SELECT assessment_id FROM training WHERE id=?", Long.class, target));
    assertEquals(original, jdbc.queryForMap("SELECT * FROM assessment_attempt WHERE id=?", attempt));
    assertEquals(List.of(employee, newcomer), jdbc.queryForList("SELECT employee_id FROM training_audience WHERE training_id=? ORDER BY employee_id", Long.class, target));
    assertEquals(sourceToken, learning.learning(-source, "测试学员", phone).get("token"));
    assertEquals(targetToken, learning.learning(exam, "另一学员", newPhone).get("token"));
    assertThrows(BusinessException.class, () -> publicExams.start(exam, newcomer,
        new com.aiquestion.controller.PublicExamController.CandidateCommand("另一学员", newPhone, source)));
    assertNotEquals(attempt, publicExams.start(exam, newcomer,
        new com.aiquestion.controller.PublicExamController.CandidateCommand("另一学员", newPhone, target)).data().get("attemptId"));
    assertEquals(applied, examTransfers.history(owner).get(0));
  }

  @Test void examTransferBlocksQueuedHrTaskAndSettlesOnlyExpiredAttempt() throws Exception {
    long exam = createExam();
    examQuestion(exam);
    long source = createTraining(exam, false);
    long target = createTraining(null, false);
    long expired = hrAttempt(exam, "IN_PROGRESS", false);
    long live = hrAttempt(exam, "IN_PROGRESS", false);
    jdbc.update("UPDATE assessment_attempt SET started_at=DATE_SUB(CURRENT_TIMESTAMP(3),INTERVAL 2 DAY) WHERE id=?", expired);
    long task = insert("INSERT INTO pre_onboarding_callback_task(enterprise_id,employee_id,batch_code,request_id,result,payload_json) " +
        "VALUES(?,?,'MOVE','exam-transfer-blocker','FAIL','{}')", owner, employee);
    var selection = new TrainingExamTransferService.Selection(source, target);

    var blocked = examTransfers.preview(owner, selection);
    assertNull(blocked.id());
    assertEquals(2, blocked.impact().activeAttempts());
    assertEquals(1, blocked.impact().expiredAttempts());
    assertEquals(List.of(new TrainingExamTransferService.CallbackBlocker(task, employee, "PENDING")), blocked.impact().blockingCallbacks());

    assertEquals(1, examTransfers.settleExpiredAttempts(owner, source, exam));
    assertEquals("SUBMITTED", jdbc.queryForObject("SELECT status FROM assessment_attempt WHERE id=?", String.class, expired));
    assertEquals("IN_PROGRESS", jdbc.queryForObject("SELECT status FROM assessment_attempt WHERE id=?", String.class, live));
    assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM pre_onboarding_callback_task WHERE id=?", String.class, task));
  }

  @Test void previewsRenderOnceAndReadStoredPagesWithOwnershipChecks() throws Exception {
    long training=createTraining(null,false), id=material(training);
    jdbc.update("UPDATE training_material SET preview_status='PENDING' WHERE id=?",id);
    var objects=new java.util.concurrent.ConcurrentHashMap<String,byte[]>();
    byte[] original;
    try(var pdf=new org.apache.pdfbox.pdmodel.PDDocument();var out=new java.io.ByteArrayOutputStream()) {
      pdf.addPage(new org.apache.pdfbox.pdmodel.PDPage()); pdf.addPage(new org.apache.pdfbox.pdmodel.PDPage()); pdf.save(out);original=out.toByteArray();
    }
    objects.put("eds:training-materials/original.pdf",original);
    when(storage.open(anyString())).thenAnswer(a -> new com.aiquestion.storage.ObjectStorage.StoredObject(new java.io.ByteArrayInputStream(objects.get(a.getArgument(0))),objects.get(a.getArgument(0)).length,"image/png"));
    when(storage.reservePreview(anyString())).thenAnswer(a -> "eds:training-previews/"+UUID.randomUUID()+".png");
    doAnswer(a -> { objects.put(a.getArgument(0),a.getArgument(1));return null; }).when(storage).putPreview(anyString(),any(byte[].class));
    assertThrows(BusinessException.class,()->trainingMaterials.page(training,id,1));
    previews.process(id);
    assertEquals("READY",jdbc.queryForObject("SELECT preview_status FROM training_material WHERE id=?",String.class,id));
    byte[] first=trainingMaterials.page(training,id,1);
    assertNotNull(javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(first)));
    assertArrayEquals(first,trainingMaterials.page(training,id,1));
    assertArrayEquals(first, (byte[])trainingMaterials.learnerPage(training,id,1,true).getBody());
    when(storage.directPreviewUrl(anyString())).thenReturn(java.util.Optional.of("https://storage.example/page"));
    assertEquals(Map.of("url","https://storage.example/page"), trainingMaterials.learnerPage(training,id,1,true).getBody());
    assertThrows(BusinessException.class, () -> trainingMaterials.learnerPage(training,id,3,true));
    previews.process(id);
    verify(storage,times(1)).open("eds:training-materials/original.pdf");
    verify(storage,times(2)).putPreview(anyString(),any(byte[].class));
    mvc.perform(post("/management/trainings/"+training+"/materials/"+id+"/preview/retry")).andExpect(status().isUnauthorized());
    assertThrows(BusinessException.class,()->trainingMaterials.retryPreview(training,id,owner+999999));
    trainingMaterials.delete(training,id,owner);
    for(String key:objects.keySet()) verify(storage).delete(key);
  }

  @Test void previewFailureResumesReservedPageAndRecoversProcessingAfterRestart() throws Exception {
    long training=createTraining(null,false), id=material(training);
    jdbc.update("UPDATE training_material SET preview_status='PROCESSING',material_type='IMAGE',page_count=1 WHERE id=?",id);
    jdbc.update("DELETE FROM training_material_page WHERE material_id=? AND page_number=2",id);
    byte[] image;
    try(var out=new java.io.ByteArrayOutputStream()) { javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(20,20,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",out); image=out.toByteArray(); }
    when(storage.open(anyString())).thenAnswer(a -> new com.aiquestion.storage.ObjectStorage.StoredObject(new java.io.ByteArrayInputStream(image),image.length,"image/png"));
    when(storage.reservePreview(anyString())).thenReturn("eds:training-previews/reserved.png");
    doThrow(new IllegalStateException("storage unavailable")).doNothing().when(storage).putPreview(anyString(),any(byte[].class));
    previews.process(id);
    assertEquals("FAILED",jdbc.queryForObject("SELECT preview_status FROM training_material WHERE id=?",String.class,id));
    trainingMaterials.retryPreview(training,id,owner);
    previews.process(id);
    assertEquals("READY",jdbc.queryForObject("SELECT preview_status FROM training_material WHERE id=?",String.class,id));
    verify(storage,times(1)).reservePreview(anyString());
    verify(storage,times(2)).putPreview(eq("eds:training-previews/reserved.png"),any(byte[].class));
  }

  @Test void anotherWorkerCannotClaimLockedMaterialAndProcessingCannotBeDeleted() throws Exception {
    long training=createTraining(null,false), id=material(training);
    jdbc.update("UPDATE training_material SET preview_status='PROCESSING' WHERE id=?",id);
    try(var session=sqlSessions.openSession(true)) {
      var locks=session.getMapper(MaterialPreviewRepository.class);
      assertEquals(1,locks.acquire(id));
      try { previews.process(id); verify(storage,never()).open(anyString()); }
      finally { locks.release(id); }
    }
    assertThrows(BusinessException.class,()->trainingMaterials.delete(training,id,owner));
  }

  @Test void materialRenameKeepsProgressAndReplacementIsAtomic() throws Exception {
    long training = createTraining(null, false);
    long original = material(training);
    String token = learning.learning(-training, "测试学员", phone).get("token").toString();
    reading.heartbeat(-training, original, 1, token, null, 0);
    trainingMaterials.edit(training, original, owner, "新名称", null);
    assertEquals("新名称", trainingMaterials.material(training, original).get("title"));
    var invalid = new org.springframework.mock.web.MockMultipartFile("file", "invalid.txt", "text/plain", new byte[]{1});
    assertThrows(BusinessException.class, () -> trainingMaterials.edit(training, original, owner, "其他名称", invalid));
    assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM candidate_material_progress WHERE material_id=?", Integer.class, original));
    var bytes = new java.io.ByteArrayOutputStream();
    javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", bytes);
    var image = new org.springframework.mock.web.MockMultipartFile("file", "updated.png", "image/png", bytes.toByteArray());
    when(storage.uploadMaterial(any(), anyString(), anyString(), anyString())).thenReturn("eds:training-materials/updated.png");
    trainingMaterials.edit(training, original, owner, "替换后的材料", image);
    var items = trainingMaterials.list(training);
    assertEquals(1, items.size());
    assertEquals("替换后的材料", items.get(0).get("title"));
    assertNotEquals(original, ((Number) items.get(0).get("id")).longValue());
    assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM candidate_material_progress WHERE material_id=?", Integer.class, original));
  }

  private long material(long training) {
    long id = insert("INSERT INTO training_material(training_id,title,material_type,storage_key,page_count) VALUES(?,'阅读材料','PDF','eds:training-materials/original.pdf',2)", training);
    jdbc.update("UPDATE training_material SET preview_status='READY' WHERE id=?", id);
    jdbc.update("INSERT INTO training_material_page(material_id,page_number,required_seconds) VALUES(?,1,5),(?,2,5)", id, id);
    return id;
  }

  private long insert(String sql, Object... args) {
    var key = new GeneratedKeyHolder();
    jdbc.update(connection -> {
      var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
      for (int i = 0; i < args.length; i++) statement.setObject(i + 1, args[i]);
      return statement;
    }, key);
    return Objects.requireNonNull(key.getKey()).longValue();
  }

  private JsonNode request(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request, Object body) throws Exception {
    var result = mvc.perform(request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
        .andExpect(status().isOk()).andReturn();
    var envelope = json.readTree(result.getResponse().getContentAsString());
    assertTrue(envelope.path("success").asBoolean(), envelope.toString());
    return envelope.path("data");
  }
}
