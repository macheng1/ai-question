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
      @Value("${integration.pre-onboarding.callback-interval-ms:60000}") long callbackIntervalMs) {
    this.enabled = enabled;
    this.persistence = persistence;
    this.tokenService = tokenService;
    this.endpoint = endpoint == null ? "" : endpoint.trim();
    this.operator = operator == null ? "" : operator.trim();
    this.printCost = printCost;
    this.client = RestClient.builder().build();
    log.info("镭芯培训状态回传配置加载完成: callbackUrlConfigured={}, callbackUrlHost={}, operatorConfigured={}, printCost={}, callbackIntervalMs={}",
        !this.endpoint.isBlank(), callbackHost(this.endpoint), !this.operator.isBlank(), printCost, callbackIntervalMs);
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
      long id = ((Number) task.get("id")).longValue();
      int retries = ((Number) task.getOrDefault("retryCount", 0)).intValue();
      try {
        send(task, false);
        persistence.markCallbackSent(id, String.valueOf(task.get("requestId")));
      } catch (LaixinUnauthorizedException e) {
        tokenService.invalidate();
        try {
          send(task, true);
          persistence.markCallbackSent(id, String.valueOf(task.get("requestId")));
        } catch (Exception retryError) {
          retry(id, String.valueOf(task.get("requestId")), retries, retryError);
        }
      } catch (Exception e) {
        retry(id, String.valueOf(task.get("requestId")), retries, e);
      }
    }
  }


  private void send(Map<String, Object> task, boolean refreshed) {
    Map<String, Object> source = payload(task.get("payload"));
    Map<String, Object> identity = source.get("userIdentity") instanceof Map<?, ?> map
        ? castMap(map) : Map.of();
    String phone = String.valueOf(identity.getOrDefault("phone", "")).trim();
    String result = String.valueOf(source.getOrDefault("result", "")).trim();
    if (!phone.matches("^1[0-9]{10}$")) throw new IllegalArgumentException("回传员工手机号不合法");
    if (!"PASS".equals(result) && !"FAIL".equals(result)) throw new IllegalArgumentException("回传结果不合法");
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("access_token", tokenService.getToken());
    request.put("printCost", printCost);
    request.put("operator", operator);
    request.put("yddh", phone);
    request.put("pxzt", "PASS".equals(result) ? 0 : 1);
    var response = client.post().uri(endpoint).contentType(MediaType.APPLICATION_JSON)
        .body(request).retrieve().onStatus(HttpStatusCode::isError, (req, res) -> {
          if (res.getStatusCode().value() == 401 || res.getStatusCode().value() == 403) throw new LaixinUnauthorizedException();
          throw new IllegalStateException("镭芯培训状态接口 HTTP " + res.getStatusCode().value());
        }).toEntity(String.class);
    if (response.getStatusCode().value() == 401 || response.getStatusCode().value() == 403) throw new LaixinUnauthorizedException();
    String body = response.getBody();
    if (!isBusinessSuccess(body)) throw new IllegalStateException("镭芯培训状态接口业务失败: " + summarize(body));
    log.info("镭芯培训状态回传成功: taskId={}, phoneMasked={}, result={}, tokenRefreshed={}",
        task.get("id"), mask(phone), result, refreshed);
  }

  private void retry(long id, String requestId, int retries, Exception error) {
    String message = error.getMessage() == null ? "回传失败" : error.getMessage();
    persistence.markCallbackRetry(id, requestId, retries + 1, error instanceof LaixinUnauthorizedException ? 401 : null,
        message.substring(0, Math.min(900, message.length())));
    log.warn("镭芯培训状态回传失败: taskId={}, retryCount={}, error={}", id, retries + 1, message);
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

  private static String summarize(String value) { return value == null ? "" : value.substring(0, Math.min(300, value.length())); }

  private static String mask(String phone) { return phone.substring(0, 3) + "****" + phone.substring(7); }

  private static final class LaixinUnauthorizedException extends RuntimeException {}
}
