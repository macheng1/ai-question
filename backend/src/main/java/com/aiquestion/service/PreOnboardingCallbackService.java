package com.aiquestion.service;

import com.aiquestion.repository.PreOnboardingIntegrationRepository;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

/** 异步调用镭芯培训状态回传接口。 */
@Service
public class PreOnboardingCallbackService {
  private static final Logger log = LoggerFactory.getLogger(PreOnboardingCallbackService.class);
  private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();
  private static final int MAX_LOG_BODY_CHARS = 2000;
  private final PreOnboardingIntegrationRepository persistence;
  private final LaixinTokenService tokenService;
  private final RestClient client;
  private final String endpoint;
  private final String operator;
  private final boolean printCost;
  private final boolean enabled;

  public PreOnboardingCallbackService(
      PreOnboardingIntegrationRepository persistence,
      LaixinTokenService tokenService,
      @Value("${integration.pre-onboarding.laixin-callback-url:}") String endpoint,
      @Value("${integration.pre-onboarding.laixin-operator:}") String operator,
      @Value("${integration.pre-onboarding.laixin-print-cost:false}") boolean printCost,
      @Value("${integration.pre-onboarding.laixin-enabled:false}") boolean enabled,
      @Value("${integration.pre-onboarding.callback-interval-ms:60000}") long callbackIntervalMs,
      @Value("${integration.pre-onboarding.http-connect-timeout-ms:60000}") long connectTimeoutMs,
      @Value("${integration.pre-onboarding.http-read-timeout-ms:60000}") long readTimeoutMs) {
    this.enabled = enabled;
    this.persistence = persistence;
    this.tokenService = tokenService;
    this.endpoint = endpoint == null ? "" : endpoint.trim();
    this.operator = operator == null ? "" : operator.trim();
    this.printCost = printCost;
    var requestFactory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
    requestFactory.setConnectTimeout(java.time.Duration.ofMillis(connectTimeoutMs));
    requestFactory.setReadTimeout(java.time.Duration.ofMillis(readTimeoutMs));
    this.client = RestClient.builder().requestFactory(requestFactory).build();
    log.info("镭芯培训状态回传配置加载完成: enabled={}, callbackUrlConfigured={}, callbackUrlHost={}, operatorConfigured={}, printCost={}, callbackIntervalMs={}",
        enabled, !this.endpoint.isBlank(), callbackHost(this.endpoint), !this.operator.isBlank(), printCost, callbackIntervalMs);
  }

  private static String callbackHost(String value) {
    if (value == null || value.isBlank()) return "";
    try { return java.net.URI.create(value).getHost(); }
    catch (IllegalArgumentException ignored) { return "invalid"; }
  }

  @Scheduled(fixedDelayString = "${integration.pre-onboarding.callback-interval-ms:60000}")
  public void dispatch() {
    if (!enabled || endpoint.isBlank() || operator.isBlank()) return;
    for (Map<String, Object> task : persistence.findPendingCallbacks(20)) {
      try (var scope = com.aiquestion.common.BackendLogContext.forOwner(com.aiquestion.repository.RepositoryRows.longValue(task, "enterpriseId"))) {
        dispatchTask(task);
      }
    }
  }

  private void dispatchTask(Map<String, Object> task) {
    long id = ((Number) task.get("id")).longValue();
    int retries = ((Number) task.getOrDefault("retryCount", 0)).intValue();
    String requestId = String.valueOf(task.get("requestId"));
    String claimToken = java.util.UUID.randomUUID().toString();
    if (persistence.claimCallback(id, requestId, claimToken) != 1) return;
    log.info("hr.callback sending taskId={} requestId={} batch={} employeeId={} attempt={}", id, requestId, task.get("batchCode"), task.get("employeeId"), retries + 1);
    try {
      send(task, false);
      markSent(id, requestId, claimToken);
    } catch (LaixinUnauthorizedException e) {
      log.warn("hr.callback refresh_token taskId={} requestId={} http={}", id, requestId, e.status);
      tokenService.invalidate();
      try {
        send(task, true);
        markSent(id, requestId, claimToken);
      } catch (Exception retryError) {
        retry(id, requestId, claimToken, retries, retryError);
      }
    } catch (Exception e) {
      retry(id, requestId, claimToken, retries, e);
    }
  }

  private void markSent(long id, String requestId, String claimToken) {
    int updated = persistence.markCallbackSent(id, requestId, claimToken);
    log.info("hr.callback acknowledged taskId={} requestId={} recorded={}", id, requestId, updated);
  }

