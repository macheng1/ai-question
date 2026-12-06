package com.aiquestion.service;

import com.aiquestion.repository.PreOnboardingIntegrationRepository;
import java.util.Map;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

@Service
public class PreOnboardingCallbackService {
  private final PreOnboardingIntegrationRepository persistence;
  private final RestClient client;
  private final String endpoint;

  public PreOnboardingCallbackService(
      PreOnboardingIntegrationRepository persistence,
      @org.springframework.beans.factory.annotation.Value("${integration.pre-onboarding.callback-url:}") String endpoint) {
    this.persistence = persistence;
    this.endpoint = endpoint == null ? "" : endpoint.trim();
    this.client = RestClient.builder().build();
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
        persistence.markCallbackRetry(id, retries + 1, e.getMessage() == null ? "回传失败" : e.getMessage().substring(0, Math.min(900, e.getMessage().length())));
      }
    }
  }
}
