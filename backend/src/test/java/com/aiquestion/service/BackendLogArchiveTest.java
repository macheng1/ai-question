package com.aiquestion.service;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
class BackendLogArchiveTest {
 @TempDir Path dir;
 BackendLogService.Entry entry(long id,String message) {return new BackendLogService.Entry(id,System.currentTimeMillis(),"INFO","com.aiquestion.Test","trace-"+id,message,null);}
 @Test void persistsAcrossRestartAndIsolatesTenantsWithCursor() throws Exception {
  var a=new BackendLogArchive(new ObjectMapper(),dir.toString(),7,1000000,true);
  a.start();a.offer(1,entry(1,"video one"));a.offer(2,entry(2,"secret tenant"));a.offer(1,entry(3,"video two"));a.close();
  var b=new BackendLogArchive(new ObjectMapper(),dir.toString(),7,1000000,true);b.start();
  try {
   long end=System.currentTimeMillis()+1000;
   var first=b.read(1,end-60000,end,null,"video",null,null,1);
   assertEquals(1,first.entries().size());assertTrue(first.hasMore());
   var next=b.read(1,end-60000,end,null,"video",null,first.nextCursor(),10);
   assertEquals(1,next.entries().size());assertEquals("video two",next.entries().get(0).message());
   assertEquals(1,b.read(2,end-60000,end,null,null,null,null,10).entries().size());
   assertEquals(1,b.read(1,end-60000,end,null,null,"trace-3",null,10).entries().size());
   assertThrows(com.aiquestion.common.BusinessException.class,()->b.read(1,0,end,null,null,null,"../../etc/passwd",10));
  } finally {b.close();}
 }
 @Test void rejectsInvalidRangeAndReportsDisabledArchive() {
  var a=new BackendLogArchive(new ObjectMapper(),dir.toString(),7,1000000,false);a.start();
  try {assertFalse(a.read(1,1,2,null,null,null,null,10).enabled());
   assertThrows(com.aiquestion.common.BusinessException.class,()->a.read(1,5,2,null,null,null,null,10));
  }finally{a.close();}
 }

 @Test void prunesExpiredAndOverBudgetFilesAndSkipsCorruptRows() throws Exception {
  var a=new BackendLogArchive(new ObjectMapper(),dir.toString(),7,1000000,true);a.start();a.offer(1,entry(1,"kept"));a.close();
  Path file;try(var paths=Files.list(dir.resolve("1"))){file=paths.findFirst().orElseThrow();}
  Files.writeString(file,"not-json\n",StandardOpenOption.APPEND);
  var b=new BackendLogArchive(new ObjectMapper(),dir.toString(),7,1000000,true);
  assertEquals(1,b.read(1,System.currentTimeMillis()-60000,System.currentTimeMillis()+1000,null,null,null,null,10).entries().size());
  Files.setLastModifiedTime(file,java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()-8L*86400000));
  b.prune();assertFalse(Files.exists(file));
  var c=new BackendLogArchive(new ObjectMapper(),dir.toString(),7,1024,true);c.start();c.offer(1,entry(2,"x".repeat(2000)));c.close();
  try(var paths=Files.list(dir.resolve("1"))){assertEquals(0,paths.count());}
 }
 @Test void capturesRedactedMessagesAndExcludesLogQueries() throws Exception {
  var a=new BackendLogArchive(new ObjectMapper(),dir.toString(),7,1000000,true);a.start();
  var service=new BackendLogService(10,30);service.setArchive(a);service.attach();
  try {
   com.aiquestion.common.BackendLogContext.begin("/api/test");com.aiquestion.common.BackendLogContext.bind(8);
   org.slf4j.LoggerFactory.getLogger("com.aiquestion.ArchiveTest").warn("password=my-secret");
   com.aiquestion.common.BackendLogContext.begin("/api/management/maintenance/logs/history");com.aiquestion.common.BackendLogContext.bind(8);
   org.slf4j.LoggerFactory.getLogger("com.aiquestion.ArchiveTest").info("must-not-archive");
  }finally{com.aiquestion.common.BackendLogContext.clear();service.detach();a.close();}
  long end=System.currentTimeMillis()+1000;
  var rows=a.read(8,end-60000,end,null,null,null,null,10).entries();
  assertEquals(1,rows.size());assertFalse(rows.toString().contains("my-secret"));
 }

 @Test void writeFailureDoesNotEscapeAndIsVisible() throws Exception {
  Path blocked=dir.resolve("blocked");Files.writeString(blocked,"not a directory");
  var a=new BackendLogArchive(new ObjectMapper(),blocked.toString(),7,1000000,true);
  a.start();assertDoesNotThrow(()->a.offer(1,entry(1,"business request")));a.close();
  long end=System.currentTimeMillis()+1000;
  var page=a.read(1,end-60000,end,null,null,null,null,10);
  assertEquals(1,page.dropped());assertFalse(page.warning().isBlank());
 }
 @Test void doesNotFollowTenantDirectorySymlink() throws Exception {
  Path elsewhere=Files.createDirectory(dir.resolve("elsewhere"));
  Files.createSymbolicLink(dir.resolve("3"),elsewhere);
  var a=new BackendLogArchive(new ObjectMapper(),dir.toString(),7,1000000,true);a.start();a.offer(3,entry(1,"never written"));a.close();
  try(var files=Files.list(elsewhere)){assertEquals(0,files.count());}
  long end=System.currentTimeMillis()+1000;
  assertTrue(a.read(3,end-60000,end,null,null,null,null,10).entries().isEmpty());
 }
}
