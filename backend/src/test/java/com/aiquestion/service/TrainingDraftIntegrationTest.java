package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import com.fasterxml.jackson.databind.*;
import com.aiquestion.security.*;
import java.util.*;
import java.time.LocalDateTime;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties={"storage.provider=aliyun","training.preview.enabled=false","training.video-cache-max-bytes=0","spring.mail.host=localhost"})
@AutoConfigureMockMvc
@Transactional
@EnabledIfEnvironmentVariable(named="DRAFT_TEST_PASSWORD",matches=".+")
class TrainingDraftIntegrationTest {
  @DynamicPropertySource static void db(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url",()->"jdbc:mysql://127.0.0.1:13307/aiquestion?useSSL=false&allowPublicKeyRetrieval=true&connectionTimeZone=Asia/Shanghai");
    r.add("spring.datasource.username",()->System.getenv("DRAFT_TEST_USER"));
    r.add("spring.datasource.password",()->System.getenv("DRAFT_TEST_PASSWORD"));
  }
  @Autowired JdbcTemplate db;
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;
  @Autowired JwtTokenService tokens;
  long owner,employee,department; String auth;
  @BeforeEach void setup() {
    owner=insert("INSERT INTO app_user(name,phone,password_hash,created_at,updated_at) VALUES('draft-test',?,'unused',NOW(),NOW())",UUID.randomUUID().toString().substring(0,12));
    department=insert("INSERT INTO organization_department(created_by,name) VALUES(?,'草稿测试部门')",owner);
    employee=insert("INSERT INTO organization_employee(created_by,department_id,name,phone) VALUES(?,?,'草稿测试学员','19999999999')",owner,department);
    auth="Bearer "+tokens.issue(new AccountIdentity(owner,AccountType.ADMIN,owner)).accessToken();
  }
  long insert(String sql,Object... args) {var key=new GeneratedKeyHolder();db.update(c->{var p=c.prepareStatement(sql,java.sql.Statement.RETURN_GENERATED_KEYS);for(int i=0;i<args.length;i++)p.setObject(i+1,args[i]);return p;},key);return key.getKey().longValue();}
  int count(String table,String condition,Object... args){return db.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE "+condition,Integer.class,args);}
  Map<String,Object> draftConfig() {
    var c=new LinkedHashMap<String,Object>(); c.put("name","未完成配置草稿"); c.put("surveyEnabled",true);c.put("questions",List.of());
    c.put("audience",Map.of("type","ALL","ids",List.of()));
    c.put("startAt","2020-01-01T00:00:00");c.put("endAt","2020-01-02T00:00:00");
    c.put("exam",Map.of("enabled",true,"durationMinutes",30)); return c;
  }
  JsonNode draft(Map<String,Object> config,String key) throws Exception {
    var result=mvc.perform(multipart("/management/trainings/drafts")
      .file(new MockMultipartFile("training","","application/json",json.writeValueAsBytes(config)))
      .file(new MockMultipartFile("requestId","","text/plain",key.getBytes()))
      .header("Authorization",auth)).andReturn().getResponse();
    assertEquals(200,result.getStatus(),result.getContentAsString()); return json.readTree(result.getContentAsString()).get("data");
  }
  Map<String,Object> complete(JsonNode d) {
    var c=json.convertValue(d,new com.fasterxml.jackson.core.type.TypeReference<LinkedHashMap<String,Object>>(){});
    c.put("surveyEnabled",false); c.put("exam",Map.of("enabled",false));
    var now=com.aiquestion.common.BusinessTime.now(); c.put("startAt",now.plusDays(1).toString());c.put("endAt",now.plusDays(2).toString());
    return c;
  }
  JsonNode put(long id,Map<String,Object> c,int expected) throws Exception {
    var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/management/trainings/"+id).header("Authorization",auth).contentType("application/json").content(json.writeValueAsBytes(c))).andReturn().getResponse();
    assertEquals(expected,response.getStatus(),response.getContentAsString());return json.readTree(response.getContentAsString()).get("data");
  }
  void delete(long id,int expected) throws Exception {var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/management/trainings/"+id).header("Authorization",auth)).andReturn().getResponse();assertEquals(expected,response.getStatus(),response.getContentAsString());}

  @Test void incompleteDraftRoundTripsAndNeverAllocatesOrAppearsInDashboard() throws Exception {
    var c=draftConfig();var d=draft(c,"test-request-one");long id=d.get("id").asLong();
    assertEquals("DRAFT",d.get("publicationStatus").asText());assertEquals(c.get("startAt"),d.get("startAt").asText());
    assertTrue(d.get("exam").get("enabled").asBoolean());
    assertEquals(0,count("training_audience","training_id=?",id));assertEquals(0,count("assessment_task","created_by=?",owner));
    assertEquals(0,count("learner_paper_binding","owner_id=?",owner));
    var dash=mvc.perform(get("/management/dashboard").header("Authorization",auth)).andReturn().getResponse();
    assertEquals(200,dash.getStatus());assertEquals(0,json.readTree(dash.getContentAsString()).at("/data/overview/trainingCount").asInt());
    assertEquals(404,mvc.perform(get("/public/trainings/"+id+"/exam")).andReturn().getResponse().getStatus());
    assertEquals(400,mvc.perform(post("/management/trainings/"+id+"/end").header("Authorization",auth)).andReturn().getResponse().getStatus());
    var again=draft(c,"test-request-one");assertEquals(id,again.get("id").asLong());assertEquals(1,count("training","created_by=?",owner));
    delete(id,200);assertEquals(0,count("training","id=?",id));delete(id,404);
  }
  @Test void publishingOldDatedDraftCreatesRosterOnceAndStaleSaveIsRejected() throws Exception {
    var d=draft(draftConfig(),"test-publish-once");long id=d.get("id").asLong();var c=complete(d);
    var saved=put(id,c,200);assertEquals("PUBLISHED",saved.get("publicationStatus").asText());
    assertEquals(1,count("training_audience","training_id=?",id));
    put(id,c,400);assertEquals(1,count("training_audience","training_id=?",id));
    assertEquals(id,draft(draftConfig(),"test-publish-once").get("id").asLong());
    delete(id,200);assertEquals(0,count("training_audience","training_id=?",id));
  }
  @Test void invalidPublishKeepsDraftWithoutExamOrRoster() throws Exception {
    var d=draft(draftConfig(),"test-invalid-save");long id=d.get("id").asLong();var c=complete(d);
    c.put("exam",Map.of("enabled",true));put(id,c,400);
    assertEquals("DRAFT",db.queryForObject("SELECT publication_status FROM training WHERE id=?",String.class,id));
    assertEquals(0,count("training_audience","training_id=?",id));assertEquals(0,count("assessment_task","created_by=?",owner));
  }
  @Test void deletingUpcomingWithDocumentsPreservesSharedVideoAndOtherTraining() throws Exception {
    var d=draft(draftConfig(),"test-delete-files");long id=d.get("id").asLong();put(id,complete(d),200);
    long other=insert("INSERT INTO training(name,questions_json,created_by) VALUES('保留培训','[]',?)",owner);
    for(long training:new long[]{id,other}) insert("INSERT INTO training_video(training_id,title,storage_path,content_type) VALUES(?,'共享视频','shared-draft-test.mp4','video/mp4')",training);
    long material=insert("INSERT INTO training_material(training_id,title,material_type,storage_key,page_count,preview_status) VALUES(?,'文档','PDF','draft-test-document.pdf',1,'READY')",id);
    db.update("INSERT INTO training_material_page(material_id,page_number) VALUES(?,1)",material);
    delete(id,200); assertEquals(0,count("training_material","id=?",material));assertEquals(1,count("training_video","training_id=?",other));
  }
  @Test void startBoundaryAndExistingLearningBlockDeletion() throws Exception {
    var d=draft(draftConfig(),"test-boundaries");long id=d.get("id").asLong();put(id,complete(d),200);
    db.update("UPDATE training SET start_at=DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 8 HOUR) WHERE id=?",id);
    delete(id,400);assertEquals(1,count("training","id=?",id));
    db.update("UPDATE training SET start_at=DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 9 HOUR) WHERE id=?",id);
    insert("INSERT INTO candidate_learning_session(training_id,employee_id,candidate_name,phone,token) VALUES(?,?,'草稿测试学员','19999999999',?)",id,employee,UUID.randomUUID().toString());
    delete(id,400);assertEquals(1,count("training","id=?",id));
  }
  @Test void otherTenantCannotEditOrDeleteDraft() throws Exception {
    var d=draft(draftConfig(),"test-tenant-draft");long id=d.get("id").asLong();
    long other=insert("INSERT INTO app_user(name,phone,password_hash,created_at,updated_at) VALUES('other',?,'unused',NOW(),NOW())",UUID.randomUUID().toString().substring(0,12));
    auth="Bearer "+tokens.issue(new AccountIdentity(other,AccountType.ADMIN,other)).accessToken();
    delete(id,404);put(id,complete(d),404);
    assertEquals(1,count("training","id=?",id));
  }
  @Test
  @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
  void failedMaterialValidationRollsBackDraftAndRequestKey() throws Exception {
    try {
    var response=mvc.perform(multipart("/management/trainings/drafts")
      .file(new MockMultipartFile("training","","application/json",json.writeValueAsBytes(draftConfig())))
      .file(new MockMultipartFile("requestId","","text/plain","test-rollback-upload".getBytes()))
      .file(new MockMultipartFile("materialTimings","","application/json","[[]]".getBytes()))
      .header("Authorization",auth)).andReturn().getResponse();
    assertEquals(400,response.getStatus());
    assertEquals(0,count("training","created_by=?",owner));
    // The same request key can be retried after rollback.
    var retried=draft(draftConfig(),"test-rollback-upload");
    assertEquals("DRAFT",retried.get("publicationStatus").asText());
    delete(retried.get("id").asLong(),200);
    } finally {
      db.update("DELETE FROM training WHERE created_by=?",owner);
      db.update("DELETE FROM organization_employee WHERE created_by=?",owner);
      db.update("DELETE FROM organization_department WHERE created_by=?",owner);
      db.update("DELETE FROM app_user WHERE id=?",owner);
    }
  }
  @Test void blankNameAndAnonymousDraftAreRejected() throws Exception {
    var c=draftConfig();c.put("name","   ");
    var response=mvc.perform(multipart("/management/trainings/drafts")
      .file(new MockMultipartFile("training","","application/json",json.writeValueAsBytes(c)))
      .file(new MockMultipartFile("requestId","","text/plain","test-blank-title".getBytes()))
      .header("Authorization",auth)).andReturn().getResponse();
    assertEquals(400,response.getStatus());assertEquals(0,count("training","created_by=?",owner));
    var anonymous=mvc.perform(multipart("/management/trainings/drafts")
      .file(new MockMultipartFile("training","","application/json",json.writeValueAsBytes(draftConfig())))
      .file(new MockMultipartFile("requestId","","text/plain","test-no-auth".getBytes()))).andReturn().getResponse();
    assertEquals(401,anonymous.getStatus());
  }

}
