package com.aiquestion.service;

import com.aiquestion.common.RedisService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

/** 镭芯 OAuth access_token 获取与 Redis 缓存。 */
@Service
public class LaixinTokenService {
  private static final Logger log = LoggerFactory.getLogger(LaixinTokenService.class);
  private static final String CACHE_KEY = "integration:pre-onboarding:laixin:access-token";
  private static final Duration TOKEN_TTL = Duration.ofMinutes(115);
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final int MAX_LOG_BODY_CHARS = 2000;

  private final RedisService redis;
  private final RestClient client;
  private final String authorizeUrl;
  private final String tokenUrl;
  private final String corpId;
  private final String appKey;
  private final String appSecret;

  public LaixinTokenService(
      RedisService redis,
      @Value("${integration.pre-onboarding.laixin-authorize-url:}") String authorizeUrl,
      @Value("${integration.pre-onboarding.laixin-token-url:}") String tokenUrl,
      @Value("${integration.pre-onboarding.laixin-corp-id:}") String corpId,
      @Value("${integration.pre-onboarding.laixin-app-key:}") String appKey,
      @Value("${integration.pre-onboarding.laixin-app-secret:}") String appSecret,
      @Value("${integration.pre-onboarding.http-connect-timeout-ms:60000}") long connectTimeoutMs,
      @Value("${integration.pre-onboarding.http-read-timeout-ms:60000}") long readTimeoutMs) {
    this.redis = redis;
    var requestFactory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
    requestFactory.setConnectTimeout(java.time.Duration.ofMillis(connectTimeoutMs));
    requestFactory.setReadTimeout(java.time.Duration.ofMillis(readTimeoutMs));
    this.client = RestClient.builder().requestFactory(requestFactory).build();
    this.authorizeUrl = trim(authorizeUrl);
    this.tokenUrl = trim(tokenUrl);
    this.corpId = trim(corpId);
    this.appKey = trim(appKey);
    this.appSecret = trim(appSecret);
    log.info("镭芯 OAuth 配置加载完成: authorizeUrlConfigured={}, tokenUrlConfigured={}, corpIdConfigured={}, appKeyConfigured={}, appSecretConfigured={}",
        !this.authorizeUrl.isBlank(), !this.tokenUrl.isBlank(), !this.corpId.isBlank(), !this.appKey.isBlank(), !this.appSecret.isBlank());
  }

  public synchronized String getToken() {
    log.info("hr.oauth stage=redis_read key={}", CACHE_KEY);
    String cached;
    try {
      cached = redis.get(CACHE_KEY, String.class);
    } catch (cn.hutool.json.JSONException error) {
      log.warn("hr.oauth stage=redis_read result=invalid_cache type={} message={}",
          error.getClass().getSimpleName(), safeMessage(error.getMessage()));
      try {
        redis.delete(CACHE_KEY);
        log.info("hr.oauth stage=redis_read action=discard_invalid_cache");
      } catch (RuntimeException deleteError) {
        log.warn("hr.oauth stage=redis_read action=discard_invalid_cache result=error type={}",
            deleteError.getClass().getSimpleName());
      }
      cached = null;
    }
    if (cached != null && !cached.isBlank()) {
      log.info("hr.oauth token_source=cache result=hit tokenPresent=true");
      return cached;
    }
    log.info("hr.oauth token_source=cache result=miss");
    if (authorizeUrl.isBlank() || tokenUrl.isBlank() || corpId.isBlank() || appKey.isBlank() || appSecret.isBlank()) {
      throw new IllegalStateException("镭芯 OAuth 配置不完整");
    }
    log.info("hr.oauth stage=authorize url={}", safeUrl(authorizeUrl));
    String code = requestCode();
    log.info("hr.oauth stage=exchange url={}", safeUrl(tokenUrl));
    String token = requestAccessToken(code);
    try {
      redis.set(CACHE_KEY, token, TOKEN_TTL);
    } catch (RuntimeException error) {
      log.warn("hr.oauth stage=redis_write result=error type={}", error.getClass().getSimpleName());
      throw error;
    }
    log.info("镭芯 access_token 获取成功，已写入 Redis，TTL={} 秒", TOKEN_TTL.toSeconds());
    return token;
  }

  public void invalidate() {
    log.info("hr.oauth stage=redis_invalidate key={}", CACHE_KEY);
    redis.delete(CACHE_KEY);
  }

  private String requestCode() {
    Map<String, Object> request = Map.of("corpid", corpId, "response_type", "code", "state", "");
    log.info("hr.oauth request stage=authorize url={} contentType={} body={}", safeUrl(authorizeUrl), MediaType.APPLICATION_JSON,
        Map.of("corpid", corpId, "response_type", "code", "state", ""));
    String body = exchange("authorize", authorizeUrl, request);
    Map<?, ?> response = parseResponse("authorize", body);
    ensureSuccess(response, "镭芯 OAuth 授权");
    String code = text(response, "code");
    if (code.isBlank()) throw new IllegalStateException("镭芯 OAuth 授权接口未返回 code");
    log.info("hr.oauth stage=authorize result=success codePresent=true");
    return code;
  }

