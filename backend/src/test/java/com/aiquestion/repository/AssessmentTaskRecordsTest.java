package com.aiquestion.repository;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.UUID;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

class AssessmentTaskRecordsTest {
  @Test void latestDepartmentPerEmployeeAndTaskDoesNotChangeRetakeSelection() throws Exception {
    var db = new JdbcDataSource();
    db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=FALSE");
    var config = new Configuration(new Environment("test", new JdbcTransactionFactory(), db));
    String resource = "/mapper/AssessmentTaskMapper.xml";
    try (var stream = getClass().getResourceAsStream(resource)) {
      new XMLMapperBuilder(stream, config, resource, config.getSqlFragments()).parse();
    }
    try (var session = new SqlSessionFactoryBuilder().build(config).openSession(true);
         var sql = session.getConnection().createStatement()) {
      sql.execute("""
          CREATE TABLE assessment_task(id BIGINT PRIMARY KEY, paper_id BIGINT);
          CREATE TABLE test_paper(id BIGINT PRIMARY KEY, name VARCHAR);
          CREATE TABLE training(id BIGINT PRIMARY KEY, assessment_id BIGINT);
          CREATE TABLE training_audience(training_id BIGINT, employee_id BIGINT, department_id BIGINT,
            department_name VARCHAR, PRIMARY KEY(training_id, employee_id));
          CREATE TABLE assessment_participant(id BIGINT PRIMARY KEY, employee_id BIGINT, candidate_name VARCHAR, phone VARCHAR);
          CREATE TABLE assessment_attempt(id BIGINT PRIMARY KEY, participant_id BIGINT, task_id BIGINT,
            attempt_no INT, status VARCHAR, score INT, total_score INT, passed BOOLEAN, started_at TIMESTAMP, submitted_at TIMESTAMP);
          INSERT INTO assessment_task VALUES (1,1),(2,1);
          INSERT INTO test_paper VALUES (1,'试卷');
          INSERT INTO training VALUES (10,1),(20,1),(30,2);
          INSERT INTO training_audience VALUES (10,7,9,'旧部门'),(20,7,2,'新部门'),(10,8,3,'其他部门'),(30,7,4,'另一考试');
          INSERT INTO assessment_participant VALUES (1,7,'甲',NULL),(2,8,'乙',NULL),(3,9,'丙',NULL);
          INSERT INTO assessment_attempt(id,participant_id,task_id,attempt_no,status) VALUES
            (1,1,1,1,'SUBMITTED'),(2,1,1,2,'PENDING_REVIEW'),(3,2,1,1,'SUBMITTED'),(4,3,1,1,'SUBMITTED');
          """);
      var mapper = session.getMapper(AssessmentTaskRepository.class);
      var all = mapper.records(1L, true);
      assertEquals(List.of(1L, 2L, 3L, 4L), all.stream().map(row -> row.get("id")).toList());
      assertEquals("VOID", all.get(0).get("status"));
      assertEquals(2L, all.get(0).get("departmentId"));
      assertEquals("新部门", all.get(1).get("departmentName"));
      assertEquals("其他部门", all.get(2).get("departmentName"));
      assertNull(all.get(3).get("departmentId"));

      var current = mapper.records(1L, false);
      assertEquals(List.of(4L, 3L, 2L), current.stream().map(row -> row.get("id")).toList());
      assertEquals("PENDING_REVIEW", current.get(2).get("status"));
    }
  }
}