  private void send(Map<String, Object> task, boolean refreshed) {
    long started = System.nanoTime();
    Map<String, Object> source = payload(task.get("payload"));
    String result = String.valueOf(source.getOrDefault("result", "")).trim();
    Map<String, Object> request;
    if (source.get("callbackRequest") instanceof Map<?, ?> requestMap) {
      request = new LinkedHashMap<>(castMap(requestMap));
    } else {
      // Backward compatibility for callback tasks queued before callbackRequest was persisted.
      Map<String, Object> identity = source.get("userIdentity") instanceof Map<?, ?> map
          ? castMap(map) : Map.of();
      String legacyPhone = String.valueOf(identity.getOrDefault("phone", "")).trim();
      request = buildCallbackRequest("", legacyPhone, result, operator, printCost);
    }
    Map<String, Object> datajson = request.get("datajson") instanceof Map<?, ?> map ? castMap(map) : Map.of();
    Object datasValue = datajson.get("datas");
    Map<?, ?> firstRow = datasValue instanceof java.util.List<?> datas && !datas.isEmpty() && datas.get(0) instanceof Map<?, ?> row
        ? row : Map.of();
    Map<?, ?> mainTable = firstRow.get("mainTable") instanceof Map<?, ?> table ? table : Map.of();
    String phone = String.valueOf(mainTable.get("yddh") == null ? "" : mainTable.get("yddh")).trim();
    if (!phone.matches("^1[0-9]{10}$")) throw new IllegalArgumentException("回传员工手机号不合法");
    if (!"PASS".equals(result) && !"FAIL".equals(result)) throw new IllegalArgumentException("回传结果不合法");
    String accessToken;
    try {
      accessToken = tokenService.getToken();
    } catch (RuntimeException error) {
      log.warn("hr.callback token_unavailable taskId={} requestId={} type={} message={}",
          task.get("id"), task.get("requestId"), error.getClass().getSimpleName(), safeTokenError(error));
      throw error;
    }
    request.put("access_token", accessToken);
    log.info("hr.callback request taskId={} requestId={} url={} contentType={} body={}",
        task.get("id"), task.get("requestId"), safeUrl(endpoint), MediaType.APPLICATION_JSON, safeJson(request));
    var response = client.post().uri(endpoint).contentType(MediaType.APPLICATION_JSON)
        .body(request).retrieve().onStatus(HttpStatusCode::isError, (req, res) -> {
          byte[] responseBytes = res.getBody().readAllBytes();
          String errorBody = new String(responseBytes, java.nio.charset.StandardCharsets.UTF_8);
          log.warn("hr.callback response taskId={} requestId={} http={} headers={} body={}",
              task.get("id"), task.get("requestId"), res.getStatusCode().value(), safeHeaders(res.getHeaders()), safeBody(errorBody));
          if (res.getStatusCode().value() == 401 || res.getStatusCode().value() == 403) throw new LaixinUnauthorizedException(res.getStatusCode().value());
          throw new CallbackHttpException(res.getStatusCode().value());
        }).toEntity(String.class);
    if (response.getStatusCode().value() == 401 || response.getStatusCode().value() == 403) throw new LaixinUnauthorizedException(response.getStatusCode().value());
    String body = response.getBody();
    log.info("hr.callback response taskId={} requestId={} http={} headers={} body={}",
        task.get("id"), task.get("requestId"), response.getStatusCode().value(), safeHeaders(response.getHeaders()), safeBody(body));
    if (!isBusinessSuccess(body)) {
      log.warn("hr.callback rejected taskId={} requestId={} http={} reason=invalid_business_response",
          task.get("id"), task.get("requestId"), response.getStatusCode().value());
      throw new IllegalStateException("镭芯培训状态接口业务失败");
    }
    log.info("hr.callback accepted taskId={} requestId={} result={} tokenRefreshed={} durationMs={}",
        task.get("id"), task.get("requestId"), result, refreshed, (System.nanoTime() - started) / 1_000_000);
  }

  private static Map<String, Object> buildCallbackRequest(
      String accessToken, String phone, String result, String operator, boolean printCost) {
    Map<String, Object> mainTable = new LinkedHashMap<>();
    mainTable.put("pxzt", "PASS".equals(result) ? "0" : "1");
    mainTable.put("yddh", phone);

    Map<String, Object> datajson = new LinkedHashMap<>();
    datajson.put("operationinfo", Map.of("printCost", String.valueOf(printCost)));
    datajson.put("datas", java.util.List.of(Map.of("mainTable", mainTable)));
    datajson.put("header", Map.of("operator", operator));

    Map<String, Object> request = new LinkedHashMap<>();
    request.put("access_token", accessToken);
    request.put("datajson", datajson);
    return request;
  }

