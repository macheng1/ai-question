package com.aiquestion.service;

import com.aiquestion.common.RedisService;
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
    String cached = redis.get(CACHE_KEY, String.class);
    if (cached != null && !cached.isBlank()) {
      log.info("hr.oauth token_source=cache");
      return cached;
    }
    if (authorizeUrl.isBlank() || tokenUrl.isBlank() || corpId.isBlank() || appKey.isBlank() || appSecret.isBlank()) {
      throw new IllegalStateException("镭芯 OAuth 配置不完整");
    }
    log.info("hr.oauth stage=authorize");
    String code = requestCode();
    log.info("hr.oauth stage=exchange");
    String token = requestAccessToken(code);
    redis.set(CACHE_KEY, token, TOKEN_TTL);
    log.info("镭芯 access_token 获取成功，已写入 Redis，TTL={} 秒", TOKEN_TTL.toSeconds());
    return token;
  }

  public void invalidate() {
    redis.delete(CACHE_KEY);
  }

  private String requestCode() {
    Map<?, ?> response = client.post().uri(authorizeUrl)
        .contentType(MediaType.APPLICATION_JSON)
        .body(Map.of("corpid", corpId, "response_type", "code", "state", ""))
        .retrieve().body(Map.class);
    ensureSuccess(response, "镭芯 OAuth 授权");
    String code = text(response, "code");
    if (code.isBlank()) throw new IllegalStateException("镭芯 OAuth 授权接口未返回 code");
    return code;
  }

  private String requestAccessToken(String code) {
    Map<?, ?> response = client.post().uri(tokenUrl)
        .contentType(MediaType.APPLICATION_JSON)
        .body(Map.of("app_key", appKey, "app_secret", appSecret,
            "grant_type", "authorization_code", "code", code))
        .retrieve().body(Map.class);
    ensureSuccess(response, "镭芯 OAuth token");
    String token = text(response, "accessToken");
    if (token.isBlank()) token = text(response, "acessToken");
    if (token.isBlank()) token = text(response, "access_token");
    if (token.isBlank()) throw new IllegalStateException("镭芯 OAuth token 接口未返回 accessToken");
    return token;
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
