package com.aiquestion.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.aiquestion.common.BackendLogContext;
import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.*;
import java.util.regex.Pattern;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Bounded recent application logs; never opens arbitrary files or exposes global logs. */
@Service
public class BackendLogService {
 public record HttpDetail(String method,String uri,String query,String requestHeaders,String requestBody,
     int status,String responseHeaders,String responseBody,long durationMs,long responseBytes,String failure) {}
 public record Entry(long id,long time,String level,String logger,String traceId,String message,HttpDetail http) {}
 public record Batch(String instance,long startedAt,long nextCursor,boolean hasMore,int retentionMinutes,List<Entry> entries) {}
 private record Owned(long owner,Entry entry) {}
 private final ArrayDeque<Owned> entries=new ArrayDeque<>();
 private final int capacity,minutes;
 private final String instance=UUID.randomUUID().toString();
 private final long startedAt=System.currentTimeMillis();
 private long sequence;
 private long retainedChars;
 private static final long MAX_RETAINED_CHARS=8L*1024*1024;
 private AppenderBase<ILoggingEvent> appender;
 private BackendLogArchive archive;
 @org.springframework.beans.factory.annotation.Autowired
 public void setArchive(BackendLogArchive archive) {this.archive=archive;}
 private static final Pattern SECRET=Pattern.compile("(?i)(password|passwd|secret|authorization|access.?key|token|ticket|signature|credential)");
 private static final Pattern JWT=Pattern.compile("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");
 public BackendLogService(@Value("${maintenance.logs.capacity:2000}") int capacity,
     @Value("${maintenance.logs.retention-minutes:30}") int minutes) {
  this.capacity=Math.max(1,Math.min(capacity,10000));this.minutes=Math.max(1,Math.min(minutes,120));
 }
 @PostConstruct public void attach() {
  if (!(LoggerFactory.getILoggerFactory() instanceof LoggerContext context)) return;
  appender=new AppenderBase<>() { protected void append(ILoggingEvent event) { capture(event); } };
  appender.setContext(context);appender.setName("enterprise-recent-logs-"+instance);appender.start();
  context.getLogger(Logger.ROOT_LOGGER_NAME).addAppender(appender);
 }
 @PreDestroy public void detach() {
  if(appender!=null && LoggerFactory.getILoggerFactory() instanceof LoggerContext context) {
   context.getLogger(Logger.ROOT_LOGGER_NAME).detachAppender(appender);appender.stop();
  }
 }
 private synchronized void capture(ILoggingEvent event) {
  Long owner=BackendLogContext.owner();
  if(owner==null || !event.getLoggerName().startsWith("com.aiquestion.") || event.getLevel().toInt()<20000) return;
  String message=event.getFormattedMessage();
  var error=event.getThrowableProxy();
  if(error!=null) {
   // Stack locations are useful, but exception messages may contain SQL parameters or credentials.
   var text=new StringBuilder(message==null?"":message).append("\n").append(error.getClassName());
   var frames=error.getStackTraceElementProxyArray();
   if(frames!=null) for(int i=0;i<Math.min(8,frames.length);i++) text.append("\n").append(frames[i]);
   message=text.toString();
  }
  String trace=safe(event.getMDCPropertyMap().getOrDefault("traceId",BackendLogContext.trace()));
  entries.addLast(new Owned(owner,new Entry(++sequence,event.getTimeStamp(),event.getLevel().toString(),event.getLoggerName(),trace,safe(message),null)));
  if(archive!=null)archive.offer(owner,entries.peekLast().entry);
  retainedChars+=weight(entries.peekLast().entry);
  prune();
 }
 public synchronized void recordHttp(String trace,HttpDetail detail) {
  Long owner=BackendLogContext.owner();if(owner==null)return;
  String message=detail.method()+" "+detail.uri()+" status="+detail.status()+" durationMs="+detail.durationMs();
  entries.addLast(new Owned(owner,new Entry(++sequence,System.currentTimeMillis(),detail.status()>=500 || !detail.failure().isEmpty()?"ERROR":"INFO",
      "com.aiquestion.http",safe(trace),message,detail)));
  if(archive!=null)archive.offer(owner,entries.peekLast().entry);
  retainedChars+=weight(entries.peekLast().entry);
  prune();
 }
 private static long weight(Entry entry) {return entry.message().length()+(entry.http()==null?0:entry.http().toString().length());}
 private void prune() {
  long cutoff=System.currentTimeMillis()-minutes*60000L;
  while(!entries.isEmpty() && (entries.size()>capacity || retainedChars>MAX_RETAINED_CHARS || entries.peekFirst().entry.time()<cutoff)) retainedChars-=weight(entries.removeFirst().entry);
 }
 public synchronized Batch read(long owner,long after,String level,String keyword,String traceId,int limit) {
  if(after<0 || limit<1 || limit>500 || level!=null && !Set.of("INFO","WARN","ERROR").contains(level)) bad();
  String query=keyword==null?"":keyword.trim();String trace=traceId==null?"":traceId.trim();
  if(query.length()>160 || trace.length()>160) bad();
  prune();
  var owned=entries.stream().filter(e->e.owner==owner && e.entry.id()>after).map(Owned::entry).toList();
  var matches=owned.stream().filter(e->(level==null || level.equals(e.level()))
      && (trace.isEmpty() || trace.equals(e.traceId()))
      && (query.isEmpty() || (e.message()+" "+e.logger()).toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT)))).toList();
  List<Entry> result=after==0 ? matches.subList(Math.max(0,matches.size()-limit),matches.size()) : matches.subList(0,Math.min(limit,matches.size()));
  boolean more=after>0 && matches.size()>limit;
  long cursor=more ? result.get(result.size()-1).id() : owned.isEmpty()?after:owned.get(owned.size()-1).id();
  return new Batch(instance,startedAt,cursor,more,minutes,result);
 }
 static String safe(String value) {
  if(value==null) return "";
  String source=value.length()>8192?value.substring(0,8192):value;
  var lines=new ArrayList<String>();
  for(String line:source.split("\\R",-1)) {
   if(SECRET.matcher(line).find()) lines.add("[含敏感字段，此行已隐藏]");
   else lines.add(JWT.matcher(line).replaceAll("[凭证已隐藏]")
       .replaceAll("https?://[^\\s?]+\\?[^\\s]+","[链接查询参数已隐藏]")
       .replaceAll("(?<![0-9])1[3-9][0-9]{9}(?![0-9])","[手机号已隐藏]")
       .replaceAll("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}","[邮箱已隐藏]")
       .replaceAll("[\\p{Cntrl}&&[^\\t]]"," "));
  }
  String result=String.join("\n",lines);
  return result.length()>2048?result.substring(0,2048)+"…[已截断]":result;
 }
 private static void bad() { throw new BusinessException(ErrorCode.BAD_REQUEST,"日志筛选参数无效"); }
}
