package com.aiquestion.service;

import com.aiquestion.repository.PreOnboardingIntegrationRepository;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

@Service
public class PreOnboardingCallbackService {
  private static final Logger log = LoggerFactory.getLogger(PreOnboardingCallbackService.class);
  private final PreOnboardingIntegrationRepository persistence;
  private final RestClient client;
  private final String endpoint;

  public PreOnboardingCallbackService(
      PreOnboardingIntegrationRepository persistence,
      @org.springframework.beans.factory.annotation.Value("${integration.pre-onboarding.callback-url:}") String endpoint,
      @org.springframework.beans.factory.annotation.Value("${integration.pre-onboarding.callback-interval-ms:60000}") long callbackIntervalMs) {
    this.persistence = persistence;
    this.endpoint = endpoint == null ? "" : endpoint.trim();
    this.client = RestClient.builder().build();
    log.info("待入职结果回传配置加载完成: callbackUrlConfigured={}, callbackUrlHost={}, callbackIntervalMs={}",
        !this.endpoint.isBlank(), callbackHost(this.endpoint), callbackIntervalMs);
  }

  private static String callbackHost(String value) {
    if (value == null || value.isBlank()) return "";
    try { return java.net.URI.create(value).getHost(); }
    catch (IllegalArgumentException ignored) { return "invalid"; }
  }

  @Scheduled(fixedDelayString = "${integration.pre-onboarding.callback-interval-ms:60000}")
  public void dispatch() {
    if (endpoint.isBlank()) return;
    for (Map<String, Object> task : persistence.findPendingCallbacks(20)) {
      long id = ((Number) task.get("id")).longValue();
      int retries = ((Number) task.getOrDefault("retryCount", 0)).intValue();
      try {
        Object payload = task.get("payload");
        if (payload instanceof byte[] bytes) payload = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        client.post().uri(endpoint).header("Content-Type", "application/json").body(payload).retrieve().toBodilessEntity();
        persistence.markCallbackSent(id);
      } catch (Exception e) {
        String message = e.getMessage() == null ? "回传失败" : e.getMessage();
        persistence.markCallbackRetry(id, retries + 1, message.substring(0, Math.min(900, message.length())));
        log.warn("待入职结果回传失败: taskId={}, retryCount={}, error={}", id, retries + 1, message);
      }
    }
  }
}
