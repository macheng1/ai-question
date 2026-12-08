package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

import com.aiquestion.repository.PreOnboardingIntegrationRepository;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

class PreOnboardingCallbackServiceTest {
  @Test
  void treatsOnlyDataJsonTrueAsBusinessSuccess() throws Exception {
    Method method = PreOnboardingCallbackService.class
        .getDeclaredMethod("isBusinessSuccess", String.class);
    method.setAccessible(true);

    assertTrue((Boolean) method.invoke(null,
        "{\"datajson\":{\"dataIds\":[],\"status\":\"true\"}}"));
    assertTrue(!((Boolean) method.invoke(null,
        "{\"datajson\":{\"dataIds\":[],\"status\":\"false\"}}")));
    assertTrue(!((Boolean) method.invoke(null, "{}")));
  }

  @Test
  void keepsCallbackDisabledByDefault() {
    var repository = mock(PreOnboardingIntegrationRepository.class);
    var tokenService = mock(LaixinTokenService.class);
    var service = new PreOnboardingCallbackService(repository, tokenService,
        "https://example.com/callback", "operator", false, false, 60000, 60000, 60000);

    service.dispatch();

    verifyNoInteractions(repository, tokenService);
  }
}
