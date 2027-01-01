package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.aiquestion.common.BusinessException;
import com.aiquestion.security.*;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.http.MediaType;

@SpringBootTest(properties={"storage.provider=aliyun","training.preview.enabled=false","training.video-cache-max-bytes=0","spring.mail.host=localhost"})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named="MAINTENANCE_TEST_PASSWORD",matches=".+")
class MaintenanceIntegrationTest {
  @DynamicPropertySource static void db(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url",()->"jdbc:mysql://127.0.0.1:13316/aiquestion_mybatis_test?useSSL=false&allowPublicKeyRetrieval=true");
    r.add("spring.datasource.username",()->"root");
    r.add("spring.datasource.password",()->System.getenv("MAINTENANCE_TEST_PASSWORD"));
  }
  @Autowired DataSource ds;
  @Autowired MaintenanceService service;
  @Autowired EmployeeRestoreService restores;
  @Autowired JwtTokenService tokens;
  @Autowired MockMvc mvc;
  JdbcTemplate db; long owner,other,dept,employee,training,paper,exam; String phone,auth;
  @BeforeEach void setup() {
    db=new JdbcTemplate(ds);
    owner=account(); other=account(); phone="1"+String.format("%010d",owner);
    dept=insert("INSERT INTO organization_department(created_by,name) VALUES(?,'质量部')",owner);
    employee=insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'测试学员',?)",owner,dept,phone);
    paper=insert("INSERT INTO test_paper(name,created_by) VALUES('试卷',?)",owner);
    exam=insert("INSERT INTO assessment_task(name,paper_id,start_at,end_at,created_by) VALUES('考试',?,NOW(),NOW(),?)",paper,owner);
    training=insert("INSERT INTO training(name,questions_json,created_by,assessment_id) VALUES('测试培训','[]',?,?)",owner,exam);
    auth="Bearer "+tokens.issue(new AccountIdentity(owner,AccountType.ADMIN,owner)).accessToken();
  }
  long account() { var suffix=UUID.randomUUID().toString().substring(0,12); return insert("INSERT INTO app_user(name,phone,password_hash,created_at,updated_at) VALUES(?,?,'KEEP_HASH',NOW(),NOW())","maintenance-"+suffix,suffix); }
  long insert(String sql,Object... args) { var key=new GeneratedKeyHolder(); db.update(c->{var p=c.prepareStatement(sql,java.sql.Statement.RETURN_GENERATED_KEYS);for(int i=0;i<args.length;i++)p.setObject(i+1,args[i]);return p;},key);return key.getKey().longValue(); }
  int count(String table,long id) { return db.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE id=?",Integer.class,id); }
  void credit(long learner,long session,long oldVideo,Double seconds) {
    db.update("INSERT INTO training_recovery_credit(training_id,employee_id,session_id,old_video_id,current_video_id,studied_seconds,operation_id) VALUES(?,?,?,?,?,?,?)",
        training,learner,session,oldVideo,90L,seconds,UUID.randomUUID().toString());
  }
  int credits(long session) {
    return db.queryForObject("SELECT COUNT(*) FROM training_recovery_credit WHERE session_id=?",Integer.class,session);
  }
  MaintenanceService.Selection trainings(long... ids) { return new MaintenanceService.Selection("TRAININGS",Arrays.stream(ids).boxed().toList(),null); }

  @Test void cleansSelectedRetakesAcrossStatusesAfterTheFirstKnownPass() {
    long p = insert("INSERT INTO assessment_participant(task_id,employee_id,candidate_name,attempt_count) VALUES(?,?,'原报名',2)",exam,employee);
    long p2 = insert("INSERT INTO assessment_participant(task_id,employee_id,candidate_name,attempt_count) VALUES(?,?,'再次报名',4)",exam,employee);
    long first = attempt(p,1,"SUBMITTED",true,1);
    db.update("UPDATE assessment_attempt SET reviewed_at='2026-01-01 03:00:00' WHERE id=?",first);
    long beforeReview = attempt(p,2,"SUBMITTED",false,2);
    long failed = attempt(p2,1,"SUBMITTED",false,4);
    long laterPass = attempt(p2,2,"SUBMITTED",true,5);
    long pending = attempt(p2,3,"PENDING_REVIEW",false,6);
    long active = attempt(p2,4,"IN_PROGRESS",false,7);
    assertEquals(List.of(failed,laterPass,pending,active),service.retakes(owner,0).stream().map(r->((Number)r.get("id")).longValue()).toList());
    assertTrue(service.retakes(other,0).isEmpty());
    var selection = new MaintenanceService.Selection("AFTER_PASS",List.of(),null,List.of(),null,null,List.of(failed,pending,active));
    assertThrows(BusinessException.class,()->service.preview(other,selection));
    for(long id: List.of(first,beforeReview)) {
      var invalid = new MaintenanceService.Selection("AFTER_PASS",List.of(),null,List.of(),null,null,List.of(id));
      assertThrows(BusinessException.class,()->service.preview(owner,invalid));
    }
    var preview=service.preview(owner,selection);
    assertEquals(3,preview.retakes().size());
    assertEquals(1,count("assessment_attempt",failed));
    db.update("UPDATE assessment_attempt SET status='PENDING_REVIEW',submitted_at=NOW() WHERE id=?",active);
    assertThrows(BusinessException.class,()->service.execute(owner,preview.id(),"确认清理"));
    assertEquals(1,count("assessment_attempt",active));
    long anotherActive = attempt(p2,5,"IN_PROGRESS",false,8);
    var finalSelection = new MaintenanceService.Selection("AFTER_PASS",List.of(),null,List.of(),null,null,List.of(failed,pending,anotherActive));
    var fresh=service.preview(owner,finalSelection);
    assertEquals("SUCCEEDED",service.execute(owner,fresh.id(),"确认清理").status());
    assertEquals("SUCCEEDED",service.execute(owner,fresh.id(),"确认清理").status());
    for(long id:List.of(failed,pending,anotherActive)) assertEquals(0,count("assessment_attempt",id));
    for(long id:List.of(first,beforeReview,laterPass,active)) assertEquals(1,count("assessment_attempt",id));
    assertEquals(2,db.queryForObject("SELECT attempt_count FROM assessment_participant WHERE id=?",Integer.class,p2));
  }
  private long attempt(long participant,int no,String status,boolean passed,int hour) {
    String time=String.format("2026-01-01 %02d:00:00",hour);
    return insert("INSERT INTO assessment_attempt(task_id,participant_id,attempt_no,status,passed,started_at,submitted_at) VALUES(?,?,?,?,?,?,?)",
        exam,participant,no,status,passed,time,"IN_PROGRESS".equals(status)?null:time);
  }

  @Test void hiddenRouteStillRequiresAdminAndDoesNotAcceptAnotherTenant() throws Exception {
    mvc.perform(get("/management/maintenance/options")).andExpect(status().isUnauthorized());
    String learner="Bearer "+tokens.issue(new AccountIdentity(employee,AccountType.EMPLOYEE,owner)).accessToken();
    mvc.perform(get("/management/maintenance/options").header("Authorization",learner)).andExpect(status().isForbidden());
    long foreign=insert("INSERT INTO training(name,questions_json,created_by) VALUES('别的企业','[]',?)",other);
    assertThrows(BusinessException.class,()->service.preview(owner,trainings(foreign)));
    var preview=service.preview(owner,trainings(training));
    assertThrows(BusinessException.class,()->service.execute(other,preview.id(),"确认清理"));
    assertEquals(1,count("training",training));
    mvc.perform(post("/management/maintenance/preview").header("Authorization",auth).contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"TRAININGS\",\"trainingIds\":["+training+"]}")).andExpect(status().isOk());
  }
  @Test void backendLogsRequireAdminAndOnlyIncludeOwnRequests() throws Exception {
    mvc.perform(get("/management/maintenance/logs")).andExpect(status().isUnauthorized());
    String learner="Bearer "+tokens.issue(new AccountIdentity(employee,AccountType.EMPLOYEE,owner)).accessToken();
    mvc.perform(get("/management/maintenance/logs").header("Authorization",learner)).andExpect(status().isForbidden());
    mvc.perform(get("/management/maintenance/options").header("Authorization",auth).header("X-Trace-Id","test-owner-"+owner)).andExpect(status().isOk());
    String content=mvc.perform(get("/management/maintenance/logs").header("Authorization",auth).param("traceId","test-owner-"+owner)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    assertTrue(content.contains("/management/maintenance/options"));
    String otherAuth="Bearer "+tokens.issue(new AccountIdentity(other,AccountType.ADMIN,other)).accessToken();
    String foreign=mvc.perform(get("/management/maintenance/logs").header("Authorization",otherAuth).param("traceId","test-owner-"+owner)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    assertFalse(foreign.contains("/management/maintenance/options"));
  }
  @Test void deletesTrainingWithProgressAndSurveyButKeepsPaperAdminAndOtherTenant() {
    long foreign=insert("INSERT INTO training(name,questions_json,created_by) VALUES('别的企业','[]',?)",other);
    long v=insert("INSERT INTO training_video(training_id,title,storage_path,content_type) VALUES(?,'视频','eds:training-videos/test.mp4','video/mp4')",training);
    long s=insert("INSERT INTO candidate_learning_session(task_id,employee_id,candidate_name,phone,token) VALUES(?,?,'学员',?,?)",exam,employee,phone,UUID.randomUUID().toString());
    db.update("INSERT INTO candidate_video_progress(session_id,video_id) VALUES(?,?)",s,v);
    credit(employee,s,71L,12.5);
    db.update("INSERT INTO training_survey_response(training_id,user_id,employee_id,answers_json) VALUES(?,?,?,'[]')",training,owner,employee);
    var p=service.preview(owner,trainings(training));
    assertEquals(1,count("training",training));
    assertEquals("SUCCEEDED",service.execute(owner,p.id(),"确认清理").status());
    assertEquals(0,count("training",training)); assertEquals(0,count("candidate_learning_session",s));
    assertEquals(0,credits(s));
    assertEquals(1,count("test_paper",paper)); assertEquals(1,count("training",foreign));
    assertEquals("KEEP_HASH",db.queryForObject("SELECT password_hash FROM app_user WHERE id=?",String.class,owner));
    assertEquals("SUCCEEDED",service.execute(owner,p.id(),"确认清理").status());
  }
  @Test void departmentPreviewBecomesInvalidAfterTransferAndNewPreviewKeepsDepartment() {
    var selection=new MaintenanceService.Selection("DEPARTMENT",List.of(),dept);
    var p=service.preview(owner,selection);
    long d2=insert("INSERT INTO organization_department(created_by,name) VALUES(?,'新部门')",owner);
    db.update("UPDATE organization_employee SET department_id=? WHERE id=?",d2,employee);
    assertThrows(BusinessException.class,()->service.execute(owner,p.id(),"确认清理"));
    assertEquals(1,count("organization_employee",employee));
    db.update("UPDATE organization_employee SET department_id=? WHERE id=?",dept,employee);
    long s=insert("INSERT INTO candidate_learning_session(training_id,employee_id,candidate_name,phone,token) VALUES(?,?,'学员',?,?)",training,employee,phone,UUID.randomUUID().toString());
    var fresh=service.preview(owner,selection);
    service.execute(owner,fresh.id(),"确认清理");
    assertEquals(0,count("organization_employee",employee));assertEquals(0,count("candidate_learning_session",s));
    assertEquals(1,count("organization_department",dept)); assertEquals(1,count("training",training));
  }
  @Test void sharedExamAndMixedPaperBindingSurviveTrainingCleanup() {
    long t2=insert("INSERT INTO training(name,questions_json,created_by,copied_assessment_id) VALUES('保留培训','[]',?,?)",owner,exam);
    db.update("INSERT INTO learner_paper_binding(owner_id,employee_id,paper_id,training_ids,legacy_conflict) VALUES(?,?,?, ?,TRUE)",owner,employee,paper,"["+training+","+t2+"]");
    var p=service.preview(owner,trainings(training));service.execute(owner,p.id(),"确认清理");
    assertEquals(1,count("assessment_task",exam));assertEquals(1,count("training",t2));
    assertEquals("["+t2+"]",db.queryForObject("SELECT training_ids FROM learner_paper_binding WHERE owner_id=?",String.class,owner));
  }
  @Test void expiredAndWrongConfirmationCannotDeleteAndNewRecordsInvalidatePreview() {
    var p=service.preview(owner,trainings(training));
    assertThrows(BusinessException.class,()->service.execute(owner,p.id(),"删除"));
    db.update("UPDATE maintenance_operation SET expires_at=0 WHERE id=?",p.id());
    assertThrows(BusinessException.class,()->service.execute(owner,p.id(),"确认清理"));
    var next=service.preview(owner,trainings(training));
    db.update("INSERT INTO training_video(training_id,title,storage_path,content_type) VALUES(?,'新增视频','test.mp4','video/mp4')",training);
    assertThrows(BusinessException.class,()->service.execute(owner,next.id(),"确认清理"));
    assertEquals(1,count("training",training));
  }
  @Test void enterpriseResetPreservesAccountAndOtherTenantAndAudit() {
    long foreignDept=insert("INSERT INTO organization_department(created_by,name) VALUES(?,'保留部门')",other);
    var p=service.preview(owner,new MaintenanceService.Selection("ENTERPRISE",List.of(),null));
    service.execute(owner,p.id(),"确认清理");
    for(var pair:List.of(Map.entry("training",training),Map.entry("test_paper",paper),Map.entry("assessment_task",exam),Map.entry("organization_employee",employee),Map.entry("organization_department",dept))) assertEquals(0,count(pair.getKey(),pair.getValue()));
    assertEquals(1,count("organization_department",foreignDept));
    assertEquals("KEEP_HASH",db.queryForObject("SELECT password_hash FROM app_user WHERE id=?",String.class,owner));
    assertEquals("SUCCEEDED",service.history(owner).get(0).status());
  }
  MaintenanceFilters filters(String value) throws Exception { return new com.fasterxml.jackson.databind.ObjectMapper().readValue(value,MaintenanceFilters.class); }
  @Test void trainingFiltersOnlyMatchIntersectionAndAreRechecked() throws Exception {
    db.update("UPDATE training SET end_at=NOW()-INTERVAL 1 DAY,category='SAFETY' WHERE id=?",training);
    long keep=insert("INSERT INTO training(name,questions_json,created_by,category,end_at) VALUES('测试培训','[]',?,'ONBOARDING',NOW()-INTERVAL 1 DAY)",owner);
    long foreign=insert("INSERT INTO training(name,questions_json,created_by,category,end_at) VALUES('测试培训','[]',?,'SAFETY',NOW()-INTERVAL 1 DAY)",other);
    var f=filters("{\"trainingName\":\"测试\",\"trainingStatus\":\"ENDED\",\"category\":\"SAFETY\"}");
    var selection=new MaintenanceService.Selection("TRAININGS",List.of(),null,List.of(),null,f);
    var first=service.preview(owner,selection);
    assertEquals(List.of(training),first.trainings().stream().map(MaintenanceService.Target::id).toList());
    db.update("UPDATE training SET category='SAFETY' WHERE id=?",keep);
    assertThrows(BusinessException.class,()->service.execute(owner,first.id(),"确认清理"));
    db.update("UPDATE training SET category='ONBOARDING' WHERE id=?",keep);
    var fresh=service.preview(owner,selection);service.execute(owner,fresh.id(),"确认清理");
    assertEquals(0,count("training",training));assertEquals(1,count("training",keep));assertEquals(1,count("training",foreign));
  }
  @Test void employeeFiltersAndIdsIntersectAndNoMatchIsNotFullDeletion() throws Exception {
    long keep=insert("INSERT INTO organization_employee(created_by,department_id,name,phone,status) VALUES(?,?,'测试学员',?,'ACTIVE')",owner,dept,"active-"+owner);
    db.update("UPDATE organization_employee SET status='INACTIVE',employee_no='TEST-001' WHERE id=?",employee);
    var f=filters("{\"employeeName\":\"测试\",\"employeeStatus\":\"INACTIVE\",\"employeeNo\":\"TEST-001\"}");
    var selection=new MaintenanceService.Selection("EMPLOYEES",List.of(),dept,List.of(),"WITH_EMPLOYEES",f);
    var p=service.preview(owner,selection);assertEquals(List.of(employee),p.employees().stream().map(MaintenanceService.Target::id).toList());
    var empty=service.preview(owner,new MaintenanceService.Selection("EMPLOYEES",List.of(),dept,List.of(keep),"WITH_EMPLOYEES",f));
    assertTrue(empty.items().isEmpty());service.execute(owner,empty.id(),"确认清理");
    assertEquals(1,count("organization_employee",keep));assertEquals(1,count("organization_employee",employee));
    service.execute(owner,p.id(),"确认清理");assertEquals(0,count("organization_employee",employee));assertEquals(1,count("organization_employee",keep));
  }
  @Test void selectedEmployeeRecordsOnlyPreservesPeopleAssignmentsAndOtherRecords() {
    long peer=insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'保留学员',?)",owner,dept,"peer-"+owner);
    long selectedSession=insert("INSERT INTO candidate_learning_session(training_id,employee_id,candidate_name,phone,token) VALUES(?,?,'学员',?,?)",training,employee,phone,UUID.randomUUID().toString());
    long peerSession=insert("INSERT INTO candidate_learning_session(training_id,employee_id,candidate_name,phone,token) VALUES(?,?,'保留学员',?,?)",training,peer,"peer-"+owner,UUID.randomUUID().toString());
    credit(employee,selectedSession,71L,12.5);
    credit(peer,peerSession,71L,8.0);
    db.update("INSERT INTO training_audience(training_id,employee_id,candidate_name,phone,department_id,department_name) VALUES(?,?,'学员',?,?,'质量部')",training,employee,phone,dept);
    db.update("INSERT INTO learner_paper_binding(owner_id,employee_id,paper_id,training_ids) VALUES(?,?,?,?)",owner,employee,paper,"["+training+"]");
    var selection=new MaintenanceService.Selection("EMPLOYEES",List.of(),dept,List.of(employee),"RECORDS_ONLY");
    var p=service.preview(owner,selection);
    assertEquals("RECORDS_ONLY",p.selection().employeeMode());
    service.execute(owner,p.id(),"确认清理");
    assertEquals(0,count("candidate_learning_session",selectedSession));
    assertEquals(1,count("candidate_learning_session",peerSession));
    assertEquals(0,credits(selectedSession));
    assertEquals(1,credits(peerSession));
    assertEquals(1,count("organization_employee",employee));
    assertEquals(1,count("training",training));
    assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM training_audience WHERE training_id=? AND employee_id=?",Integer.class,training,employee));
    assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM learner_paper_binding WHERE owner_id=?",Integer.class,owner));
  }
  @Test void selectedEmployeeParametersRejectMissingForeignAndWrongDepartment() {
    long d2=insert("INSERT INTO organization_department(created_by,name) VALUES(?,'别的部门')",owner);
    long foreign=insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'外企业学员',?)",other,dept,"foreign-"+owner);
    for(var selection:List.of(
        new MaintenanceService.Selection("EMPLOYEES",List.of(),d2,List.of(employee),"WITH_EMPLOYEES"),
        new MaintenanceService.Selection("EMPLOYEES",List.of(),null,List.of(foreign),"WITH_EMPLOYEES"),
        new MaintenanceService.Selection("EMPLOYEES",List.of(),null,List.of(Long.MAX_VALUE),"WITH_EMPLOYEES")))
      assertThrows(BusinessException.class,()->service.preview(owner,selection));
    var p=service.preview(owner,new MaintenanceService.Selection("EMPLOYEES",List.of(),null,List.of(employee),"WITH_EMPLOYEES"));
    service.execute(owner,p.id(),"确认清理");
    assertEquals(0,count("organization_employee",employee));
    assertEquals(1,count("organization_employee",foreign));
    assertEquals(1,count("organization_department",dept));
  }
  @Test void employeeArchiveRestoresCreditsOnlyForSelectedLearnersWithOriginalAmounts() {
    long peer=insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'同事',?)",owner,dept,"peer-"+owner);
    String sessionSql="INSERT INTO candidate_learning_session(task_id,employee_id,candidate_name,phone,token) VALUES(?,?,'学员',?,?)";
    long first=insert(sessionSql,exam,employee,phone,UUID.randomUUID().toString());
    long second=insert(sessionSql,exam,peer,"peer-"+owner,UUID.randomUUID().toString());
    credit(employee,first,71L,12.5);
    credit(employee,first,72L,null);
    credit(peer,second,71L,8.0);
    var selection=new MaintenanceService.Selection("EMPLOYEES",List.of(),null,List.of(employee,peer),"WITH_EMPLOYEES");
    var preview=service.preview(owner,selection);
    assertTrue(preview.items().contains(new MaintenanceService.Item(MaintenanceTable.TRAINING_RECOVERY_CREDIT.label,3)));
    service.execute(owner,preview.id(),"确认清理");
    assertEquals(0,credits(first));
    assertEquals(0,credits(second));
    db.update("UPDATE training SET assessment_id=NULL WHERE id=?",training);
    assertThrows(BusinessException.class,()->restores.restore(owner,preview.id(),List.of(employee)));
    assertEquals(0,count("organization_employee",employee));
    assertEquals(0,count("candidate_learning_session",first));
    assertEquals(0,credits(first));
    db.update("UPDATE training SET assessment_id=? WHERE id=?",exam,training);
    restores.restore(owner,preview.id(),List.of(employee));
    assertEquals(Arrays.asList(12.5,null),db.queryForList(
        "SELECT studied_seconds FROM training_recovery_credit WHERE session_id=? ORDER BY old_video_id",Double.class,first));
    assertEquals(0,credits(second));
    restores.restore(owner,preview.id(),List.of(employee,peer));
    assertEquals(2,credits(first));
    assertEquals(1,credits(second));
  }

  @Test void employeeArchiveKeepsRestorableRowsOnceForAWholeBatch() throws Exception {
    long peer=insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'第二人',?)",owner,dept,"archive-"+owner);
    long participant=insert("INSERT INTO assessment_participant(task_id,employee_id,candidate_name) VALUES(?,?,'考生')",exam,employee);
    long answerSheet=attempt(participant,1,"SUBMITTED",true,1);
    db.update("UPDATE assessment_attempt SET score=91.67 WHERE id=?",answerSheet);
    long bank=insert("INSERT INTO question_bank(name,category,created_by,created_at,updated_at) VALUES('归档','测试',?,NOW(),NOW())",owner);
    long question=insert("INSERT INTO question_item(bank_id,question_type,stem,answer_text,score,created_by) VALUES(?,'SINGLE','题目','A',1,?)",bank,owner);
    db.update("INSERT INTO assessment_answer(attempt_id,question_id,answer_text,score) VALUES(?,?,?,1)",answerSheet,question,"中文'答案");
    long session=insert("INSERT INTO candidate_learning_session(training_id,employee_id,candidate_name,phone,token) VALUES(?,?,'学员',?,?)",training,employee,phone,UUID.randomUUID().toString());
    long video=insert("INSERT INTO training_video(training_id,title,storage_path,content_type) VALUES(?,'视频','archive.mp4','video/mp4')",training);
    db.update("INSERT INTO candidate_video_progress(session_id,video_id,position_seconds,studied_seconds) VALUES(?,?,12,10)",session,video);
    db.update("INSERT INTO training_audience(training_id,employee_id,candidate_name,phone,department_id,department_name) VALUES(?,?,'学员',?,?,'质量部')",training,employee,phone,dept);
    var preview=service.preview(owner,new MaintenanceService.Selection("EMPLOYEES",List.of(),null,List.of(employee,peer),"WITH_EMPLOYEES"));
    String sql="SELECT rows_json FROM maintenance_employee_delete_archive WHERE operation_id=? AND table_name=? ORDER BY batch_no";
    assertTrue(db.queryForList(sql,String.class,preview.id(),"organization_employee").isEmpty());
    service.execute(owner,preview.id(),"确认清理");
    service.execute(owner,preview.id(),"确认清理");
    var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
    var people=mapper.readTree(db.queryForObject(sql,String.class,preview.id(),"organization_employee"));
    assertEquals(2,people.size());
    assertEquals(employee,people.get(0).get("id").asLong());
    assertEquals(peer,people.get(1).get("id").asLong());
    assertTrue(people.get(0).get("email").isNull());
    var sheet=mapper.readTree(db.queryForObject(sql,String.class,preview.id(),"assessment_attempt")).get(0);
    assertEquals(answerSheet,sheet.get("id").asLong());
    assertEquals(participant,sheet.get("participant_id").asLong());
    assertEquals("91.67",sheet.get("score").asText());
    var audience=mapper.readTree(db.queryForObject(sql,String.class,preview.id(),"training_audience")).get(0);
    assertEquals(training,audience.get("training_id").asLong());
    assertEquals(employee,audience.get("employee_id").asLong());
    assertEquals("中文'答案",mapper.readTree(db.queryForObject(sql,String.class,preview.id(),"assessment_answer")).get(0).get("answer_text").asText());
    assertEquals(10,mapper.readTree(db.queryForObject(sql,String.class,preview.id(),"candidate_video_progress")).get(0).get("studied_seconds").asInt());
    assertEquals(0,count("assessment_attempt",answerSheet));
    assertEquals(preview.id(),restores.list(owner,1).batches().get(0).id());
    assertTrue(restores.list(other,1).batches().isEmpty());
    assertThrows(BusinessException.class,()->restores.restore(other,preview.id(),List.of(employee)));
    long replacement=insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'新学员',?)",owner,dept,"archive-"+owner);
    assertThrows(BusinessException.class,()->restores.restore(owner,preview.id(),List.of(employee,peer)));
    assertEquals(0,count("organization_employee",employee));
    assertTrue(restores.list(owner,1).batches().get(0).restored().isEmpty());
    db.update("DELETE FROM organization_employee WHERE id=?",replacement);
    restores.restore(owner,preview.id(),List.of(peer));
    assertEquals(1,count("organization_employee",peer));
    assertEquals(0,count("organization_employee",employee));
    restores.restore(owner,preview.id(),List.of(employee,peer));
    restores.restore(owner,preview.id(),List.of(employee));
    assertEquals(2,restores.list(owner,1).batches().get(0).restored().size());
    assertEquals("91.67",db.queryForObject("SELECT score FROM assessment_attempt WHERE id=?",java.math.BigDecimal.class,answerSheet).toPlainString());
    assertEquals("中文'答案",db.queryForObject("SELECT answer_text FROM assessment_answer WHERE attempt_id=?",String.class,answerSheet));
    assertEquals(10,db.queryForObject("SELECT studied_seconds FROM candidate_video_progress WHERE session_id=?",Integer.class,session));
  }

  @Test void enterpriseResetRejectsForeignTrainingReference() {
    long foreign=insert("INSERT INTO training(name,questions_json,created_by,copied_assessment_id) VALUES('外部关联','[]',?,?)",other,exam);
    assertThrows(BusinessException.class,()->service.preview(owner,new MaintenanceService.Selection("ENTERPRISE",List.of(),null)));
    assertEquals(exam,db.queryForObject("SELECT copied_assessment_id FROM training WHERE id=?",Long.class,foreign));
  }
  @Test void foreignKeyFailureRollsBackAllEarlierDeletes() {
    long video=insert("INSERT INTO training_video(training_id,title,storage_path,content_type) VALUES(?,'回滚视频','rollback.mp4','video/mp4')",training);
    var p=service.preview(owner,trainings(training));
    // An independent external reference is intentionally not part of the snapshot.
    db.execute("CREATE TABLE IF NOT EXISTS maintenance_test_reference(id BIGINT PRIMARY KEY, training_id BIGINT, FOREIGN KEY(training_id) REFERENCES training(id))");
    db.update("INSERT INTO maintenance_test_reference(id,training_id) VALUES(?,?)",training,training);
    assertThrows(RuntimeException.class,()->service.execute(owner,p.id(),"确认清理"));
    assertEquals(1,count("training",training));assertEquals(1,count("assessment_task",exam));
    assertEquals(1,count("training_video",video));
    assertEquals("PREVIEW",service.history(owner).get(0).status());
    db.update("DELETE FROM maintenance_test_reference WHERE id=?",training);
  }
}
