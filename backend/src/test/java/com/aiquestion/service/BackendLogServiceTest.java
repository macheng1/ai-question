package com.aiquestion.service;
import static org.junit.jupiter.api.Assertions.*;
import com.aiquestion.common.BackendLogContext;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
class BackendLogServiceTest {
 @Test void cursorPaginationAndInvalidQueryAreHandled() {
  var service=new BackendLogService(10,30);service.attach();
  var log=LoggerFactory.getLogger("com.aiquestion.test.Cursor");
  try {
   BackendLogContext.begin("/test");BackendLogContext.bind(21);log.info("one");
   long cursor=service.read(21,0,null,null,null,1).nextCursor();
   log.warn("two");log.error("three");
   var next=service.read(21,cursor,null,null,null,1);
   assertEquals("two",next.entries().get(0).message());assertTrue(next.hasMore());
   assertEquals("three",service.read(21,next.nextCursor(),null,null,null,1).entries().get(0).message());
   assertThrows(com.aiquestion.common.BusinessException.class,()->service.read(21,0,"DEBUG",null,null,200));
   assertThrows(com.aiquestion.common.BusinessException.class,()->service.read(21,0,null,null,null,501));
  } finally { BackendLogContext.clear();service.detach(); }
 }
 @Test void logsAreBoundedScopedRedactedAndRequestContextIsCleared() {
  var service=new BackendLogService(3,30);service.attach();
  var log=LoggerFactory.getLogger("com.aiquestion.test.BackendLogServiceTest");
  try {
   BackendLogContext.begin("/api/management/test");BackendLogContext.bind(11);
   log.info("first");log.warn("password=secret-value");log.error("third");log.info("last");
   assertEquals(3,service.read(11,0,null,null,null,200).entries().size());
   assertFalse(service.read(11,0,null,null,null,200).entries().toString().contains("secret-value"));
   assertEquals(1,service.read(11,0,"ERROR",null,null,200).entries().size());
   assertTrue(service.read(12,0,null,null,null,200).entries().isEmpty());
   BackendLogContext.clear();log.info("unscoped");
   assertTrue(service.read(11,0,null,"unscoped",null,200).entries().isEmpty());
   BackendLogContext.begin("/api/management/maintenance/logs");BackendLogContext.bind(11);log.info("poll-request");
   assertTrue(service.read(11,0,null,"poll-request",null,200).entries().isEmpty());
  } finally { BackendLogContext.clear();service.detach(); }
 }
}
