package com.aiquestion.config;

import com.aiquestion.common.BackendLogContext;
import com.aiquestion.service.BackendLogService;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.net.URLDecoder;
import java.util.*;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingRequestWrapper;

/** Bounded observation only: responses are written through immediately, never buffered for replay. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class HttpExchangeLogFilter extends OncePerRequestFilter {
 private static final int LIMIT=32768;
 private static final ObjectMapper JSON=new ObjectMapper();
 private final BackendLogService logs;
 public HttpExchangeLogFilter(BackendLogService logs) { this.logs=logs; }
 @Override protected boolean shouldNotFilter(HttpServletRequest r) {
  // A roster can include people who do not belong to the enterprise. Do not archive either body.
  return r.getRequestURI().contains("/management/maintenance/logs")
      || r.getRequestURI().endsWith("/management/maintenance/effective-dates/preview");
 }
 @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain) throws IOException,ServletException {
  boolean capture=textual(request.getContentType());
  var cached=capture?new ContentCachingRequestWrapper(request,LIMIT):null;
  var output=new ObservedResponse(response);long start=System.nanoTime();String failure="";
  try { chain.doFilter(cached==null?request:cached,output); }
  catch(IOException|ServletException|RuntimeException ex) { failure=ex.getClass().getSimpleName();throw ex; }
  finally {
   // Never flush/commit the servlet response as a side effect of logging.
   if(BackendLogContext.owner()!=null) try {
    var detail=new BackendLogService.HttpDetail(request.getMethod(),request.getRequestURI(),
      query(request.getQueryString()),requestHeaders(request),
      cached==null?"[未采集：非 JSON/文本请求体]":body(cached.getContentAsByteArray(),request.getContentType(),request.getContentLengthLong()>LIMIT),
      response.getStatus(),responseHeaders(response),
      request.isAsyncStarted()?"[未采集：异步响应]":output.describe(),
      (System.nanoTime()-start)/1000000,output.count, failure);
    logs.recordHttp(response.getHeader("X-Trace-Id"),detail);
   } catch(Exception ignored) { /* Observability must not fail a business request. */ }
  }
 }
 private static boolean textual(String type) { return type!=null && (type.toLowerCase(Locale.ROOT).contains("json") || type.toLowerCase(Locale.ROOT).startsWith("text/")); }
 private static boolean secret(String key) { return key.toLowerCase(Locale.ROOT).matches(".*(password|passwd|secret|authorization|cookie|token|ticket|signature|credential|access.?key|api.?key).*"); }
 private static String clean(String value) {
  if(value==null)return "";
  return value.replaceAll("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+","[凭证已隐藏]")
    .replaceAll("https?://[^\\s\"?]+\\?[^\\s\"]+","[链接查询参数已隐藏]")
    .replaceAll("(?<![0-9])1[3-9][0-9]{9}(?![0-9])","[手机号已隐藏]")
    .replaceAll("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}","[邮箱已隐藏]");
 }
 private static JsonNode redact(JsonNode node,int depth) {
  if(depth>40)return TextNode.valueOf("[嵌套过深已省略]");
  if(node.isObject()) { var out=JSON.createObjectNode();node.fields().forEachRemaining(e->out.set(e.getKey(),secret(e.getKey())?TextNode.valueOf("[已脱敏]"):redact(e.getValue(),depth+1)));return out; }
  if(node.isArray()) {var out=JSON.createArrayNode();for(var item:node)out.add(redact(item,depth+1));return out;}
  return node.isTextual()?TextNode.valueOf(clean(node.asText())):node;
 }
 private static String body(byte[] bytes,String type,boolean truncated) {
  if(truncated || bytes.length>=LIMIT)return "[正文超过 32 KiB，未展示；避免截断 JSON 导致敏感字段泄露]";
  if(bytes.length==0)return "[空正文或业务未读取请求体]";
  if(type!=null && type.toLowerCase(Locale.ROOT).contains("json")) try { return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(redact(JSON.readTree(bytes),0)); }catch(Exception ignored){return "[无法解析 JSON，未展示正文]";}
  return "[未展示非 JSON 文本正文]";
 }
 private static String query(String source) {
  if(source==null)return "";if(source.length()>LIMIT)return "[查询参数过长，未展示]";
  var result=new LinkedHashMap<String,Object>();
  try { for(String pair:source.split("&")) {var kv=pair.split("=",2);String key=URLDecoder.decode(kv[0],StandardCharsets.UTF_8);String value=kv.length>1?URLDecoder.decode(kv[1],StandardCharsets.UTF_8):"";result.put(key,secret(key)?"[已脱敏]":clean(value));}return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(result); }
  catch(Exception ex){return "[查询参数无法解析]";}
 }
 private static final Set<String> VISIBLE_HEADERS=Set.of("accept","content-type","content-length","content-range","range","accept-ranges","cache-control","connection","user-agent","x-trace-id","origin","host","content-encoding","transfer-encoding");
 private static String headers(Map<String,String> headers) {
  var safe=new LinkedHashMap<String,String>();int size=0;
  for(var entry:headers.entrySet()){size+=entry.getKey().length()+entry.getValue().length();if(size>LIMIT){safe.put("省略","请求头总长度超过上限");break;}
   safe.put(entry.getKey(),VISIBLE_HEADERS.contains(entry.getKey().toLowerCase(Locale.ROOT))?clean(entry.getValue()):"[已隐藏]");}
  try{return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(safe);}catch(Exception ex){return "{}";}
 }
 private static String requestHeaders(HttpServletRequest request) {var map=new LinkedHashMap<String,String>();Collections.list(request.getHeaderNames()).forEach(k->map.put(k,String.join(", ",Collections.list(request.getHeaders(k)))));return headers(map);}
 private static String responseHeaders(HttpServletResponse response) {var map=new LinkedHashMap<String,String>();response.getHeaderNames().forEach(k->map.put(k,String.join(", ",response.getHeaders(k))));return headers(map);}
 private static final class ObservedResponse extends HttpServletResponseWrapper {
  private final ByteArrayOutputStream sample=new ByteArrayOutputStream();private long count;private ServletOutputStream stream;private PrintWriter writer;
  ObservedResponse(HttpServletResponse response){super(response);}
  private void observe(byte[] bytes,int off,int length){count+=length;if(textual(getContentType()) && sample.size()<LIMIT)sample.write(bytes,off,Math.min(length,LIMIT-sample.size()));}
  private ServletOutputStream output() throws IOException {
   if(stream==null){var delegate=super.getOutputStream();stream=new ServletOutputStream(){
    public boolean isReady(){return delegate.isReady();}public void setWriteListener(WriteListener listener){delegate.setWriteListener(listener);}
    public void write(int b)throws IOException {delegate.write(b);observe(new byte[]{(byte)b},0,1);}
    public void write(byte[] b,int o,int n)throws IOException {delegate.write(b,o,n);observe(b,o,n);}
    public void flush()throws IOException {delegate.flush();}public void close()throws IOException {delegate.close();}
   };}return stream;
  }
  @Override public ServletOutputStream getOutputStream()throws IOException {if(writer!=null)throw new IllegalStateException("Writer already used");return output();}
  @Override public PrintWriter getWriter()throws IOException {
   if(stream!=null && writer==null)throw new IllegalStateException("Stream already used");
   if(writer==null){var delegate=super.getWriter();writer=new PrintWriter(new Writer(){
    public void write(char[] chars,int off,int len){delegate.write(chars,off,len);byte[] bytes=new String(chars,off,len).getBytes(StandardCharsets.UTF_8);observe(bytes,0,bytes.length);}
    public void flush(){delegate.flush();}public void close(){delegate.close();}
   });}return writer;
  }
  @Override public void resetBuffer(){super.resetBuffer();sample.reset();count=0;}
  @Override public void reset(){super.reset();sample.reset();count=0;stream=null;writer=null;}
  String describe(){return textual(getContentType())?body(sample.toByteArray(),getContentType(),count>LIMIT):"[未采集：二进制/文件/视频响应，已写入 "+count+" 字节]";}
 }
}
