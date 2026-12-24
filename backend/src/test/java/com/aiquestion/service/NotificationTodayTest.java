package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;

import com.aiquestion.repository.NotificationRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

class NotificationTodayTest {
  @Test void oneBeijingDayHasOneNotificationAndOnlyTheDisplayedBatchesAreRead() throws Exception {
    var db = new JdbcDataSource();
    db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=FALSE;TIME ZONE=Asia/Shanghai");
    var config = new Configuration(new Environment("local", new JdbcTransactionFactory(), db));
    config.setLocalCacheScope(LocalCacheScope.STATEMENT);
    try (var stream = getClass().getResourceAsStream("/mapper/NotificationRepository.xml")) {
      new XMLMapperBuilder(stream, config, "NotificationRepository.xml", config.getSqlFragments()).parse();
    }
    try (var session = new SqlSessionFactoryBuilder().build(config).openSession(true);
         var sql = session.getConnection().createStatement()) {
      sql.execute("""
          CREATE TABLE pre_onboarding_batch (
            id BIGINT PRIMARY KEY, enterprise_id BIGINT, batch_code VARCHAR(30), status VARCHAR(20),
            created_at TIMESTAMP(3), total_count INT, created_count INT, updated_count INT,
            unchanged_count INT, failed_count INT
          )
          """);
      sql.execute(Files.readString(Path.of("src/main/resources/db/migration/V77__pre_onboarding_batch_read.sql")));
      sql.execute("""
          INSERT INTO pre_onboarding_batch VALUES
            (1, 7, 'A', 'COMPLETED',  '2026-12-23 23:59:59.999', 1, 1, 0, 0, 0),
            (2, 7, 'B', 'COMPLETED',  '2026-12-24 00:00:00',     3, 3, 0, 0, 0),
            (9007199254740993, 7, 'C', 'PARTIAL', '2026-12-24 23:59:59.999', 7, 1, 2, 3, 1),
            (4, 7, 'D', 'PROCESSING', '2026-12-24 14:00:00',     2, 0, 0, 0, 2),
            (5, 8, 'E', 'COMPLETED',  '2026-12-24 13:00:00',     1, 1, 0, 0, 0)
          """);
      var repo = session.getMapper(NotificationRepository.class);
      var last = Instant.parse("2026-12-24T15:59:59.999Z");
      var service = new NotificationService(repo, Clock.fixed(last, ZoneOffset.UTC));
      var today = service.today(7, 12);
      assertEquals(1, today.unreadCount());
      assertEquals(List.of("2", "9007199254740993"), today.unreadIds());
      assertEquals(10, today.summary().total());
      assertEquals(4, today.summary().created());
      assertEquals(2, today.summary().updated());
      assertEquals(3, today.summary().unchanged());
      assertEquals(1, today.summary().failed());
      assertEquals(last, today.summary().pushedAt());

      assertEquals(0, service.markTodayRead(7, 12, List.of(1L, 2L, 9007199254740993L, 4L, 5L)).unreadCount());
      assertEquals(List.of("1"), service.unreadIds(7, 12));
      assertEquals(1, service.todayUnreadCount(8, 12).unreadCount());
      assertEquals(1, service.todayUnreadCount(7, 13).unreadCount());
      assertEquals(0, service.today(7, 12).unreadCount());
      assertEquals(today.summary(), service.today(7, 12).summary());

      sql.execute("UPDATE pre_onboarding_batch SET status='FAILED' WHERE id=4");
      var snapshot = today.unreadIds().stream().map(Long::valueOf).toList();
      assertEquals(1, service.markTodayRead(7, 12, snapshot).unreadCount());
      assertEquals(List.of("4"), service.today(7, 12).unreadIds());
      assertEquals(12, service.today(7, 12).summary().total());

      var tomorrow = new NotificationService(repo, Clock.fixed(last.plusMillis(1), ZoneOffset.UTC));
      assertNull(tomorrow.today(7, 12).summary());
      assertEquals(0, tomorrow.todayUnreadCount(7, 12).unreadCount());
      sql.execute("INSERT INTO pre_onboarding_batch VALUES (6,7,'F','COMPLETED','2026-12-25 00:00:00',1,1,0,0,0)");
      assertEquals(List.of("6"), tomorrow.today(7, 12).unreadIds());
      assertEquals(1, tomorrow.markTodayRead(7, 12, List.of(4L)).unreadCount());
      assertEquals(List.of("4"), service.today(7, 12).unreadIds());
    }
  }
}
