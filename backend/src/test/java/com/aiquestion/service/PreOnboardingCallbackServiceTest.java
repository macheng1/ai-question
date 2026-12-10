package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

import com.aiquestion.repository.PreOnboardingIntegrationRepository;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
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
  void buildsCallbackRequestUsingLaixinDocumentStructure() throws Exception {
    Method method = PreOnboardingCallbackService.class.getDeclaredMethod(
        "buildCallbackRequest", String.class, String.class, String.class, String.class, boolean.class);
    method.setAccessible(true);

    Map<?, ?> request = (Map<?, ?>) method.invoke(null,
        "token-value", "12080100000", "FAIL", "1278606799198330897", false);

    assertEquals("token-value", request.get("access_token"));
    Map<?, ?> datajson = (Map<?, ?>) request.get("datajson");
    assertEquals(Map.of("printCost", "false"), datajson.get("operationinfo"));
    assertEquals(Map.of("operator", "1278606799198330897"), datajson.get("header"));
    List<?> datas = (List<?>) datajson.get("datas");
    Map<?, ?> row = (Map<?, ?>) datas.get(0);
    assertEquals(Map.of("pxzt", "1", "yddh", "12080100000"), row.get("mainTable"));
  }

  @Test
  void mapsPassToLaixinPassedStatus() throws Exception {
    Method method = PreOnboardingCallbackService.class.getDeclaredMethod(
        "buildCallbackRequest", String.class, String.class, String.class, String.class, boolean.class);
    method.setAccessible(true);

    Map<?, ?> request = (Map<?, ?>) method.invoke(null,
        "token-value", "13800138000", "PASS", "operator", true);
    Map<?, ?> datajson = (Map<?, ?>) request.get("datajson");
    Map<?, ?> row = (Map<?, ?>) ((List<?>) datajson.get("datas")).get(0);
    Map<?, ?> mainTable = (Map<?, ?>) row.get("mainTable");

    assertEquals("0", mainTable.get("pxzt"));
    assertEquals(Map.of("printCost", "true"), datajson.get("operationinfo"));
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
