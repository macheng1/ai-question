package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/** Stores only entries already attributed and redacted by BackendLogService. */
@Service
public class BackendLogArchive {
 public record Page(boolean enabled,int retentionDays,long maxBytes,long dropped,String warning,
                    String nextCursor,boolean hasMore,List<BackendLogService.Entry> entries) {}
 private record Pending(long owner,BackendLogService.Entry entry) {}
 private final ObjectMapper json;
 private final Path root;
 private final int days;
 private final long maxBytes;
 private final boolean enabled;
 private final BlockingQueue<Pending> queue=new ArrayBlockingQueue<>(128);
 private final AtomicLong dropped=new AtomicLong();
 private final String instance=UUID.randomUUID().toString();
 private volatile String warning="";
 private volatile boolean accepting;
 private ScheduledExecutorService worker;
 private final Map<Long,Path> active=new HashMap<>();
 private long lastPrune;
 private static final long FILE_BYTES=8L*1024*1024,SCAN_BYTES=4L*1024*1024;
 private static final int LINE_BYTES=512*1024;
 public BackendLogArchive(ObjectMapper json,
    @Value("${maintenance.logs.archive.directory:data/backend-log-history}") String directory,
    @Value("${maintenance.logs.archive.retention-days:7}") int days,
    @Value("${maintenance.logs.archive.max-bytes:2147483648}") long maxBytes,
    @Value("${maintenance.logs.archive.enabled:true}") boolean enabled) {
  this.json=json;this.root=Path.of(directory).toAbsolutePath().normalize();
  this.days=Math.max(1,Math.min(days,90));this.maxBytes=Math.max(1024,maxBytes);this.enabled=enabled;
 }
 @PostConstruct public void start() {
  if(!enabled)return;
  try {Files.createDirectories(root);if(Files.isSymbolicLink(root))throw new IOException("invalid root");}
  catch(IOException e){warning="历史日志目录不可写，请检查持久化目录和权限";}
  accepting=true;
  worker=Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"backend-log-archive");t.setDaemon(true);return t;});
  worker.scheduleWithFixedDelay(this::drain,0,200,TimeUnit.MILLISECONDS);
 }
 public void offer(long owner,BackendLogService.Entry entry) {
  if(!enabled || owner<=0)return;
  if(!accepting || !queue.offer(new Pending(owner,entry)))dropped.incrementAndGet();
 }
 private void drain() {
  try {
   if(System.currentTimeMillis()-lastPrune>60000){prune();lastPrune=System.currentTimeMillis();}
   Pending p;int count=0;
   while(count++<128 && (p=queue.poll())!=null) {
    try {write(p);}
    catch(Exception e){dropped.incrementAndGet();warning="部分历史日志写入失败，请检查磁盘容量和目录权限";}
   }
  }catch(Exception e){warning="历史日志目录维护失败，请检查磁盘和目录权限";}
 }
 private void write(Pending pending) throws IOException {
  Path dir=root.resolve(Long.toString(pending.owner()));
  Files.createDirectories(dir);
  if(Files.isSymbolicLink(root)||Files.isSymbolicLink(dir))throw new IOException("invalid directory");
  byte[] line=(json.writeValueAsString(pending.entry())+"\n").getBytes(StandardCharsets.UTF_8);
  if(line.length>LINE_BYTES)throw new IOException("entry too large");
  Path file=active.get(pending.owner());long now=System.currentTimeMillis();
  if(file==null || !Files.exists(file,LinkOption.NOFOLLOW_LINKS) || Files.size(file)+line.length>FILE_BYTES
      || Long.parseLong(file.getFileName().toString().substring(0,13))/86400000!=now/86400000) {
   file=dir.resolve(String.format("%013d",now)+"-"+instance+"-"+UUID.randomUUID()+".jsonl");active.put(pending.owner(),file);
  }
  if(Files.isSymbolicLink(file))throw new IOException("invalid file");
  Files.write(file,line,StandardOpenOption.CREATE,StandardOpenOption.APPEND,LinkOption.NOFOLLOW_LINKS);
 }
 private List<Path> files(Path dir) throws IOException {
  if(!Files.isDirectory(dir,LinkOption.NOFOLLOW_LINKS)||Files.isSymbolicLink(root))return List.of();
  try(var paths=Files.list(dir)) {return paths.filter(p->validName(p.getFileName().toString())&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS))
     .sorted(Comparator.comparing(p->p.getFileName().toString())).toList();}
 }
 private static boolean validName(String name){return name.matches("[0-9]{13}-[a-f0-9-]{36}-[a-f0-9-]{36}\\.jsonl");}
 void prune() throws IOException {
  if(!Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS))return;
  List<Path> all=new ArrayList<>();
  try(var dirs=Files.list(root)){for(Path dir:dirs.filter(p->p.getFileName().toString().matches("[0-9]+")&&Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS)).toList())all.addAll(files(dir));}
  long cutoff=System.currentTimeMillis()-days*86400000L;
  for(var iterator=all.iterator();iterator.hasNext();) {Path p=iterator.next();if(Files.getLastModifiedTime(p,LinkOption.NOFOLLOW_LINKS).toMillis()<cutoff){Files.deleteIfExists(p);iterator.remove();}}
  all.sort(Comparator.comparing(p->p.getFileName().toString()));
  long size=0;for(Path p:all)size+=Files.size(p);
  for(Path p:all){if(size<=maxBytes)break;long bytes=Files.size(p);Files.deleteIfExists(p);size-=bytes;warning="历史日志达到容量上限，较早记录已清理";}
 }
 private static void bad(){throw new BusinessException(ErrorCode.BAD_REQUEST,"历史日志筛选或游标无效，请重新查询");}
 private Page page(String cursor,boolean more,List<BackendLogService.Entry> rows,String extra) {
  return new Page(enabled,days,maxBytes,dropped.get(),extra.isEmpty()?warning:extra,cursor,more,rows);
 }
 public Page read(long owner,long from,long to,String level,String keyword,String trace,String cursor,int limit) {
  if(owner<=0||from<0||to<=from||to-from>days*86400000L||limit<1||limit>200
     ||level!=null&&!Set.of("INFO","WARN","ERROR").contains(level))bad();
  String query=keyword==null?"":keyword.trim().toLowerCase(Locale.ROOT),tid=trace==null?"":trace.trim();
  if(query.length()>160||tid.length()>160)bad();
  String resume="";long offset=0;
  if(cursor!=null&&!cursor.isBlank()) {
   try {if(cursor.length()>300)bad();String[] parts=new String(Base64.getUrlDecoder().decode(cursor),StandardCharsets.UTF_8).split(":",-1);
    if(parts.length!=2||!validName(parts[0]))bad();resume=parts[0];offset=Long.parseLong(parts[1]);if(offset<0)bad();
   }catch(IllegalArgumentException e){bad();}
  }
  if(!enabled)return page(null,false,List.of(),"历史日志保存未开启");
  List<BackendLogService.Entry> result=new ArrayList<>();long scanned=0;String next=null;
  try {
   var files=files(root.resolve(Long.toString(owner)));
   if(!resume.isEmpty()&&files.stream().noneMatch(p->p.getFileName().toString().equals(decodeName(cursor))))
    return page(null,false,List.of(),"上次查询文件已清理，请重新查询");
   for(int index=0;index<files.size();index++) {
    Path file=files.get(index);String name=file.getFileName().toString();
    if(name.compareTo(resume)<0)continue;
    long position=name.equals(resume)?offset:0;
    long size=Files.size(file);if(position>size)bad();
    try(var channel=Files.newByteChannel(file,Set.of(StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS))) {
     channel.position(position);
     var input=new BufferedInputStream(java.nio.channels.Channels.newInputStream(channel));
     while(position<size) {
      var bytes=new ByteArrayOutputStream();int value;boolean ended=false;long consumed=0;
      while((value=input.read())!=-1){consumed++;if(value=='\n'){ended=true;break;}if(bytes.size()<LINE_BYTES)bytes.write(value);}
      if(!ended)break;position+=consumed;scanned+=consumed;next=encode(name,position);
      if(consumed<=LINE_BYTES)try {
       var entry=json.readValue(bytes.toByteArray(),BackendLogService.Entry.class);
       if(entry.time()>=from && entry.time()<to && (level==null||level.equals(entry.level()))
         &&(tid.isEmpty()||tid.equals(entry.traceId()))
         &&(query.isEmpty()||(entry.message()+" "+entry.logger()).toLowerCase(Locale.ROOT).contains(query)))result.add(entry);
      }catch(Exception ignored){warning="历史日志中存在损坏记录，已跳过";}
      if(result.size()>=limit||scanned>=SCAN_BYTES)return page(next,position<size||index+1<files.size(),result,"");
     }
    }
   }
   return page(next,false,result,"");
  }catch(IOException e){throw new BusinessException(ErrorCode.BAD_REQUEST,"历史日志读取失败或文件已清理，请重新查询并检查目录权限");}
 }
 private static String decodeName(String cursor){return new String(Base64.getUrlDecoder().decode(cursor),StandardCharsets.UTF_8).split(":")[0];}
 private static String encode(String file,long offset){return Base64.getUrlEncoder().withoutPadding().encodeToString((file+":"+offset).getBytes(StandardCharsets.UTF_8));}
 @PreDestroy public void close() {
  accepting=false;if(worker==null)return;worker.shutdown();
  try {if(worker.awaitTermination(5,TimeUnit.SECONDS)){while(!queue.isEmpty())drain();prune();}else{dropped.addAndGet(queue.size());worker.shutdownNow();}}
  catch(InterruptedException e){Thread.currentThread().interrupt();}catch(IOException e){warning="历史日志关闭维护失败";}
 }
}
