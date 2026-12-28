package com.aiquestion.repository;

import static org.junit.jupiter.api.Assertions.*;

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
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DashboardEffectiveDateTest {
  private static final LocalDate DAY = LocalDate.of(2026, 12, 20);
  private SqlSession session;
  private DashboardRepository dashboard;
  private DashboardExamHistoryRepository history;

  @BeforeEach void setup() throws Exception {
    var db = new JdbcDataSource();
    db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=FALSE;TIME ZONE=Asia/Shanghai");
    var config = new Configuration(new Environment("test", new JdbcTransactionFactory(), db));
    for (String file : List.of("DashboardRepository.xml", "DashboardExamHistoryRepository.xml")) {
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
          CREATE TABLE training_video_exemption(video_id BIGINT,employee_id BIGINT);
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
            paper_id BIGINT,show_result_immediately BOOLEAN);
          CREATE TABLE test_paper(id BIGINT,created_by BIGINT,pass_score INT);
          CREATE TABLE assessment_participant(id BIGINT,task_id BIGINT,employee_id BIGINT);
          CREATE TABLE assessment_attempt(id BIGINT,task_id BIGINT,participant_id BIGINT,status VARCHAR,score INT,
            total_score INT,passed BOOLEAN,submitted_at TIMESTAMP,reviewed_at TIMESTAMP,started_at TIMESTAMP);
          INSERT INTO training VALUES (1,'甲',7,'PUBLISHED',NULL,NULL,11),(2,'乙',7,'PUBLISHED',NULL,NULL,NULL);
          INSERT INTO training_audience VALUES
            (1,21,'A','1',1,'研发'),(1,22,'B','2',2,'行政'),(2,23,'C','3',1,'研发'),(2,24,'D','4',1,'研发');
          INSERT INTO assessment_task VALUES (11,7,'考试',NULL,NULL,TRUE);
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

  private List<Long> employees(Map<String, Object> filters) {
    return dashboard.rows(7, filters).stream().map(row -> (Long) row.get("employeeId")).toList();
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
