package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import com.aiquestion.common.BusinessException;
import com.aiquestion.repository.EffectiveDateBackfillRepository;
import com.aiquestion.repository.TrainingEligibilityRepository;
import com.aiquestion.service.EffectiveDateBackfillService.Entry;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

class EffectiveDateBackfillTest {
  private Connection connection;
  private JdbcTemplate jdbc;
  private EffectiveDateBackfillService service;

  @BeforeEach void setup() throws Exception {
    var db = new JdbcDataSource();
    db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=FALSE;TIME ZONE=Asia/Shanghai");
    connection = db.getConnection();
    jdbc = new JdbcTemplate(db);
    jdbc.execute("""
        CREATE TABLE organization_department(id BIGINT PRIMARY KEY,name VARCHAR,created_by BIGINT);
        CREATE TABLE organization_employee(id BIGINT PRIMARY KEY,created_by BIGINT,department_id BIGINT,
          name VARCHAR,phone VARCHAR);
        CREATE TABLE pre_onboarding_batch(id BIGINT PRIMARY KEY,enterprise_id BIGINT,status VARCHAR,created_at TIMESTAMP);
        CREATE TABLE pre_onboarding_batch_item(id BIGINT PRIMARY KEY,batch_id BIGINT,employee_id BIGINT,
          result VARCHAR,effective_date DATE);
        INSERT INTO organization_department VALUES(1,'示例部门',7),(2,'其他企业',8);
        INSERT INTO pre_onboarding_batch VALUES
          (1,7,'PARTIAL','2026-12-01'),(2,7,'COMPLETED','2026-12-02'),(3,8,'COMPLETED','2026-12-03');
        INSERT INTO pre_onboarding_batch_item VALUES
          (1,1,11,'FAILED','2026-12-12'),(2,2,11,'CREATED',NULL),(3,3,11,'CREATED','2026-12-13'),
          (4,1,13,'UNCHANGED','2026-12-14'),(5,2,13,'UPDATED',NULL);
        """);
    new ResourceDatabasePopulator(new ClassPathResource("db/migration/V79__employee_effective_date_backfill.sql"))
        .populate(connection);
    for (int id = 11; id <= 17; id++) {
      jdbc.update("INSERT INTO organization_employee(id,created_by,department_id,name,phone) VALUES(?,?,?,?,?)",
          id, id == 17 ? 8 : 7, id == 17 ? 2 : 1, "样例" + id, "139000000" + id);
    }
    jdbc.update("UPDATE organization_employee SET manual_effective_date='2026-12-15' WHERE id=14");

    var factory = new SqlSessionFactoryBean();
    factory.setDataSource(db);
    factory.setMapperLocations(new ClassPathResource("mapper/DashboardRepository.xml"),
        new ClassPathResource("mapper/EffectiveDateBackfillRepository.xml"));
    var repo = new SqlSessionTemplate(factory.getObject()).getMapper(EffectiveDateBackfillRepository.class);
    var transaction = new TransactionInterceptor();
    transaction.setTransactionManager(new DataSourceTransactionManager(db));
    transaction.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
    var proxy = new ProxyFactory(new EffectiveDateBackfillService(repo,
        mock(TrainingEligibilityRepository.class), new ObjectMapper().findAndRegisterModules()));
    proxy.addAdvice(transaction);
    service = (EffectiveDateBackfillService) proxy.getProxy();
  }

  @AfterEach void close() throws Exception { connection.close(); }

  private static Entry entry(int id) {
    return new Entry("样例" + id, "139000000" + id, "2028-02-29");
  }

  private LocalDate date(int id) {
    return jdbc.queryForObject("SELECT manual_effective_date FROM organization_employee WHERE id=?", LocalDate.class, id);
  }

