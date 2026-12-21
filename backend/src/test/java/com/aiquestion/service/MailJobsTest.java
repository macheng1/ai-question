package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.aiquestion.common.BusinessException;
import com.aiquestion.integration.TrainingReminderMailer;
import com.aiquestion.repository.AccountRepository;
import com.aiquestion.repository.MailJobRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.mybatis.spring.SqlSessionTemplate;

class MailJobsTest {
  private MailJobRepository repo;
  private final String id = UUID.randomUUID().toString();

  @BeforeEach void setup() throws Exception {
    var db = new JdbcDataSource();
    db.setURL("jdbc:h2:mem:" + id + ";MODE=MySQL;DATABASE_TO_UPPER=FALSE;DB_CLOSE_DELAY=-1");
    try (var con = db.getConnection(); var stmt = con.createStatement()) {
      stmt.execute(Files.readString(Path.of("src/main/resources/db/migration/V76__training_mail_job.sql")));
    }
    var config = new Configuration(new Environment("local", new JdbcTransactionFactory(), db));
    try (var stream = Files.newInputStream(Path.of("src/main/resources/mapper/MailJobRepository.xml"))) {
      new XMLMapperBuilder(stream, config, "MailJobRepository.xml", config.getSqlFragments()).parse();
    }
    repo = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config)).getMapper(MailJobRepository.class);
  }

  @Test void activeBatchSurvivesSixHoursAndLosesItsLockOnlyAfterInactivity() {
    long hour = TimeUnit.HOURS.toMillis(1);
    var clock = new java.util.concurrent.atomic.AtomicLong(1);
    var jobs = new MailJobs(repo,null,null,null,null,null);
    repo.enqueue(7,id,id,"","{}","key",1);
    assertEquals(1,repo.claim(7,id,1));
    var beat = jobs.heartbeat(7,id,clock::get);
    for (int i=1; i<=8; i++) {
      clock.addAndGet(hour);
      beat.run();
      assertEquals(0,repo.interruptStale(clock.get(),clock.get()-6*hour));
    }
    assertEquals("RUNNING",repo.status(7,id).get("state"));
    assertThrows(org.springframework.dao.DuplicateKeyException.class,
        () -> repo.enqueue(7,UUID.randomUUID().toString(),id,"","{}","key",clock.get()));
    clock.addAndGet(6*hour);
    assertEquals(0,repo.interruptStale(clock.get(),clock.get()-6*hour));
    clock.incrementAndGet();
    assertEquals(1,repo.interruptStale(clock.get(),clock.get()-6*hour));
    assertThrows(IllegalStateException.class,beat::run);
    assertEquals("UNKNOWN",repo.status(7,id).get("state"));
    assertNull(repo.next());
    jobs.stop();
  }

  @Test void atomicClaimAndNoReplayAfterInterruption() {
    repo.enqueue(7,id,id,"","{}","key",1);
    assertEquals(0,repo.claim(9,id,2));
    assertEquals(1,repo.claim(7,id,2));
    assertEquals(0,repo.claim(7,id,2));
    assertEquals(1,repo.interruptStale(10,3));
    assertNull(repo.next());
    assertEquals("UNKNOWN",repo.status(7,id).get("state"));
    assertEquals(0,repo.finish(7,id,"DONE","[]",11));
    assertEquals(1,repo.purge(12));
    assertNull(repo.status(7,id));
  }

  @Test void sameBatchWithDifferentIdsIsBlockedOnlyWhileActive() throws Exception {
    var mail = mock(TrainingReminderMailer.class);
    when(mail.requireConfigured()).thenReturn("https://example.org");
    var jobs = new MailJobs(repo,null,mail,null,null,new ObjectMapper());
    var other = UUID.randomUUID().toString();
    var a = new MailJobs.Command(MailJobs.Kind.TRAINING,null,18L,
        new TrainingReminderService.SendRequest(id,List.of(7L,8L)),null);
    var b = new MailJobs.Command(MailJobs.Kind.TRAINING,null,18L,
        new TrainingReminderService.SendRequest(other,List.of(8L,7L)),null);
    assertEquals("QUEUED",jobs.submit(7,id,a).state());
    assertThrows(BusinessException.class,()->jobs.submit(7,other,b));
    assertEquals("QUEUED",jobs.submit(9,other,b).state());
    var changed = new MailJobs.Command(MailJobs.Kind.TRAINING,null,18L,
        new TrainingReminderService.SendRequest(id,List.of(9L,10L)),null);
    assertThrows(BusinessException.class,()->jobs.submit(7,id,changed));
    assertEquals(1,repo.claim(7,id,2));
    assertThrows(BusinessException.class,()->jobs.submit(7,other,b));
    assertEquals(1,repo.finish(7,id,"DONE","[]",3));
    assertThrows(BusinessException.class,()->jobs.submit(7,id,changed));
    assertEquals("DONE",jobs.submit(7,id,a).state());
    assertEquals("QUEUED",jobs.submit(7,other,b).state());
    jobs.stop();
  }

  @Test void rosterOrderDoesNotMatterButScopeActionAndForwardRecipientsDo() throws Exception {
    var mail = mock(TrainingReminderMailer.class);
    when(mail.requireConfigured()).thenReturn("https://example.org");
    var jobs = new MailJobs(repo,null,mail,null,null,new ObjectMapper());
    var first = new RosterMailService.Selection(null,null,null,null,null,List.of("18-7","18-8"),List.of("A@example.org"));
    var reversed = new RosterMailService.Selection(null,null,null,null,null,List.of("18-8","18-7"),List.of("a@example.org"));
    var another = new RosterMailService.Selection(null,null,null,null,null,first.records(),List.of("b@example.org"));
    for (var kind : List.of(MailJobs.Kind.NOTIFY,MailJobs.Kind.FORWARD)) {
      jobs.submit(7,UUID.randomUUID().toString(),new MailJobs.Command(kind,"incomplete",null,null,first));
      assertThrows(BusinessException.class,()->jobs.submit(7,UUID.randomUUID().toString(),
          new MailJobs.Command(kind,"incomplete",null,null,reversed)));
      jobs.submit(7,UUID.randomUUID().toString(),new MailJobs.Command(kind,"failedExams",null,null,first));
      assertThrows(BusinessException.class,()->jobs.submit(7,UUID.randomUUID().toString(),
          new MailJobs.Command(kind,"failedExams",null,null,reversed)));
      assertThrows(BusinessException.class,()->jobs.submit(7,UUID.randomUUID().toString(),
          new MailJobs.Command(kind,"unknown",null,null,first)));
      jobs.submit(7,UUID.randomUUID().toString(),new MailJobs.Command(kind,"overdue",null,null,first));
    }
    jobs.submit(7,UUID.randomUUID().toString(),new MailJobs.Command(MailJobs.Kind.FORWARD,"incomplete",null,null,another));
    jobs.stop();
  }

  @Test void onlyIncompleteForwardAttachmentsDependOnPushDates() throws Exception {
    var mail = mock(TrainingReminderMailer.class);
    when(mail.requireConfigured()).thenReturn("https://example.org");
    var jobs = new MailJobs(repo,null,mail,null,null,new ObjectMapper().findAndRegisterModules());
    var day = java.time.LocalDate.of(2026,12,10);
    var first = new RosterMailService.Selection(null,null,null,null,null,List.of("18-7"),List.of("a@example.org"),null,day,null);
    var second = new RosterMailService.Selection(null,null,null,null,null,first.records(),first.recipients(),null,null,day);
    try {
      for (var kind : List.of(MailJobs.Kind.NOTIFY, MailJobs.Kind.FORWARD)) {
        for (var scope : List.of("incomplete", "overdue", "failedExams")) {
          String jobId = UUID.randomUUID().toString();
          var a = new MailJobs.Command(kind,scope,null,null,first);
          var b = new MailJobs.Command(kind,scope,null,null,second);
          assertEquals("QUEUED", jobs.submit(7,jobId,a).state());
          assertEquals("QUEUED", jobs.submit(7,jobId,a).state());
          assertThrows(BusinessException.class, () -> jobs.submit(7,UUID.randomUUID().toString(),a));
          if (kind == MailJobs.Kind.FORWARD && "incomplete".equals(scope)) {
            assertThrows(BusinessException.class, () -> jobs.submit(7,jobId,b));
            assertEquals("QUEUED", jobs.submit(7,UUID.randomUUID().toString(),b).state());
          } else {
            assertThrows(BusinessException.class, () -> jobs.submit(7,UUID.randomUUID().toString(),b));
          }
        }
      }
    } finally { jobs.stop(); }
  }

  @Test void restartAfterEnqueueAndDuplicateSubmissionDoNotResend() throws Exception {
    var accounts = mock(AccountRepository.class);
    when(accounts.countActiveAdministrator(7L)).thenReturn(List.of(1));
    var mail = mock(TrainingReminderMailer.class);
    String origin = "https://learn.example.org:58460";
    when(mail.requireConfigured()).thenReturn(origin);
    when(mail.inBatch(eq(origin),any(),any())).thenAnswer(call -> ((Callable<?>)call.getArgument(2)).call());
    var roster = mock(RosterMailService.class);
    var selection = new RosterMailService.Selection(java.time.LocalDate.of(2026,12,14),null,null,null,null,List.of("18-7"),null);
    var cmd = new MailJobs.Command(MailJobs.Kind.NOTIFY,"incomplete",null,null,selection);
    var latch = new CountDownLatch(1);
    when(roster.notifyLearners("incomplete",7,selection)).thenAnswer(call -> {
      assertTrue(latch.await(5,TimeUnit.SECONDS));
      return new RosterMailService.NotifyResult(1,0,0,0,0,List.of(),List.of());
    });
    var json = new ObjectMapper().findAndRegisterModules();
    var first = new MailJobs(repo,accounts,mail,null,roster,json);
    assertEquals("QUEUED",first.submit(7,id,cmd).state());
    first.stop();
    var jobs = new MailJobs(repo,accounts,mail,null,roster,json);
    try {
      assertThrows(BusinessException.class,()->jobs.status(9,id));
      jobs.dispatch();
      assertEquals("RUNNING",jobs.submit(7,id,cmd).state());
      jobs.dispatch();
      latch.countDown();
      org.awaitility.Awaitility.await().atMost(5,TimeUnit.SECONDS).until(() -> jobs.status(7,id).state().equals("DONE"));
      assertTrue(jobs.submit(7,id,cmd).result().toString().contains("\"sent\":1"));
      verify(roster,times(1)).notifyLearners("incomplete",7,selection);
    } finally { latch.countDown(); jobs.stop(); }
  }
}