  private String requestAccessToken(String code) {
    Map<String, Object> request = Map.of("app_key", appKey, "app_secret", appSecret,
        "grant_type", "authorization_code", "code", code);
    log.info("hr.oauth request stage=exchange url={} contentType={} body={}", safeUrl(tokenUrl), MediaType.APPLICATION_JSON,
        Map.of("app_key", appKey, "app_secret", "[已脱敏]", "grant_type", "authorization_code", "code", "[已脱敏]"));
    String body = exchange("exchange", tokenUrl, request);
    Map<?, ?> response = parseResponse("exchange", body);
    ensureSuccess(response, "镭芯 OAuth token");
    String token = text(response, "accessToken");
    if (token.isBlank()) token = text(response, "acessToken");
    if (token.isBlank()) token = text(response, "access_token");
    if (token.isBlank()) throw new IllegalStateException("镭芯 OAuth token 接口未返回 accessToken");
    log.info("hr.oauth stage=exchange result=success tokenPresent=true");
    return token;
  }

  private String exchange(String stage, String url, Map<String, Object> request) {
    try {
      var response = client.post().uri(url)
        .contentType(MediaType.APPLICATION_JSON)
        .body(request).retrieve().toEntity(String.class);
      String responseBody = response.getBody();
      log.info("hr.oauth response stage={} http={} headers={} body={}", stage,
          response.getStatusCode().value(), safeHeaders(response.getHeaders()), safeBody(responseBody));
      return responseBody;
    } catch (org.springframework.web.client.RestClientResponseException error) {
      log.warn("hr.oauth response stage={} http={} headers={} body={}", stage,
          error.getStatusCode().value(), error.getResponseHeaders() == null ? null : safeHeaders(error.getResponseHeaders()),
          safeBody(error.getResponseBodyAsString()));
      throw error;
    } catch (RuntimeException error) {
      log.warn("hr.oauth request_failed stage={} url={} type={} message={}", stage, safeUrl(url),
          error.getClass().getSimpleName(), safeMessage(error.getMessage()));
      throw error;
    }
  }

  private static Map<?, ?> parseResponse(String stage, String body) {
    if (body == null || body.isBlank()) {
      log.warn("hr.oauth response_invalid stage={} reason=empty_body", stage);
      throw new IllegalStateException("镭芯 OAuth " + stage + " 接口响应为空");
    }
    try {
      Object parsed = JSON.readValue(body, Object.class);
      if (parsed instanceof Map<?, ?> map) return map;
      log.warn("hr.oauth response_invalid stage={} reason=not_json_object body={}", stage, safeBody(body));
      throw new IllegalStateException("镭芯 OAuth " + stage + " 接口响应不是 JSON 对象");
    } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
      log.warn("hr.oauth response_invalid stage={} reason=invalid_json body={}", stage, safeBody(body));
      throw new IllegalStateException("镭芯 OAuth " + stage + " 接口响应不是有效 JSON", error);
    }
  }

  private static String safeBody(String body) {
    if (body == null) return "<null>";
    String safe = body;
    try {
      var node = JSON.readTree(body);
      redact(node);
      safe = JSON.writeValueAsString(node);
    } catch (Exception ignored) {
      // Non-JSON bodies (for example proxy HTML) are still useful for diagnosis.
    }
    safe = safe.replaceAll("(?i)(access[_-]?token|app[_-]?secret|secret|authorization|\"?code\"?)\\s*[:=]\\s*\"?[^\\s,;&<>\"]+", "$1=[已脱敏]");
    return safe.length() <= MAX_LOG_BODY_CHARS ? safe : safe.substring(0, MAX_LOG_BODY_CHARS) + "...[truncated]";
  }

  private static String safeMessage(String message) {
    if (message == null) return "";
    String safe = message.replaceAll("(?i)(access[_-]?token|app[_-]?secret|secret|authorization|code)\\s*[:=]\\s*[^\\s,;]+", "$1=[已脱敏]");
    return safe.length() <= 500 ? safe : safe.substring(0, 500) + "...[truncated]";
  }

  private static Map<String, Object> safeHeaders(org.springframework.http.HttpHeaders headers) {
    Map<String, Object> safe = new java.util.LinkedHashMap<>();
    headers.forEach((name, values) -> {
      String normalized = name.toLowerCase(java.util.Locale.ROOT);
      boolean sensitive = normalized.equals("authorization") || normalized.equals("proxy-authorization")
          || normalized.equals("cookie") || normalized.equals("set-cookie")
          || normalized.contains("token") || normalized.contains("secret") || normalized.contains("api-key");
      safe.put(name, sensitive ? java.util.List.of("[已脱敏]") : values);
    });
    return safe;
  }

  private static void redact(com.fasterxml.jackson.databind.JsonNode node) {
    if (node instanceof com.fasterxml.jackson.databind.node.ObjectNode object) {
      var names = new java.util.ArrayList<String>();
      object.fieldNames().forEachRemaining(names::add);
      for (String name : names) {
        if (name.toLowerCase(java.util.Locale.ROOT).matches(".*(token|secret|authorization|^code$).*")) {
          object.put(name, "[已脱敏]");
        } else redact(object.get(name));
      }
    } else if (node instanceof com.fasterxml.jackson.databind.node.ArrayNode array) {
      array.forEach(LaixinTokenService::redact);
    }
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

  private static String text(Map<?, ?> map, String key) {
    if (map == null || map.get(key) == null) return "";
    return String.valueOf(map.get(key)).trim();
  }

  private static void ensureSuccess(Map<?, ?> response, String operation) {
    String errcode = text(response, "errcode");
    if (!errcode.isBlank() && !"0".equals(errcode)) {
      String code = errcode.matches("-?[0-9]{1,10}") ? errcode : "unknown";
      log.warn("hr.oauth rejected operation={} code={}", operation, code);
      throw new IllegalStateException(operation + "失败: errcode=" + code);
    }
  }

  private static String trim(String value) { return value == null ? "" : value.trim(); }

}