  private static String safeJson(Map<String, Object> value) {
    try {
      return safeBody(JSON.writeValueAsString(value));
    } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
      return "[请求日志序列化失败]";
    }
  }

  private static String safeTokenError(RuntimeException error) {
    String message = error.getMessage();
    if (message == null) return "";
    return message.replaceAll("(?i)(access[_-]?token|app[_-]?secret|secret|authorization|code)\\s*[:=]\\s*[^\\s,;]+", "$1=[已脱敏]");
  }

  private static String safeUrl(String value) {
    try {
      var uri = new java.net.URI(value);
      return new java.net.URI(uri.getScheme(), uri.getUserInfo(), uri.getHost(), uri.getPort(), uri.getPath(),
          uri.getQuery() == null ? null : "[已脱敏]", null).toString();
    } catch (Exception ignored) {
      return "[invalid-or-redacted-url]";
    }
  }

  private static Map<String, Object> safeHeaders(org.springframework.http.HttpHeaders headers) {
    Map<String, Object> safe = new LinkedHashMap<>();
    headers.forEach((name, values) -> safe.put(name, sensitiveHeader(name) ? java.util.List.of("[已脱敏]") : values));
    return safe;
  }

  private static boolean sensitiveHeader(String name) {
    String normalized = name.toLowerCase(java.util.Locale.ROOT);
    return normalized.equals("authorization") || normalized.equals("proxy-authorization")
        || normalized.equals("cookie") || normalized.equals("set-cookie")
        || normalized.contains("token") || normalized.contains("secret") || normalized.contains("api-key");
  }

  private static String safeBody(String body) {
    if (body == null) return "<null>";
    String safe = body;
    try {
      var node = JSON.readTree(body);
      redact(node);
      safe = JSON.writeValueAsString(node);
    } catch (Exception ignored) {
      // Keep non-JSON diagnostic responses, such as proxy HTML, after regex redaction.
    }
    safe = safe.replaceAll("(?i)(access[_-]?token|app[_-]?secret|secret|authorization|\"?code\"?)\\s*[:=]\\s*\"?[^\\s,;&<>\"]+", "$1=[已脱敏]");
    safe = safe.replaceAll("(?<!\\d)1\\d{10}(?!\\d)", "[手机号已脱敏]");
    return safe.length() <= MAX_LOG_BODY_CHARS ? safe : safe.substring(0, MAX_LOG_BODY_CHARS) + "...[truncated]";
  }

  private static void redact(com.fasterxml.jackson.databind.JsonNode node) {
    if (node instanceof com.fasterxml.jackson.databind.node.ObjectNode object) {
      var names = new java.util.ArrayList<String>();
      object.fieldNames().forEachRemaining(names::add);
      for (String name : names) {
        String normalized = name.toLowerCase(java.util.Locale.ROOT);
        if (normalized.matches(".*(token|secret|authorization|^code$).*")) {
          object.put(name, "[已脱敏]");
        } else if (normalized.matches(".*(phone|mobile|yddh|手机号).*")) {
          object.put(name, "[手机号已脱敏]");
        } else redact(object.get(name));
      }
    } else if (node instanceof com.fasterxml.jackson.databind.node.ArrayNode array) {
      array.forEach(PreOnboardingCallbackService::redact);
    }
  }

  private void retry(long id, String requestId, String claimToken, int retries, Exception error) {
    Integer http = error instanceof CallbackHttpException failure ? Integer.valueOf(failure.status)
        : error instanceof org.springframework.web.client.RestClientResponseException failure ? Integer.valueOf(failure.getStatusCode().value()) : null;
    String message = error instanceof org.springframework.web.client.RestClientException
        ? error.getClass().getSimpleName() : error.getMessage();
    if (message == null) message = "回传失败";
    int recorded = persistence.markCallbackRetry(id, requestId, claimToken, retries + 1, http, message.substring(0, Math.min(900, message.length())));
    log.warn("hr.callback failed taskId={} requestId={} attempt={} http={} type={} recorded={} retryLimitReached={}",
        id, requestId, retries + 1, http, error.getClass().getSimpleName(), recorded, retries + 1 >= 5);
  }

  private static Map<String, Object> payload(Object value) {
    if (value instanceof byte[] bytes) value = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    if (value instanceof String text) {
      try { return new com.fasterxml.jackson.databind.ObjectMapper().readValue(text, Map.class); }
      catch (Exception e) { throw new IllegalArgumentException("回传任务 payload 不是有效 JSON", e); }
    }
    return value instanceof Map<?, ?> map ? castMap(map) : Map.of();
  }

  /** 客户接口要求 datajson.status 为字符串 true 才算业务成功。 */
  private static boolean isBusinessSuccess(String body) {
    if (body == null || body.isBlank()) return false;
    try {
      Object value = new com.fasterxml.jackson.databind.ObjectMapper().readValue(body, Object.class);
      if (!(value instanceof Map<?, ?> root)) return false;
      Object datajson = root.get("datajson");
      if (!(datajson instanceof Map<?, ?> data)) return false;
      return "true".equalsIgnoreCase(String.valueOf(data.get("status")));
    } catch (Exception ignored) {
      return false;
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> castMap(Map<?, ?> value) { return (Map<String, Object>) value; }

  private static class CallbackHttpException extends RuntimeException {
    final int status;
    CallbackHttpException(int status) { super("镭芯培训状态接口 HTTP " + status); this.status = status; }
  }

  private static final class LaixinUnauthorizedException extends CallbackHttpException {
    LaixinUnauthorizedException(int status) { super(status); }
  }
}
