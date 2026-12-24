package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;

import com.aiquestion.repository.NotificationRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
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
  private static SqlSessionFactory mapperFactory() throws Exception {
    var db = new JdbcDataSource();
    db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=FALSE;TIME ZONE=Asia/Shanghai");
    var config = new Configuration(new Environment("local", new JdbcTransactionFactory(), db));
    config.setLocalCacheScope(LocalCacheScope.STATEMENT);
    try (var stream = NotificationTodayTest.class.getResourceAsStream("/mapper/NotificationRepository.xml")) {
      new XMLMapperBuilder(stream, config, "NotificationRepository.xml", config.getSqlFragments()).parse();
    }
    return new SqlSessionFactoryBuilder().build(config);
  }

  private static void seed(Statement sql) throws Exception {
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
  }

  @Test void oneBeijingDayHasOneNotificationAndOnlyTheDisplayedBatchesAreRead() throws Exception {
    try (var session = mapperFactory().openSession(true);
         var sql = session.getConnection().createStatement()) {
      seed(sql);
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

  @Test void historySurvivesMidnightAndOnlyNewBatchesMakeAReadDayUnreadAgain() throws Exception {
    try (var session = mapperFactory().openSession(true);
         var sql = session.getConnection().createStatement()) {
      seed(sql);
      var clock = Clock.fixed(Instant.parse("2026-12-24T16:00:00Z"), ZoneOffset.UTC);
      var service = new NotificationService(session.getMapper(NotificationRepository.class), clock);
      var history = service.daily(7, 12, 1, 10);
      var day = LocalDate.of(2026, 12, 24);
      assertEquals(day.plusDays(1), history.today());
      assertEquals(2, history.total());
      assertEquals(2, history.unreadCount());
      assertEquals(3, history.unreadBatchCount());
      assertEquals(2, service.dailyUnreadCount(7, 12).unreadCount());
      var latest = history.rows().get(0);
      assertEquals(day, latest.date());
      assertEquals(new NotificationRepository.Summary(10, 4, 2, 3, 1, clock.instant().minusMillis(1)), latest.summary());
      assertEquals(List.of("2", "9007199254740993"), latest.unreadIds());
      assertEquals(day.minusDays(1), history.rows().get(1).date());
      assertEquals(List.of("1"), history.rows().get(1).unreadIds());

      var ids = List.of(1L, 2L, 9007199254740993L, 4L, 5L);
      assertEquals(1, service.markDailyRead(7, 12, day, ids).unreadCount());
      assertEquals(List.of("1"), service.unreadIds(7, 12));
      assertEquals(1, service.dailyUnreadCount(8, 12).unreadCount());
      assertEquals(2, service.dailyUnreadCount(7, 13).unreadCount());
      var read = service.daily(7, 12, 1, 10).rows().get(0);
      assertEquals(latest.summary(), read.summary());
      assertTrue(read.unreadIds().isEmpty());

      sql.execute("UPDATE pre_onboarding_batch SET status='FAILED' WHERE id=4");
      var retry = latest.unreadIds().stream().map(Long::valueOf).toList();
      assertEquals(2, service.markDailyRead(7, 12, day, retry).unreadCount());
      var refreshed = service.daily(7, 12, 1, 10);
      assertEquals(2, refreshed.total());
      assertEquals(12, refreshed.rows().get(0).summary().total());
      assertEquals(List.of("4"), refreshed.rows().get(0).unreadIds());
    }
  }

  @Test void aLateCompletionOnAnotherPageChangesBatchCountEvenWhenUnreadCountsAndMaxIdStayTheSame() throws Exception {
    try (var session = mapperFactory().openSession(true);
         var sql = session.getConnection().createStatement()) {
      seed(sql);
      var service = new NotificationService(session.getMapper(NotificationRepository.class));
      var page = service.daily(7, 12, 2, 1);
      var original = service.dailyUnreadIds(7, 12);
      assertEquals(3, page.batchCount());
      assertEquals(page.batchCount(), original.batchCount());
      assertEquals(List.of("1", "2", "9007199254740993"), original.ids());

      // 第二页仍是批次 1。第一页的批次 2 已读，先前仍在处理的批次 4 又完成了。
      service.markRead(7, 12, 2);
      assertEquals(original.batchCount(), service.dailyUnreadIds(7, 12).batchCount());
      sql.execute("UPDATE pre_onboarding_batch SET status='FAILED' WHERE id=4");
      var refreshed = service.daily(7, 12, 2, 1);
      var changed = service.dailyUnreadIds(7, 12);
      assertEquals(page.rows(), refreshed.rows());
      assertEquals(page.unreadCount(), refreshed.unreadCount());
      assertEquals(page.unreadBatchCount(), refreshed.unreadBatchCount());
      assertEquals(4, changed.batchCount());
      assertEquals(changed.batchCount(), refreshed.batchCount());
      assertEquals(List.of("1", "4", "9007199254740993"), changed.ids());

      service.markDailyRead(7, 12, null, original.ids().stream().map(Long::valueOf).toList());
      assertEquals(new NotificationService.UnreadSnapshot(4, List.of("4")), service.dailyUnreadIds(7, 12));
    }
  }

  @Test void paginationAndMarkAllUseWholeDaysAndTheOriginalUnreadSnapshot() throws Exception {
    try (var session = mapperFactory().openSession(true);
         var sql = session.getConnection().createStatement()) {
      seed(sql);
      var service = new NotificationService(session.getMapper(NotificationRepository.class),
          Clock.fixed(Instant.parse("2026-12-24T15:59:59.999Z"), ZoneOffset.UTC));
      var empty = service.daily(9, 12, 1, 10);
      assertTrue(empty.rows().isEmpty());
      assertEquals(0, empty.total());
      assertEquals(0, empty.unreadCount());
      assertEquals(0, empty.batchCount());
      assertEquals(0, empty.unreadBatchCount());
      assertEquals(new NotificationService.UnreadSnapshot(0, List.of()), service.dailyUnreadIds(9, 12));

      // 以两天为间隔再添加 9 天，第 10 行（12 月 7 日）有两个批次。
      sql.execute("""
          INSERT INTO pre_onboarding_batch
          SELECT X+10, 7, CONCAT('batch-', X), 'COMPLETED', DATEADD(DAY, -2*X, DATE '2026-12-23'), 1, 1, 0, 0, 0
          FROM SYSTEM_RANGE(1, 9)
          """);
      sql.execute("INSERT INTO pre_onboarding_batch VALUES (20,7,'F','COMPLETED','2026-12-07 12:00:00',3,3,0,0,0)");
      var first = service.daily(7, 12, 1, 10);
      assertEquals(11, first.total());
      assertEquals(11, first.unreadCount());
      assertEquals(13, first.unreadBatchCount());
      assertEquals(10, first.rows().size());
      assertEquals(LocalDate.of(2026, 12, 7), first.rows().get(9).date());
      assertEquals(4, first.rows().get(9).summary().total());
      assertEquals(List.of("18", "20"), first.rows().get(9).unreadIds());
      var second = service.daily(7, 12, 2, 10);
      assertEquals(11, second.unreadCount());
      assertEquals(1, second.rows().size());
      assertEquals(LocalDate.of(2026, 12, 5), second.rows().get(0).date());
      assertEquals(List.of("19"), second.rows().get(0).unreadIds());

      var all = service.unreadIds(7, 12).stream().map(Long::valueOf).toList();
      assertEquals(0, service.markDailyRead(7, 12, null, all).unreadCount());
      assertTrue(service.daily(7, 12, 2, 10).rows().get(0).unreadIds().isEmpty());
      sql.execute("INSERT INTO pre_onboarding_batch VALUES (21,7,'G','COMPLETED','2026-12-24 18:00:00',2,2,0,0,0)");
      assertEquals(1, service.markDailyRead(7, 12, null, all).unreadCount());
      assertEquals(List.of("21"), service.unreadIds(7, 12));
    }
  }
}
