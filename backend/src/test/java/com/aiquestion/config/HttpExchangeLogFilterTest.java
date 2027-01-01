package com.aiquestion.config;

import com.aiquestion.common.BackendLogContext;
import com.aiquestion.service.BackendLogService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class HttpExchangeLogFilterTest {
 @Test void dateBackfillPreviewDoesNotArchiveTheSubmittedRoster() {
  var filter=new HttpExchangeLogFilter(new BackendLogService(20,30));
  String base="/api/management/maintenance/effective-dates/";
  assertTrue(filter.shouldNotFilter(new MockHttpServletRequest("POST",base+"preview")));
  assertFalse(filter.shouldNotFilter(new MockHttpServletRequest("POST",base+"execute")));
 }
 @Test void recordsJsonWithoutChangingResponseAndRedactsSecrets() throws Exception {
  var logs=new BackendLogService(20,30);
  var filter=new HttpExchangeLogFilter(logs);
  var request=new MockHttpServletRequest("POST","/api/management/example");
  request.setContentType("application/json");request.setContent("{\"name\":\"测试\",\"password\":\"hidden-password\"}".getBytes(StandardCharsets.UTF_8));
  request.addHeader("Authorization","Bearer hidden-token");request.setQueryString("page=1&ticket=hidden-ticket");
  var response=new MockHttpServletResponse();
  BackendLogContext.begin(request.getRequestURI());
  try {
   filter.doFilter(request,response,(req,res)->{
    BackendLogContext.bind(1);req.getInputStream().readAllBytes();
    res.setContentType("application/json");res.setCharacterEncoding("UTF-8");
    res.getWriter().write("{\"success\":true,\"data\":{\"name\":\"测试\",\"token\":\"private-token\"}}");
   });
   assertTrue(response.getContentAsString().contains("private-token"));
   var entries=logs.read(1,0,null,null,null,20).entries();
   assertEquals(1,entries.size());
   var detail=entries.get(0).http();assertNotNull(detail);
   assertTrue(detail.requestBody().contains("测试"));assertTrue(detail.responseBody().contains("success"));
   assertFalse(detail.toString().contains("hidden-password"));assertFalse(detail.toString().contains("private-token"));
   assertFalse(detail.toString().contains("hidden-token"));assertFalse(detail.toString().contains("hidden-ticket"));
   assertTrue(logs.read(2,0,null,null,null,20).entries().isEmpty());
  } finally {BackendLogContext.clear();}
 }
 @Test void binaryStreamsPassThroughWithoutBodyCapture() throws Exception {
  var logs=new BackendLogService(20,30);var filter=new HttpExchangeLogFilter(logs);
  var request=new MockHttpServletRequest("GET","/api/video-playback/1");
  var response=new MockHttpServletResponse();byte[] bytes=new byte[200000];
  BackendLogContext.begin(request.getRequestURI());
  try {
   filter.doFilter(request,response,(req,res)->{BackendLogContext.bind(1);res.setContentType("video/mp4");res.getOutputStream().write(bytes);});
   assertArrayEquals(bytes,response.getContentAsByteArray());
   assertTrue(logs.read(1,0,null,null,null,20).entries().get(0).http().responseBody().contains("未采集"));
  } finally {BackendLogContext.clear();}
 }

 @Test void oversizedJsonIsNotRetainedButClientGetsEveryByte() throws Exception {
  var logs=new BackendLogService(20,30);var filter=new HttpExchangeLogFilter(logs);
  var request=new MockHttpServletRequest("GET","/api/management/example");var response=new MockHttpServletResponse();
  String json="{\"value\":\""+"a".repeat(40000)+"\",\"password\":\"private-value\"}";
  BackendLogContext.begin(request.getRequestURI());
  try {
   filter.doFilter(request,response,(req,res)->{BackendLogContext.bind(1);res.setContentType("application/json");res.getOutputStream().write(json.getBytes(StandardCharsets.UTF_8));});
   assertEquals(json,response.getContentAsString());
   assertTrue(logs.read(1,0,null,null,null,20).entries().get(0).http().responseBody().contains("32 KiB"));
  } finally {BackendLogContext.clear();}
 }
 @Test void resetDiscardsOldResponseAndDoesNotCommitResponse() throws Exception {
  var logs=new BackendLogService(20,30);var filter=new HttpExchangeLogFilter(logs);
  var request=new MockHttpServletRequest("GET","/api/management/example");var response=new MockHttpServletResponse();
  BackendLogContext.begin(request.getRequestURI());
  try {
   filter.doFilter(request,response,(req,res)->{BackendLogContext.bind(1);res.setContentType("application/json");res.getOutputStream().write("wrong".getBytes());res.resetBuffer();res.getOutputStream().write("{\"ok\":true}".getBytes());});
   assertFalse(response.isCommitted());assertEquals("{\"ok\":true}",response.getContentAsString());
   assertFalse(logs.read(1,0,null,null,null,20).entries().get(0).http().responseBody().contains("wrong"));
  } finally {BackendLogContext.clear();}
 }
 @Test void unauthenticatedAndPollingRequestsAreNotCaptured() throws Exception {
  var logs=new BackendLogService(20,30);var filter=new HttpExchangeLogFilter(logs);
  for(String path:new String[]{"/api/management/example","/api/management/maintenance/logs"}) {
   BackendLogContext.begin(path);
   try {filter.doFilter(new MockHttpServletRequest("GET",path),new MockHttpServletResponse(),(req,res)->{if(path.endsWith("logs"))BackendLogContext.bind(1);});}
   finally {BackendLogContext.clear();}
  }
  assertTrue(logs.read(1,0,null,null,null,20).entries().isEmpty());
 }
 @Test void failuresPropagateAndAreCapturedWithoutExceptionSecrets() throws Exception {
  var logs=new BackendLogService(20,30);var filter=new HttpExchangeLogFilter(logs);
  BackendLogContext.begin("/api/management/example");
  try {
   assertThrows(IllegalStateException.class,()->filter.doFilter(new MockHttpServletRequest("GET","/api/management/example"),new MockHttpServletResponse(),(req,res)->{BackendLogContext.bind(1);throw new IllegalStateException("password=secret");}));
   var entry=logs.read(1,0,null,null,null,20).entries().get(0);
   assertEquals("IllegalStateException",entry.http().failure());assertFalse(entry.toString().contains("password=secret"));
  } finally {BackendLogContext.clear();}
 }
}
