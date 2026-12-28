package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.GlobalExceptionHandler;
import com.aiquestion.controller.DashboardExamHistoryController;
import com.aiquestion.repository.DashboardExamHistoryRepository;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class DashboardExamHistoryTest {
  private SqlSession session;
  private DashboardExamHistoryService service;
  private final LocalDate day = LocalDate.of(2026, 12, 23);

  @BeforeEach void setup() throws Exception {
    var db = new JdbcDataSource();
    db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=FALSE;TIME ZONE=Asia/Shanghai");
    var config = new Configuration(new Environment("local", new JdbcTransactionFactory(), db));
    for (String file : List.of("DashboardExamHistoryRepository.xml", "DashboardRepository.xml")) {
      try (var stream = getClass().getResourceAsStream("/mapper/" + file)) {
        new XMLMapperBuilder(stream, config, file, config.getSqlFragments()).parse();
      }
    }
    session = new SqlSessionFactoryBuilder().build(config).openSession(true);
    service = new DashboardExamHistoryService(session.getMapper(DashboardExamHistoryRepository.class));
    try (var sql = session.getConnection().createStatement()) {
      sql.execute("""
          CREATE TABLE training(id INT, name VARCHAR, assessment_id INT, created_by INT,
            publication_status VARCHAR, category VARCHAR, start_at TIMESTAMP, created_at TIMESTAMP);
          CREATE TABLE training_audience(training_id INT, employee_id INT, department_id INT);
          CREATE TABLE assessment_task(id INT, name VARCHAR, created_by INT, paper_id INT, show_result_immediately BOOLEAN);
          CREATE TABLE test_paper(id INT, created_by INT, pass_score INT);
          CREATE TABLE assessment_participant(id INT, task_id INT, employee_id INT);
          CREATE TABLE assessment_attempt(id INT, task_id INT, participant_id INT, status VARCHAR, score INT,
            total_score INT, passed BOOLEAN, started_at TIMESTAMP, submitted_at TIMESTAMP);
          CREATE TABLE pre_onboarding_batch(id INT, enterprise_id INT, status VARCHAR, created_at TIMESTAMP);
          CREATE TABLE pre_onboarding_batch_item(batch_id INT, employee_id INT, result VARCHAR);
          INSERT INTO training VALUES
            (1,'培训甲',11,7,'PUBLISHED','培训','2026-12-23 23:59:59',NULL),
            (2,'培训乙',12,7,'PUBLISHED','安全',NULL,'2026-12-24 00:00:00'),
            (3,'草稿',11,7,'DRAFT','培训',NULL,NULL),
            (4,'其他企业',13,8,'PUBLISHED','培训',NULL,NULL);
          INSERT INTO training_audience VALUES (1,21,2),(1,22,2),(2,21,3),(3,21,2),(4,21,2);
          INSERT INTO assessment_task VALUES (11,'考试甲',7,1,FALSE),(12,'考试乙',7,1,TRUE),(13,'考试丙',8,2,TRUE);
          INSERT INTO test_paper VALUES (1,7,60),(2,8,80);
          INSERT INTO assessment_participant VALUES (1,11,21),(2,11,21),(3,11,22),(4,12,21),(5,13,21);
          INSERT INTO assessment_attempt
            SELECT X,11,CASE WHEN X<6 THEN 1 ELSE 2 END,'SUBMITTED',X,100,FALSE,
              '2026-12-23 14:00:00','2026-12-23 14:15:00' FROM SYSTEM_RANGE(1,10);
          INSERT INTO assessment_attempt VALUES
            (11,11,2,'SUBMITTED',88,100,TRUE,'2026-12-23 15:00:00','2026-12-23 15:30:00'),
            (12,11,3,'SUBMITTED',99,100,TRUE,NULL,NULL),
            (13,12,4,'PENDING_REVIEW',40,100,FALSE,NULL,NULL),
            (14,13,5,'SUBMITTED',80,100,TRUE,NULL,NULL);
          INSERT INTO pre_onboarding_batch VALUES (1,7,'PARTIAL','2026-12-23 23:59:59'),(2,7,'COMPLETED','2026-12-23 18:00:00');
          INSERT INTO pre_onboarding_batch_item VALUES (1,21,'CREATED'),(1,22,'FAILED'),(2,21,'UPDATED');
          """);
    }
  }

  @AfterEach void close() {
    session.close();
  }

  @Test void includesEarlierRetakesAcrossParticipantsAndKeepsOrdinalsAcrossPages() {
    var first = service.history(7,21,null,null,null,null,null,null,null,1,10);
    assertEquals(12, first.total());
    assertEquals(10, first.rows().size());
    var pending = first.rows().get(0);
    assertEquals("PENDING_REVIEW", pending.examStatus());
    assertNull(pending.score());
    assertEquals(1, pending.attemptNo());
    assertTrue(pending.latest());
    var pass = first.rows().get(1);
    assertEquals("PASSED", pass.examStatus());
    assertEquals(11, pass.attemptNo());
    assertTrue(pass.latest());
    assertEquals(88, pass.score().intValue());
    assertEquals(60, pass.passScore().intValue());
    assertFalse(pass.resultVisible());
    assertEquals("2026-12-23T07:30:00Z", pass.submittedAt().toString());
    var last = service.history(7,21,null,null,null,null,null,null,null,10,10);
    assertEquals(2, last.page());
    assertEquals(2, last.rows().size());
    assertEquals(2, last.rows().get(0).attemptNo());
    assertFalse(last.rows().get(0).latest());
    assertEquals("FAILED", last.rows().get(0).examStatus());
  }

  @Test void respectsEnterpriseAndAllDashboardFiltersWithoutDuplicatePushRows() {
    assertEquals(11, service.history(7,21,day,day,day,day,1L,2L,"培训",1,20).total());
    assertEquals(1, service.history(7,21,day.plusDays(1),null,null,null,null,null,null,1,10).total());
    assertEquals(1, service.history(7,21,null,null,null,null,null,3L,null,1,10).total());
    assertEquals(1, service.history(7,21,null,null,null,null,null,null,"安全",1,10).total());
    assertEquals(0, service.history(7,21,null,null,null,null,4L,null,null,1,10).total());
    assertEquals(0, service.history(7,22,null,null,day,day,null,null,null,1,10).total());
    assertEquals(0, service.history(7,21,null,null,day.plusDays(1),null,null,null,null,1,10).total());
    assertThrows(BusinessException.class, () -> service.history(7,0,null,null,null,null,null,null,null,1,10));
    assertThrows(BusinessException.class, () -> service.history(7,21,null,null,null,null,null,null,null,1,500));
    assertThrows(BusinessException.class, () -> service.history(7,21,day.plusDays(1),day,null,null,null,null,null,1,10));
  }

  @Test void endpointUsesAuthenticatedEnterpriseAndRequiresOneEmployee() throws Exception {
    var mvc = MockMvcBuilders.standaloneSetup(new DashboardExamHistoryController(service))
        .setControllerAdvice(new GlobalExceptionHandler()).build();
    String url = "/management/dashboard/exam-history";
    mvc.perform(get(url).param("employeeId", "21")).andExpect(status().isUnauthorized());
    mvc.perform(get(url).requestAttr("managementUserId", 7L)).andExpect(status().isBadRequest());
    mvc.perform(get(url).requestAttr("managementUserId", 7L).param("employeeId", "21")
            .param("owner", "8").param("inviteEnd", day.toString()).param("trainingId", "1"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.total").value(11))
        .andExpect(jsonPath("$.data.rows[0].attemptNo").value(11))
        .andExpect(jsonPath("$.data.rows[0].examStatus").value("PASSED"))
        .andExpect(jsonPath("$.data.rows[0].submittedAt").value("2026-12-23T07:30:00Z"));
  }
}
