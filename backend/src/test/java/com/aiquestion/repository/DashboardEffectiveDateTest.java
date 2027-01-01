package com.aiquestion.repository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.aiquestion.common.GlobalExceptionHandler;
import com.aiquestion.controller.DashboardController;
import com.aiquestion.controller.LearnerSessionController;
import com.aiquestion.controller.OrganizationController;
import com.aiquestion.controller.OverdueRosterController;
import com.aiquestion.integration.TrainingReminderMailer;
import com.aiquestion.security.JwtTokenService;
import com.aiquestion.service.AccountService;
import com.aiquestion.service.DashboardService;
import com.aiquestion.service.EmployeeWorkbookService;
import com.aiquestion.service.OrganizationService;
import com.aiquestion.service.RequiredTrainingAssignmentService;
import com.aiquestion.service.RosterMailService;
import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class DashboardEffectiveDateTest {
  private static final LocalDate DAY = LocalDate.of(2026, 12, 20);
  private SqlSession session;
  private DashboardRepository dashboard;
  private DashboardExamHistoryRepository history;

  @BeforeEach void setup() throws Exception {
    var db = new JdbcDataSource();
    db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=FALSE;TIME ZONE=Asia/Shanghai");
    var config = new Configuration(new Environment("test", new JdbcTransactionFactory(), db));
    config.setCallSettersOnNulls(true);
    for (String file : List.of("DashboardRepository.xml", "DashboardExamHistoryRepository.xml", "OrganizationRepository.xml",
        "LearnerRecordRepository.xml", "TrainingLogRepository.xml", "AccountRepository.xml")) {
      try (var stream = getClass().getResourceAsStream("/mapper/" + file)) {
        new XMLMapperBuilder(stream, config, file, config.getSqlFragments()).parse();
      }
    }
    session = new SqlSessionFactoryBuilder().build(config).openSession(true);
    dashboard = session.getMapper(DashboardRepository.class);
    history = session.getMapper(DashboardExamHistoryRepository.class);
    try (var sql = session.getConnection().createStatement()) {
      sql.execute("""
          CREATE TABLE training(id BIGINT,name VARCHAR,created_by BIGINT,publication_status VARCHAR,
            start_at TIMESTAMP,end_at TIMESTAMP,assessment_id BIGINT);
          CREATE TABLE training_audience(training_id BIGINT,employee_id BIGINT,candidate_name VARCHAR,
            phone VARCHAR,department_id BIGINT,department_name VARCHAR);
          CREATE TABLE pre_onboarding_batch(id BIGINT,enterprise_id BIGINT,status VARCHAR,created_at TIMESTAMP);
          CREATE TABLE pre_onboarding_batch_item(id BIGINT,batch_id BIGINT,employee_id BIGINT,result VARCHAR,effective_date DATE);
          CREATE TABLE organization_department(id BIGINT, name VARCHAR);
          CREATE TABLE organization_employee(id BIGINT,created_by BIGINT,department_id BIGINT,name VARCHAR,phone VARCHAR,
            email VARCHAR,employee_no VARCHAR,data_source VARCHAR,learner_type VARCHAR,gender VARCHAR,remark VARCHAR,
            job_title VARCHAR,status VARCHAR,manual_effective_date DATE);
          INSERT INTO organization_department VALUES (1,'研发'),(2,'行政');
          INSERT INTO organization_employee(id,created_by,department_id,name) VALUES
            (21,7,1,'A'),(22,7,2,'B'),(23,7,1,'C'),(24,7,1,'D'),(25,8,1,'其他企业');
          CREATE TABLE training_video_exemption(video_id BIGINT,employee_id BIGINT);
          CREATE TABLE training_recovery_credit(training_id BIGINT,employee_id BIGINT,session_id BIGINT,
            old_video_id BIGINT,studied_seconds DOUBLE,UNIQUE(training_id,employee_id,session_id,old_video_id));
          CREATE TABLE training_video(id BIGINT,training_id BIGINT);
          CREATE TABLE training_material(id BIGINT,training_id BIGINT);
          CREATE TABLE training_material_page(material_id BIGINT);
          CREATE TABLE candidate_learning_session(id BIGINT,employee_id BIGINT,started_at TIMESTAMP,
            completed_at TIMESTAMP,training_id BIGINT,task_id BIGINT);
          CREATE TABLE candidate_video_progress(session_id BIGINT,video_id BIGINT,completed BOOLEAN,
            studied_seconds BIGINT,position_seconds BIGINT,completed_at TIMESTAMP);
          CREATE TABLE candidate_material_progress(session_id BIGINT,material_id BIGINT,completed BOOLEAN,
            studied_seconds BIGINT,completed_at TIMESTAMP);
          CREATE TABLE assessment_task(id BIGINT,created_by BIGINT,name VARCHAR,end_at TIMESTAMP,
            paper_id BIGINT,show_result_immediately BOOLEAN,start_at TIMESTAMP,status VARCHAR,
            allow_retake BOOLEAN,max_attempts INT);
          CREATE TABLE test_paper(id BIGINT,created_by BIGINT,pass_score INT);
          CREATE TABLE assessment_participant(id BIGINT,task_id BIGINT,employee_id BIGINT);
          CREATE TABLE assessment_attempt(id BIGINT,task_id BIGINT,participant_id BIGINT,status VARCHAR,score INT,
            total_score INT,passed BOOLEAN,submitted_at TIMESTAMP,reviewed_at TIMESTAMP,started_at TIMESTAMP);
          INSERT INTO training VALUES (1,'甲',7,'PUBLISHED',NULL,NULL,11),(2,'乙',7,'PUBLISHED',NULL,NULL,NULL);
          INSERT INTO training_audience VALUES
            (1,21,'A','1',1,'研发'),(1,22,'B','2',2,'行政'),(2,23,'C','3',1,'研发'),(2,24,'D','4',1,'研发');
          INSERT INTO assessment_task VALUES (11,7,'考试',NULL,NULL,TRUE,NULL,'STARTED',FALSE,1);
          INSERT INTO assessment_participant VALUES (1,11,21),(2,11,22);
          INSERT INTO assessment_attempt VALUES
            (1,11,1,'SUBMITTED',80,100,TRUE,NULL,NULL,NULL),(2,11,2,'SUBMITTED',30,100,FALSE,NULL,NULL,NULL);
          -- H2 的 SIGNED 只有 32 位，推送时间用可容纳毫秒值的日期，预计入职日期仍使用业务年份。
          INSERT INTO pre_onboarding_batch VALUES
            (9,7,'COMPLETED','1970-01-11'),(2,7,'COMPLETED','1970-01-12'),(3,7,'PARTIAL','1970-01-12'),
            (4,7,'COMPLETED','1970-01-13'),(5,8,'COMPLETED','1970-01-14'),(6,7,'PROCESSING','1970-01-15');
          INSERT INTO pre_onboarding_batch_item VALUES
            (1,9,21,'CREATED','2026-12-25'),(2,9,22,'CREATED','2026-12-19'),(3,2,21,'UPDATED','2026-12-22'),
            (4,3,21,'UPDATED','2026-12-21'),(5,3,21,'UNCHANGED','2026-12-20'),(6,3,22,'FAILED','2026-12-20'),
            (7,4,21,'UPDATED',NULL),(8,4,23,'CREATED',NULL),(9,5,21,'UPDATED','2026-12-26'),
            (10,6,21,'CREATED','2026-12-27');
          """);
    }
  }

  @AfterEach void close() { session.close(); }

  @Test void learnerProfileUsesOwnEffectiveDateWithoutRequiringATraining() throws Exception {
    try (var sql = session.getConnection().createStatement()) {
      sql.execute("""
          CREATE TABLE app_user(id BIGINT,unit_name VARCHAR,status VARCHAR);
          INSERT INTO app_user VALUES (7,'测试企业','ACTIVE'),(8,'其他企业','ACTIVE');
          UPDATE organization_employee SET status='ACTIVE';
          UPDATE organization_employee SET manual_effective_date='2026-12-01' WHERE id IN (21,23);
          DELETE FROM training_audience WHERE employee_id=23;
          """);
    }
    var tokens = mock(JwtTokenService.class);
    var accounts = new AccountService(session.getMapper(AccountRepository.class), tokens, null);
    var mvc = MockMvcBuilders.standaloneSetup(new LearnerSessionController(null, accounts, tokens))
        .setControllerAdvice(new GlobalExceptionHandler()).build();
    when(tokens.subject("hr", false)).thenReturn("employee:21");
    when(tokens.subject("manual", false)).thenReturn("employee:23");
    when(tokens.subject("empty", false)).thenReturn("employee:24");
    mvc.perform(get("/learner/me").header("Authorization", "Bearer hr").param("employeeId","25"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.userId").value(21))
        .andExpect(jsonPath("$.data.accountType").value("EMPLOYEE"))
        .andExpect(jsonPath("$.data.enterpriseId").value(7))
        .andExpect(jsonPath("$.data.departmentName").value("研发"))
        .andExpect(jsonPath("$.data.effectiveDate").value("2026-12-20"));
    mvc.perform(get("/learner/me").header("Authorization", "Bearer manual"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.effectiveDate").value("2026-12-01"));
    mvc.perform(get("/learner/me").header("Authorization", "Bearer empty"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.effectiveDate").doesNotExist());
    assertTrue(session.getMapper(AccountRepository.class).findLearnerProfile(7, 25).isEmpty());
    when(tokens.subject("admin", false)).thenReturn("7");
    mvc.perform(get("/learner/me").header("Authorization", "Bearer admin")).andExpect(status().isForbidden());
    mvc.perform(get("/learner/me")).andExpect(status().isUnauthorized());
  }

  private List<Long> employees(Map<String, Object> filters) {
    return dashboard.rows(7, filters).stream().map(row -> (Long) row.get("employeeId")).toList();
  }

  @Test void recoveredHoursAreScopedToTrainingEmployeeAndSessionAcrossReports() throws Exception {
    try (var sql = session.getConnection().createStatement()) {
      sql.execute("""
          ALTER TABLE training ADD (description VARCHAR,category VARCHAR,requirement_type VARCHAR,survey_enabled BOOLEAN);
          ALTER TABLE training_audience ADD assigned_at TIMESTAMP;
          ALTER TABLE candidate_learning_session ADD (candidate_name VARCHAR,phone VARCHAR);
          CREATE TABLE training_survey_response(training_id BIGINT,employee_id BIGINT);
          INSERT INTO candidate_learning_session(id,employee_id,task_id) VALUES (101,21,11),(102,22,11);
          INSERT INTO training_video VALUES (90,1),(91,1);
          INSERT INTO training_video_exemption VALUES (90,21);
          INSERT INTO candidate_video_progress VALUES (101,90,FALSE,3,3,NULL),(101,91,TRUE,7,7,NULL);
          INSERT INTO training_material VALUES (92,1);
          INSERT INTO training_material_page VALUES (92);
          INSERT INTO candidate_material_progress VALUES (101,92,TRUE,5,NULL);
          INSERT INTO training_recovery_credit VALUES
            (1,21,101,71,12.5),(1,21,101,72,8),(1,21,101,73,NULL),
            (2,21,101,74,100),(1,22,101,75,100),(1,21,102,76,100);
          """);
    }
    var rows = dashboard.rows(7, Map.of("trainingId", 1L, "employeeId", 21L));
    assertEquals(1, rows.size());
    var row = rows.get(0);
    assertEquals(35.5d, ((Number) row.get("studiedSeconds")).doubleValue());
    assertEquals(1, ((Number) row.get("missingDuration")).intValue());
    assertEquals(2, ((Number) row.get("totalUnits")).intValue());
    assertEquals(2, ((Number) row.get("completedUnits")).intValue());
    var learner = session.getMapper(LearnerRecordRepository.class);
    assertEquals(35.5d, ((Number) learner.findAssignedTrainings(21L, 7L).get(0).get("studiedSeconds")).doubleValue());
    assertEquals(0d, ((Number) learner.findAssignedTrainings(22L, 7L).get(0).get("studiedSeconds")).doubleValue());
    var logs = session.getMapper(TrainingLogRepository.class).findLearningSessions(1L);
    assertEquals(2, logs.size());
    assertNull(logs.get(0).get("recoveredSeconds"));
    assertEquals(20.5d, ((Number) logs.get(1).get("recoveredSeconds")).doubleValue());
  }

  @Test void employeeDirectoryAndDashboardShowTheSameLatestNonemptyDate() throws Exception {
    var service = new OrganizationService(session.getMapper(OrganizationRepository.class),
        mock(RequiredTrainingAssignmentService.class));
    var mvc = MockMvcBuilders.standaloneSetup(new OrganizationController(service, mock(EmployeeWorkbookService.class)))
        .setControllerAdvice(new GlobalExceptionHandler())
        .defaultRequest(get("/").requestAttr("managementUserId", 7L)).build();
    String url = "/management/employees";
    mvc.perform(get(url)).andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(4))
        .andExpect(jsonPath("$.data[0].effectiveDate").doesNotHaveJsonPath());
    mvc.perform(get(url).param("includeEffectiveDate", "true"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(4))
        .andExpect(jsonPath("$.data[0].effectiveDate").value("2026-12-20"))
        .andExpect(jsonPath("$.data[1].effectiveDate").value("2026-12-19"))
        .andExpect(jsonPath("$.data[2].effectiveDate").doesNotExist())
        .andExpect(jsonPath("$.data[3].effectiveDate").doesNotExist())
        .andExpect(jsonPath("$.data[0].pushedAt").doesNotHaveJsonPath());
    mvc.perform(get(url).param("effectiveStart", "2026-12-20").param("effectiveEnd", "2026-12-20"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].id").value(21)).andExpect(jsonPath("$.data[0].effectiveDate").value("2026-12-20"));
    mvc.perform(get(url).param("effectiveStart", "2026-12-21"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));
    mvc.perform(get(url).param("effectiveEnd", "2026-12-19"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].id").value(22));
    mvc.perform(get(url).param("effectiveStart", "2026-12-20").param("effectiveEnd", "2026-12-19"))
        .andExpect(status().isBadRequest());
    mvc.perform(get(url).param("effectiveStart", "2026-12-20").param("inviteStart", "1970-01-13"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].pushedAt").exists())
        .andExpect(jsonPath("$.data[0].effectiveDate").value("2026-12-20"));

    var rows = dashboard.rows(7, Map.of("includeEffectiveDate", true, "includePushTime", true));
    assertEquals(4, rows.size());
    assertNull(rows.get(0).get("effectiveDate"));
    assertNull(rows.get(1).get("effectiveDate"));
    assertEquals("2026-12-20", rows.get(2).get("effectiveDate"));
    assertEquals("2026-12-19", rows.get(3).get("effectiveDate"));
  }

  @Test void manualDatesFillGapsInBothDirectoriesWithoutCreatingPushesOrLeakingAcrossOwners() throws Exception {
    try (var sql = session.getConnection().createStatement()) {
      sql.execute("""
          -- 21 已有 HR 日期，23 只有空日期，24 未推送，25 属于另一企业。
          UPDATE organization_employee SET manual_effective_date='2026-12-23' WHERE id IN (21,23,24,25);
          INSERT INTO training_audience VALUES (1,25,'其他企业','5',1,'研发');
          INSERT INTO pre_onboarding_batch_item VALUES
            (11,5,23,'CREATED','2026-12-28'),(12,4,23,'FAILED','2026-12-29');
          """);
    }
    var date = LocalDate.of(2026, 12, 23);
    var range = Map.<String, Object>of("effectiveStart", date, "effectiveEnd", date,
        "includeEffectiveDate", true, "includePushTime", true);
    var directory = session.getMapper(OrganizationRepository.class);
    var people = directory.findEmployeesWithDates(7L, range);
    var rows = dashboard.rows(7, range);
    assertEquals(List.of(23L, 24L), people.stream().map(r -> r.get("id")).toList());
    assertEquals(List.of(23L, 24L), rows.stream().map(r -> r.get("employeeId")).toList());
    assertEquals(List.of(2L), dashboard.trainings(7, range).stream().map(r -> r.get("id")).toList());
    for (var result : List.of(people, rows)) {
      assertEquals(date.toString(), result.get(0).get("effectiveDate"));
      assertEquals(date.toString(), result.get(1).get("effectiveDate"));
      assertNotNull(result.get(0).get("pushedAt"));
      assertNull(result.get(1).get("pushedAt"));
    }
    assertEquals(List.of(23L), employees(Map.of("effectiveStart", date, "effectiveEnd", date,
        "inviteStart", LocalDate.of(1970, 1, 13).atStartOfDay(), "includePushTime", true)));
    assertEquals(List.of(21L), employees(Map.of("effectiveStart", DAY, "effectiveEnd", DAY)));
    assertEquals(0, history.count(7, Map.of("employeeId", 21L, "effectiveStart", date)));
  }

  @Test void laterSuccessfulHrDateReplacesManualDateInFiltersAndDisplay() throws Exception {
    var directory = session.getMapper(OrganizationRepository.class);
    var range = Map.<String, Object>of("effectiveStart", DAY, "effectiveEnd", DAY, "includeEffectiveDate", true);
    try (var sql = session.getConnection().createStatement()) {
      sql.execute("UPDATE organization_employee SET manual_effective_date='2026-12-20' WHERE id=24");
      assertEquals(List.of(24L, 21L), employees(range));
      assertEquals(2, directory.findEmployeesWithDates(7L, range).size());
      sql.execute("""
          INSERT INTO pre_onboarding_batch_item VALUES
            (11,3,24,'UNCHANGED','2026-12-22'),(12,4,24,'UPDATED',NULL);
          """);
    }
    session.clearCache();
    assertEquals(List.of(21L), employees(range));
    assertEquals(1, directory.findEmployeesWithDates(7L, range).size());
    var after = Map.<String, Object>of("effectiveStart", DAY.plusDays(2), "includeEffectiveDate", true);
    assertEquals(List.of(24L), employees(after));
    assertEquals("2026-12-22", dashboard.rows(7, after).get(0).get("effectiveDate"));
    assertEquals("2026-12-22", directory.findEmployeesWithDates(7L, after).get(0).get("effectiveDate"));
  }

  @Test void sameDayFilterMatchesAcrossRostersLearningLogsAndWorkbook() throws Exception {
    try (var sql = session.getConnection().createStatement()) {
      sql.execute("INSERT INTO training_video VALUES(1,1)");
      sql.execute("INSERT INTO candidate_learning_session(id,employee_id,training_id) VALUES(1,21,1),(2,22,1)");
    }
    var mvc = MockMvcBuilders.standaloneSetup(new DashboardController(new DashboardService(dashboard)))
        .setControllerAdvice(new GlobalExceptionHandler())
        .defaultRequest(get("/").requestAttr("managementUserId", 7L)
            .param("effectiveStart", DAY.toString()).param("effectiveEnd", DAY.toString())).build();
    for (String tab : List.of("people", "pendingPeople", "learners", "incomplete", "logs")) {
      mvc.perform(get("/management/dashboard").param("tab", tab)).andExpect(status().isOk())
          .andExpect(jsonPath("$.data.total").value(1))
          .andExpect(jsonPath("$.data.rows[0].employeeId").value(21))
          .andExpect(jsonPath("$.data.rows[0].effectiveDate").value(DAY.toString()));
    }
    var export = mvc.perform(get("/management/dashboard/logs/export")).andExpect(status().isOk())
        .andReturn().getResponse().getContentAsByteArray();
    try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(export))) {
      var sheet = workbook.getSheetAt(0);
      assertEquals(1, sheet.getLastRowNum());
      int dateColumn = sheet.getRow(0).getLastCellNum() - 1;
      assertEquals("预计入职时间", sheet.getRow(0).getCell(dateColumn).getStringCellValue());
      assertEquals("A", sheet.getRow(1).getCell(0).getStringCellValue());
      assertEquals(DAY.toString(), sheet.getRow(1).getCell(dateColumn).getStringCellValue());
    }
  }

  @Test void exhaustedExamsGroupByEmployeeAfterFilteringAndKeepEveryEligibleSelectionKey() throws Exception {
    try (var sql = session.getConnection().createStatement()) {
      sql.execute("""
          UPDATE assessment_task SET allow_retake=TRUE,max_attempts=2 WHERE id=11;
          UPDATE organization_employee SET status='ACTIVE',email='b@example.org' WHERE id=22;
          INSERT INTO training VALUES (3,'丙',7,'PUBLISHED',NULL,NULL,13),(4,'丁',7,'PUBLISHED',NULL,NULL,14);
          INSERT INTO training_audience VALUES (3,22,'B','2',2,'行政'),(4,22,'B','2',2,'行政');
          INSERT INTO assessment_task VALUES
            (13,7,'不可重考',NULL,NULL,FALSE,NULL,'STARTED',FALSE,9),
            (14,7,'上限五次',NULL,NULL,TRUE,NULL,'STARTED',TRUE,5);
          -- 第二次考试关联新的参与记录。另一场关闭重考，实际只允许一次。
          INSERT INTO assessment_participant VALUES (3,11,22),(4,13,22),(5,14,22);
          INSERT INTO assessment_attempt(id,task_id,participant_id,status,score,total_score,passed,submitted_at) VALUES
            (3,11,3,'SUBMITTED',45,100,FALSE,'2026-12-22 13:00:00'),
            (4,13,4,'SUBMITTED',33,100,FALSE,'2026-12-22 12:00:00'),
            (5,14,5,'SUBMITTED',10,100,FALSE,'2026-12-23 09:00:00'),
            (6,14,5,'SUBMITTED',20,100,FALSE,'2026-12-23 10:00:00'),
            (7,14,5,'SUBMITTED',25,100,FALSE,'2026-12-23 11:00:00');
          """);
    }
    var service = new DashboardService(dashboard);
    var mailer = mock(TrainingReminderMailer.class);
    var mvc = MockMvcBuilders.standaloneSetup(new DashboardController(service),
            new OverdueRosterController(new RosterMailService(service, mailer)))
        .setControllerAdvice(new GlobalExceptionHandler())
        .defaultRequest(get("/").requestAttr("managementUserId", 7L)).build();
    String path = "/management/dashboard";
    mvc.perform(get(path)).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.overview.failedPeople").value(1))
        .andExpect(jsonPath("$.data.overview.failedExams").value(2))
        .andExpect(jsonPath("$.data.overview.examAssigned").value(4))
        .andExpect(jsonPath("$.data.overview.passRate").value(25.0));
    mvc.perform(get(path).param("tab", "failedExams")).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.total").value(1))
        .andExpect(jsonPath("$.data.rows[0].employeeId").value(22))
        .andExpect(jsonPath("$.data.rows[0].trainingId").value(1))
        .andExpect(jsonPath("$.data.rows[0].score").value(45))
        .andExpect(jsonPath("$.data.rows[0].attemptCount").value(2))
        .andExpect(jsonPath("$.data.rows[0].failedExamDetails.length()").value(2))
        .andExpect(jsonPath("$.data.rows[0].failedExamDetails[1].score").value(33))
        .andExpect(jsonPath("$.data.rows[0].failedExamDetails[1].maxAttempts").value(1));
    mvc.perform(get(path + "/failedExams/keys")).andExpect(status().isOk())
        .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.containsInAnyOrder("1-22", "3-22")));
    mvc.perform(get(path).param("tab", "failedExams").param("trainingId", "3")).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.rows[0].score").value(33))
        .andExpect(jsonPath("$.data.rows[0].failedExamDetails.length()").value(1));
    mvc.perform(get(path + "/failedExams/keys").param("effectiveStart", DAY.toString()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());

    var file = mvc.perform(get(path + "/failedExams/export")).andExpect(status().isOk())
        .andReturn().getResponse().getContentAsByteArray();
    try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(file))) {
      var summary = workbook.getSheet("考试未通过人员清单");
      assertEquals(1, summary.getLastRowNum());
      assertEquals(45, summary.getRow(1).getCell(4).getNumericCellValue());
      assertEquals(2, workbook.getSheet("未通过培训明细").getLastRowNum());
    }
    // 选中一人两场，只有已公布的那场可以通知学员。
    mvc.perform(post(path + "/failedExams/notify").contentType("application/json")
        .content("{\"records\":[\"1-22\",\"3-22\"]}")).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.sent").value(1))
        .andExpect(jsonPath("$.data.skippedUnpublished").value(1));
    verify(mailer).sendLearnerFailedExams(eq("b@example.org"), argThat(exams ->
        exams.size() == 1 && Long.valueOf(1).equals(exams.get(0).get("trainingId"))));
    verifyNoMoreInteractions(mailer);
  }

  @Test void expiredWithAttemptsLeftOrLatestUnresolvedOrPassedNeverEntersFailedRoster() throws Exception {
    try (var sql = session.getConnection().createStatement()) {
      sql.execute("""
          UPDATE assessment_task SET allow_retake=TRUE,max_attempts=2,end_at='2020-01-01' WHERE id=11;
          UPDATE assessment_attempt SET passed=FALSE,score=50 WHERE id=1;
          INSERT INTO training_audience VALUES (1,23,'C','3',1,'研发'),(1,24,'D','4',1,'研发');
          INSERT INTO assessment_participant VALUES (3,11,23),(4,11,24);
          INSERT INTO assessment_attempt(id,task_id,participant_id,status,score,total_score,passed) VALUES
            (3,11,1,'SUBMITTED',80,100,TRUE),
            (4,11,3,'SUBMITTED',30,100,FALSE),(5,11,3,'IN_PROGRESS',0,100,FALSE),
            (6,11,4,'SUBMITTED',25,100,FALSE),(7,11,4,'PENDING_REVIEW',0,100,FALSE);
          INSERT INTO candidate_learning_session(id,employee_id,training_id) VALUES(1,22,1);
          """);
    }
    var mvc = MockMvcBuilders.standaloneSetup(new DashboardController(new DashboardService(dashboard)))
        .defaultRequest(get("/").requestAttr("managementUserId", 7L)).build();
    mvc.perform(get("/management/dashboard").param("tab", "failedExams")).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.total").value(0))
        .andExpect(jsonPath("$.data.overview.failedPeople").value(0))
        .andExpect(jsonPath("$.data.overview.failedExams").value(0))
        .andExpect(jsonPath("$.data.overview.passed").value(1));
    mvc.perform(get("/management/dashboard").param("tab", "logs")).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.rows[0].employeeId").value(22))
        .andExpect(jsonPath("$.data.rows[0].examStatus").value("FAILED"))
        .andExpect(jsonPath("$.data.rows[0].score").value(30));
  }

  @Test void ranksBeforeFilteringAndKeepsThePushTimestampIndependent() {
    var range = Map.<String, Object>of("effectiveStart", DAY, "effectiveEnd", DAY);
    assertEquals(2, dashboard.trainings(7, Map.of()).size());
    assertEquals(List.of(1L), dashboard.trainings(7, range).stream().map(row -> row.get("id")).toList());
    assertEquals(List.of(21L), employees(range));
    assertEquals(List.of(21L), employees(Map.of("effectiveStart", DAY)));
    assertEquals(List.of(21L, 22L), employees(Map.of("effectiveEnd", DAY)));
    assertEquals(List.of(22L), employees(Map.of("effectiveEnd", DAY.minusDays(1))));
    assertTrue(employees(Map.of("effectiveStart", DAY.plusDays(1))).isEmpty());
    assertEquals(List.of(23L, 24L, 21L, 22L), employees(Map.of()));
    var latest = LocalDate.of(1970, 1, 13).atStartOfDay();
    var rows = dashboard.rows(7, Map.of("effectiveStart", DAY, "includePushTime", true));
    assertEquals(1, rows.size());
    assertEquals(21L, rows.get(0).get("employeeId"));
    assertEquals(latest.atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli(),
        ((Number) rows.get(0).get("pushedAt")).longValue());
    assertEquals(List.of(23L, 21L), employees(Map.of("inviteStart", latest)));
    assertEquals(List.of(21L), employees(Map.of("effectiveStart", DAY, "inviteStart", latest, "includePushTime", true)));
    assertTrue(employees(Map.of("effectiveStart", DAY, "inviteStart", latest.plusDays(1))).isEmpty());
  }

  @Test void trainingAndExamFiltersMustMatchTheSameEmployee() {
    var matching = Map.<String, Object>of("effectiveStart", DAY, "departmentId", 1L, "employeeId", 21L);
    var other = Map.<String, Object>of("effectiveStart", DAY, "departmentId", 2L, "employeeId", 22L);
    assertEquals(1, dashboard.trainings(7, matching).size());
    assertEquals(List.of(21L), employees(matching));
    assertTrue(employees(other).isEmpty());
    assertTrue(dashboard.trainings(7, Map.of("effectiveStart", DAY, "departmentId", 2L)).isEmpty());
    assertTrue(dashboard.trainings(7, other).isEmpty());
    assertEquals(1, history.count(7, matching));
    assertEquals(1L, history.list(7, matching, 0, 10).get(0).attemptId());
    assertEquals(0, history.count(7, other));
    assertTrue(history.list(7, other, 0, 10).isEmpty());
  }
}
