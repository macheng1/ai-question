package com.aiquestion.service;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.repository.GeneratedId;
import com.aiquestion.repository.PreOnboardingIntegrationRepository;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PreOnboardingIntegrationService {
  private static final Logger log = LoggerFactory.getLogger(PreOnboardingIntegrationService.class);
  private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");
  private final PreOnboardingIntegrationRepository persistence;
  private final RequiredTrainingAssignmentService assignments;
  private final long ownerId;
  private final String apiKey;
  private final Set<String> allowedIps;

  public PreOnboardingIntegrationService(
      PreOnboardingIntegrationRepository persistence,
      RequiredTrainingAssignmentService assignments,
      @Value("${integration.pre-onboarding.owner-id:0}") long ownerId,
      @Value("${integration.pre-onboarding.api-key:}") String apiKey,
      @Value("${integration.pre-onboarding.allowed-ips:}") String allowedIps) {
    this.persistence = persistence;
    this.assignments = assignments;
    this.ownerId = ownerId;
    this.apiKey = apiKey == null ? "" : apiKey.trim();
    this.allowedIps = Arrays.stream(allowedIps == null ? new String[0] : allowedIps.split(","))
        .map(String::trim).filter(s -> !s.isBlank()).collect(java.util.stream.Collectors.toUnmodifiableSet());
    log.info("待入职人员推送配置加载完成: ownerId={}, apiKeyConfigured={}, apiKeyLength={}, allowedIpsConfigured={}, allowedIpCount={}",
        ownerId, !this.apiKey.isBlank(), this.apiKey.length(), !this.allowedIps.isEmpty(), this.allowedIps.size());
  }

  public void authenticate(String suppliedKey, String remoteIp) {
    String supplied = suppliedKey == null ? "" : suppliedKey;
    boolean matched = !apiKey.isBlank()
        && java.security.MessageDigest.isEqual(apiKey.getBytes(java.nio.charset.StandardCharsets.UTF_8), supplied.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    if (!matched) {
      log.warn("待入职人员推送 API Key 校验失败: configured={}, configuredLength={}, suppliedLength={}, configuredDigest={}, suppliedDigest={}, remoteIp={}",
          !apiKey.isBlank(), apiKey.length(), supplied.length(), digest(apiKey), digest(supplied), remoteIp);
      throw new BusinessException(ErrorCode.UNAUTHORIZED, "API Key 无效");
    }
    if (!allowedIps.isEmpty() && (remoteIp == null || !allowedIps.contains(remoteIp))) {
      log.warn("待入职人员推送来源 IP 不在白名单: remoteIp={}, allowedIpCount={}", remoteIp, allowedIps.size());
      throw new BusinessException(ErrorCode.FORBIDDEN, "来源 IP 不在白名单内");
    }
  }

  private static String digest(String value) {
    try {
      byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      StringBuilder result = new StringBuilder(8);
      for (int i = 0; i < 4; i++) result.append(String.format("%02x", hash[i]));
      return result.toString();
    } catch (java.security.NoSuchAlgorithmException e) {
      return "unavailable";
    }
  }

  @Transactional
  public ApiResponse<Map<String, Object>> push(String sourceSystem, List<EmployeeInput> employees) {
    if (ownerId <= 0) throw new BusinessException(ErrorCode.SYSTEM_ERROR, "未配置待入职企业");
    if (sourceSystem == null || sourceSystem.isBlank() || sourceSystem.length() > 50 || employees == null || employees.isEmpty() || employees.size() > 500)
      throw new BusinessException(ErrorCode.BAD_REQUEST, "sourceSystem 或人员列表不合法");
    String source = sourceSystem.trim();
    var departments = persistence.findEnterpriseConfig(ownerId);
    if (departments.size() != 1) throw new BusinessException(ErrorCode.BAD_REQUEST, "请先配置唯一的待入职部门");
    long departmentId = ((Number) departments.get(0).get("id")).longValue();
    String month = LocalDate.now().format(MONTH);
    String prefix = "NEW" + month + "-";
    Integer next = com.aiquestion.repository.RepositoryRows.one(persistence.nextMonthlySequence(ownerId, prefix));
    int sequence = next == null ? 1 : next;
    String batchCode = prefix + String.format("%03d", sequence);
    var batch = new GeneratedId();
    persistence.insertBatch(ownerId, source, batchCode, employees.size(), batch);
    int created = 0, updated = 0, failed = 0;
    List<Map<String, Object>> items = new ArrayList<>();
    Set<String> phones = new HashSet<>();
    Set<String> externalIds = new HashSet<>();
    for (EmployeeInput input : employees) {
      String name = input == null || input.name() == null ? "" : input.name().trim();
      String phone = input == null || input.phone() == null ? "" : input.phone().trim();
      String externalId = input == null || input.externalUserId() == null || input.externalUserId().isBlank() ? null : input.externalUserId().trim();
      if (name.isBlank() || name.length() > 100 || !phone.matches("^1[0-9]{10}$") || !phones.add(phone) || (externalId != null && (externalId.length() > 191 || !externalIds.add(externalId)))) {
        failed++;
        items.add(item(externalId, name, phone, "FAILED", "INVALID_PARAMETER", "人员字段不合法或请求内重复"));
        continue;
      }
      try {
        String email = input.email() == null ? null : input.email().trim();
        if (email != null && email.isBlank()) email = null;
        if (email != null && email.length() > 254)
          throw new BusinessException(ErrorCode.BAD_REQUEST, "邮箱长度不能超过254个字符");
        if (email != null && !email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$"))
          throw new BusinessException(ErrorCode.BAD_REQUEST, "邮箱格式不合法");
        Long employeeId = resolveEmployee(source, externalId, phone);
        String result;
        if (employeeId == null) {
          var generated = new GeneratedId();
          persistence.insertEmployee(ownerId, departmentId, name, phone, email, "ACTIVE", "THIRD_PARTY", generated);
          employeeId = generated.getId();
          if (externalId != null) persistence.insertExternalIdentity(ownerId, source, externalId, employeeId);
          created++;
          result = "CREATED";
        } else {
          var existing = persistence.findEmployeeByPhone(ownerId, phone);
          if (!existing.isEmpty() && !"THIRD_PARTY".equals(String.valueOf(existing.get(0).get("dataSource"))))
            throw new BusinessException(ErrorCode.BAD_REQUEST, "手机号已被非第三方人员使用");
          persistence.updateEmployee(employeeId, name, phone, email, "ACTIVE", departmentId);
          if (externalId != null) {
            try { persistence.insertExternalIdentity(ownerId, source, externalId, employeeId); }
            catch (DuplicateKeyException ignored) { }
          }
          updated++;
          result = "UPDATED";
        }
        assignments.assignEmployee(employeeId, ownerId);
        persistence.insertBatchItem(batch.getId(), employeeId, externalId, name, phone, result, null, null);
        items.add(item(externalId, name, phone, result, null, null));
      } catch (DuplicateKeyException e) {
        failed++;
        persistence.insertBatchItem(batch.getId(), null, externalId, name, phone, "FAILED", "DUPLICATE_IDENTITY", "人员身份已存在且无法唯一匹配");
        items.add(item(externalId, name, phone, "FAILED", "DUPLICATE_IDENTITY", "人员身份已存在且无法唯一匹配"));
      } catch (BusinessException e) {
        failed++;
        String code = e.getErrorCode().getCode();
        persistence.insertBatchItem(batch.getId(), null, externalId, name, phone, "FAILED", code, e.getMessage());
        items.add(item(externalId, name, phone, "FAILED", code, e.getMessage()));
      }
    }
    persistence.updateBatchCounts(batch.getId(), created, updated, failed);
    persistence.completeBatch(batch.getId(), failed == employees.size() ? "FAILED" : failed > 0 ? "PARTIAL" : "COMPLETED");
    return ApiResponse.ok(Map.of("success", true, "batchCode", batchCode, "total", employees.size(), "created", created, "updated", updated, "failed", failed, "items", items));
  }

  private Long resolveEmployee(String source, String externalId, String phone) {
    if (externalId != null) {
      var identities = persistence.findExternalIdentity(ownerId, source, externalId);
      if (identities.size() > 1) throw new BusinessException(ErrorCode.BAD_REQUEST, "第三方人员 ID 无法唯一匹配");
      if (!identities.isEmpty()) return ((Number) identities.get(0).get("employeeId")).longValue();
    }
    var employees = persistence.findEmployeeByPhone(ownerId, phone);
    if (employees.size() > 1) throw new BusinessException(ErrorCode.BAD_REQUEST, "手机号无法唯一匹配已有人员");
    return employees.isEmpty() ? null : ((Number) employees.get(0).get("id")).longValue();
  }

  private Map<String, Object> item(String externalId, String name, String phone, String result, String errorCode, String errorMessage) {
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("externalUserId", externalId); item.put("name", name); item.put("phone", phone); item.put("result", result);
    if (errorCode != null) item.put("errorCode", errorCode);
    if (errorMessage != null) item.put("errorMessage", errorMessage);
    return item;
  }

  public record EmployeeInput(String externalUserId, String name, String phone, String email, String employeeNo, String effectiveDate) {}
}
