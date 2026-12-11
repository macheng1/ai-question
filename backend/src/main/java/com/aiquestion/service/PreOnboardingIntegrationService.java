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
  private static final DateTimeFormatter BATCH_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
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
    log.info("待入职人员推送配置加载完成: ownerId={}, apiKeyConfigured={}, allowedIpsConfigured={}, allowedIpCount={}",
        ownerId, !this.apiKey.isBlank(), !this.allowedIps.isEmpty(), this.allowedIps.size());
  }

  public void logInvalidFields(org.springframework.validation.Errors errors) {
    var fields = errors.getFieldErrors().stream().limit(8)
        .map(error -> error.getField() + "/" + error.getCode()).toList();
    HrLog.warn(ownerId, "hr.push validation_failed count={} fields={}", errors.getErrorCount(), fields);
  }

  public void authenticate(String suppliedKey, String remoteIp) {
    String supplied = suppliedKey == null ? "" : suppliedKey;
    boolean matched = !apiKey.isBlank()
        && java.security.MessageDigest.isEqual(apiKey.getBytes(java.nio.charset.StandardCharsets.UTF_8), supplied.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    if (!matched) {
      HrLog.warn(ownerId, "hr.auth rejected reason=API_KEY configured={}", !apiKey.isBlank());
      throw new BusinessException(ErrorCode.UNAUTHORIZED, "API Key 无效");
    }
    if (!allowedIps.isEmpty() && (remoteIp == null || !allowedIps.contains(remoteIp))) {
      HrLog.warn(ownerId, "hr.auth rejected reason=IP_DENIED remoteIp={}", remoteIp);
      throw new BusinessException(ErrorCode.FORBIDDEN, "来源 IP 不在白名单内");
    }
    HrLog.info(ownerId, "hr.auth accepted");
  }

  @Transactional
  public ApiResponse<Map<String, Object>> push(String sourceSystem, List<EmployeeInput> employees) {
    try (var scope = com.aiquestion.common.BackendLogContext.forOwner(ownerId)) {
      log.info("hr.push received ownerId={} rows={}", ownerId, employees == null ? 0 : employees.size());
      try {
        return processBatch(sourceSystem, employees);
      } catch (RuntimeException error) {
        log.error("hr.push failed type={} reason={}", error.getClass().getSimpleName(),
            error instanceof BusinessException ? error.getMessage() : "batch_processing_failed");
        throw error;
      }
    }
  }

  private ApiResponse<Map<String, Object>> processBatch(String sourceSystem, List<EmployeeInput> employees) {
    if (ownerId <= 0) throw new BusinessException(ErrorCode.SYSTEM_ERROR, "未配置待入职企业");
    if (sourceSystem == null || sourceSystem.isBlank() || sourceSystem.length() > 50 || employees == null || employees.isEmpty() || employees.size() > 500)
      throw new BusinessException(ErrorCode.BAD_REQUEST, "sourceSystem 或人员列表不合法");
    String source = sourceSystem.trim();
    var departments = persistence.findEnterpriseConfig(ownerId);
    if (departments.size() != 1) throw new BusinessException(ErrorCode.BAD_REQUEST, "请先配置唯一的待入职部门");
    long departmentId = ((Number) departments.get(0).get("id")).longValue();
    LocalDate batchEffectiveDate = firstEffectiveDate(employees);
    String date = batchEffectiveDate.format(BATCH_DATE);
    String prefix = "NEW" + date + "-";
    Integer next = com.aiquestion.repository.RepositoryRows.one(persistence.nextDailySequence(ownerId, prefix));
    int sequence = next == null ? 1 : next;
    String batchCode = prefix + String.format("%03d", sequence);
    var batch = new GeneratedId();
    log.info("hr.batch allocating batch={} departmentId={} rows={}", batchCode, departmentId, employees.size());
    HrLog.transaction(ownerId, "batch", batchCode);
    persistence.insertBatch(ownerId, source, batchCode, employees.size(), batch);
    int created = 0, updated = 0, unchanged = 0, failed = 0;
    List<Map<String, Object>> items = new ArrayList<>();
    Set<String> phones = new HashSet<>();
    Set<String> externalIds = new HashSet<>();
    int row = 0;
    for (EmployeeInput input : employees) {
      row++;
      String name = input == null || input.name() == null ? "" : input.name().trim();
      String phone = input == null || input.phone() == null ? "" : input.phone().trim();
      String externalId = input == null || input.externalUserId() == null || input.externalUserId().isBlank() ? null : input.externalUserId().trim();
      LocalDate effectiveDate = parseDate(input == null ? null : input.effectiveDate());
      if (name.isBlank() || name.length() > 100 || !phone.matches("^1[0-9]{10}$") || !phones.add(phone)
          || (externalId != null && (externalId.length() > 191 || !externalIds.add(externalId)))
          || (input != null && input.effectiveDate() != null && !input.effectiveDate().isBlank() && effectiveDate == null)) {
        failed++;
        log.warn("hr.employee rejected batch={} row={} reason=invalid_or_duplicate", batchCode, row);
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
        String employeeNo = input.employeeNo() == null ? null : input.employeeNo().trim();
        if (employeeNo != null && employeeNo.isBlank()) employeeNo = null;
        if (employeeNo != null && employeeNo.length() > 100)
          throw new BusinessException(ErrorCode.BAD_REQUEST, "工号长度不能超过100个字符");
        Long employeeId = resolveEmployee(source, externalId, phone, batchCode, row);
        String result;
        if (employeeId == null) {
          var generated = new GeneratedId();
          persistence.insertEmployee(ownerId, departmentId, name, phone, email, employeeNo, "ACTIVE", "THIRD_PARTY", generated);
          employeeId = generated.getId();
          if (externalId != null) persistence.insertExternalIdentity(ownerId, source, externalId, employeeId);
          created++;
          result = "CREATED";
          log.info("hr.employee assigning batch={} row={} employeeId={} action={}", batchCode, row, employeeId, result);
          assignments.assignEmployee(employeeId, ownerId, batchCode);
        } else {
          unchanged++;
          result = "UNCHANGED";
          log.info("hr.employee assigning batch={} row={} employeeId={} action={} reason=already_exists", batchCode, row, employeeId, result);
          assignments.assignEmployee(employeeId, ownerId, batchCode);
        }
        persistence.insertBatchItem(batch.getId(), employeeId, externalId, name, phone, effectiveDate, result, null, null);
        items.add(item(externalId, name, phone, result, null, null));
      } catch (DuplicateKeyException e) {
        failed++;
        log.warn("hr.employee rejected batch={} row={} reason=duplicate_identity", batchCode, row);
        persistence.insertBatchItem(batch.getId(), null, externalId, name, phone, effectiveDate, "FAILED", "DUPLICATE_IDENTITY", "人员身份已存在且无法唯一匹配");
        items.add(item(externalId, name, phone, "FAILED", "DUPLICATE_IDENTITY", "人员身份已存在且无法唯一匹配"));
      } catch (BusinessException e) {
        failed++;
        String code = e.getErrorCode().getCode();
        log.warn("hr.employee rejected batch={} row={} code={} reason={}", batchCode, row, code, e.getMessage());
        persistence.insertBatchItem(batch.getId(), null, externalId, name, phone, effectiveDate, "FAILED", code, e.getMessage());
        items.add(item(externalId, name, phone, "FAILED", code, e.getMessage()));
      }
    }
    persistence.updateBatchCounts(batch.getId(), created, updated, unchanged, failed);
    persistence.completeBatch(batch.getId(), failed == employees.size() ? "FAILED" : failed > 0 ? "PARTIAL" : "COMPLETED");
    log.info("hr.batch processed batch={} created={} updated={} unchanged={} failed={}", batchCode, created, updated, unchanged, failed);
    return ApiResponse.ok(Map.of("success", true, "batchCode", batchCode, "total", employees.size(), "created", created,
        "updated", updated, "unchanged", unchanged, "failed", failed, "items", items));
  }

  private static LocalDate firstEffectiveDate(List<EmployeeInput> employees) {
    if (employees != null) {
      for (EmployeeInput input : employees) {
        LocalDate parsed = parseDate(input == null ? null : input.effectiveDate());
        if (parsed != null) return parsed;
      }
    }
    return LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
  }

  private static LocalDate parseDate(String value) {
    if (value == null || value.isBlank()) return null;
    try { return LocalDate.parse(value.trim()); }
    catch (java.time.format.DateTimeParseException ignored) { return null; }
  }

  private Long resolveEmployee(String source, String externalId, String phone, String batch, int row) {
    if (externalId != null) {
      var identities = persistence.findExternalIdentity(ownerId, source, externalId);
      if (identities.size() > 1) throw new BusinessException(ErrorCode.BAD_REQUEST, "第三方人员 ID 无法唯一匹配");
      if (!identities.isEmpty()) {
        long id = ((Number) identities.get(0).get("employeeId")).longValue();
        log.info("hr.employee matched batch={} row={} by=external_id employeeId={}", batch, row, id);
        return id;
      }
    }
    var employees = persistence.findEmployeeByPhone(ownerId, phone);
    if (employees.size() > 1) throw new BusinessException(ErrorCode.BAD_REQUEST, "手机号无法唯一匹配已有人员");
    if (employees.isEmpty()) return null;
    long id = ((Number) employees.get(0).get("id")).longValue();
    log.info("hr.employee matched batch={} row={} by=phone employeeId={}", batch, row, id);
    return id;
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