  @Test void onlyFillsMatchingMissingDatesAndReplaysExactlyOnce() {
    var preview = service.preview(7, List.of(
        new Entry("样例12", "13900000012", "2027-01-01"), entry(11), entry(13), entry(14),
        new Entry("错误姓名", "13900000015", "2027-01-02"), entry(16),
        new Entry("样例16", "13900000016", "2027-01-03"), entry(17), entry(18)));
    assertNotNull(preview.id());
    assertEquals(2, preview.ready());
    assertEquals(7, preview.skipped());
    assertEquals(List.of("READY", "READY", "EXISTS", "EXISTS", "MISMATCH", "DUPLICATE",
        "DUPLICATE", "MISSING", "MISSING"), preview.rows().stream().map(row -> row.status()).toList());
    assertEquals("2026-12-14", preview.rows().get(2).currentDate());
    assertEquals("2026-12-15", preview.rows().get(3).currentDate());
    assertNull(preview.rows().get(7).employeeId());
    assertNull(preview.rows().get(7).departmentName());
    assertNull(date(11));
    assertNull(date(12));
    assertThrows(BusinessException.class, () -> service.execute(8, preview.id()));

    var result = service.execute(7, preview.id());
    assertEquals(2, result.updated());
    assertEquals(7, result.skipped());
    assertEquals(result, service.execute(7, preview.id()));
    assertThrows(BusinessException.class, () -> service.execute(8, preview.id()));
    assertEquals(LocalDate.of(2028, 2, 29), date(11));
    assertEquals(LocalDate.of(2027, 1, 1), date(12));
    assertEquals(LocalDate.of(2026, 12, 15), date(14));
    for (int id : List.of(13, 15, 16, 17)) assertNull(date(id));
    assertEquals(5, jdbc.queryForObject("SELECT COUNT(*) FROM pre_onboarding_batch_item", Integer.class));
    assertEquals(1, jdbc.queryForObject("""
        SELECT COUNT(*) FROM employee_effective_date_backfill
        WHERE owner_id=7 AND id=? AND applied_at IS NOT NULL
        """, Integer.class, preview.id()));
  }

  @Test void entirelySkippedRosterHasNoExecutablePlan() {
    var preview = service.preview(7, List.of(entry(13), entry(14), entry(17)));
    assertEquals(0, preview.ready());
    assertEquals(3, preview.skipped());
    assertNull(preview.id());
    assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM employee_effective_date_backfill", Integer.class));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "UPDATE organization_employee SET name='变更后姓名' WHERE id=12",
      "UPDATE organization_employee SET phone='13900000099' WHERE id=12",
      "UPDATE organization_employee SET manual_effective_date='2027-01-03' WHERE id=12",
      "INSERT INTO pre_onboarding_batch_item VALUES (6,2,12,'UPDATED','2027-01-03')",
      "DELETE FROM organization_employee WHERE id=12"
  })
  void changedSecondLearnerInvalidatesTheEntirePlan(String change) {
    var preview = service.preview(7, List.of(entry(11), entry(12)));
    assertEquals(2, preview.ready());
    jdbc.update(change);
    var before = jdbc.queryForList("SELECT * FROM organization_employee ORDER BY id");
    assertThrows(BusinessException.class, () -> service.execute(7, preview.id()));
    assertEquals(before, jdbc.queryForList("SELECT * FROM organization_employee ORDER BY id"));
    assertNull(jdbc.queryForObject("SELECT applied_at FROM employee_effective_date_backfill WHERE id=?",
        Object.class, preview.id()));
  }

  @Test void expiredPreviewCannotWrite() {
    var preview = service.preview(7, List.of(entry(11)));
    jdbc.update("UPDATE employee_effective_date_backfill SET expires_at=0 WHERE id=?", preview.id());
    assertThrows(BusinessException.class, () -> service.execute(7, preview.id()));
    assertNull(date(11));
  }

  @Test void receiptFailureRollsBackAllDatesAndLeavesThePlanRetryable() {
    var preview = service.preview(7, List.of(entry(11), entry(12)));
    jdbc.execute("ALTER TABLE employee_effective_date_backfill ADD CONSTRAINT reject_receipt CHECK (applied_at IS NULL)");
    assertThrows(DataIntegrityViolationException.class, () -> service.execute(7, preview.id()));
    assertNull(date(11));
    assertNull(date(12));
    jdbc.execute("ALTER TABLE employee_effective_date_backfill DROP CONSTRAINT reject_receipt");
    assertEquals(2, service.execute(7, preview.id()).updated());
  }

  @Test void invalidDatesOrMissingPhoneRejectTheInputBeforeCreatingAnyPlan() {
    assertThrows(BusinessException.class, () -> service.preview(7, List.of()));
    assertThrows(BusinessException.class, () -> service.preview(7, java.util.Collections.nCopies(101, entry(11))));
    for (String invalid : List.of("2027-02-29", "2027-04-31", "2027-13-01", "2027/01/01", "")) {
      assertThrows(BusinessException.class, () -> service.preview(7,
          List.of(entry(11), new Entry("样例12", "13900000012", invalid))), invalid);
    }
    assertThrows(BusinessException.class, () -> service.preview(7,
        List.of(entry(11), new Entry("样例12", "", "2027-01-01"))));
    assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM employee_effective_date_backfill", Integer.class));
    assertNull(date(11));
  }
}
