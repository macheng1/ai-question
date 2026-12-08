package com.aiquestion.controller;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.service.AccountService;
import com.aiquestion.service.PreOnboardingIntegrationService;
import com.aiquestion.repository.PreOnboardingIntegrationRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/integration/pre-onboarding")
public class PreOnboardingIntegrationController {
  private final PreOnboardingIntegrationService service;
  private final PreOnboardingIntegrationRepository persistence;
  private final AccountService accounts;

  public PreOnboardingIntegrationController(PreOnboardingIntegrationService service,
      PreOnboardingIntegrationRepository persistence, AccountService accounts) {
    this.service = service;
    this.persistence = persistence;
    this.accounts = accounts;
  }

  @ExceptionHandler(org.springframework.web.bind.MethodArgumentNotValidException.class)
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  public ApiResponse<Void> invalid(org.springframework.web.bind.MethodArgumentNotValidException error) {
    service.logInvalidFields(error.getBindingResult());
    return ApiResponse.fail(com.aiquestion.common.ErrorCode.VALIDATION_ERROR, "请求参数不完整或格式错误");
  }

  @PostMapping("/employees")
  @ResponseStatus(HttpStatus.OK)
  public ApiResponse<Map<String, Object>> push(
      @RequestHeader(value = "X-API-Key", required = false) String apiKey,
      HttpServletRequest request,
      @Valid @RequestBody EmployeePushCommand command) {
    service.authenticate(apiKey, request.getRemoteAddr());
    return service.push(command.sourceSystem(), command.employees().stream()
        .map(input -> input == null ? null : EmployeeInput.from(input)).toList());
  }

  /** 仅供管理员通过后端工具人工恢复失败任务，不提供前端入口。 */
  @io.swagger.v3.oas.annotations.Hidden
  @PostMapping("/callback-tasks/{id}/retry")
  public ApiResponse<Map<String, Object>> retry(
      @PathVariable long id,
      @RequestHeader(value = "Authorization", required = false) String authorization) {
    var identity = accounts.requireAdministrator(authorization);
    int affected = persistence.resetCallbackForRetry(identity.enterpriseId(), id);
    org.slf4j.LoggerFactory.getLogger(PreOnboardingIntegrationController.class).info(
        "hr.callback manual_retry ownerId={} taskId={} recorded={}", identity.enterpriseId(), id, affected);
    if (affected == 0) throw new com.aiquestion.common.BusinessException(com.aiquestion.common.ErrorCode.NOT_FOUND, "失败回传任务不存在或当前不可重试");
    return ApiResponse.ok(Map.of("taskId", id, "status", "PENDING", "message", "任务已恢复，将在下一次回传扫描时重试"));
  }

  public record EmployeePushCommand(
      @NotBlank @Size(max = 50) String sourceSystem,
      @NotEmpty @Size(max = 500) List<EmployeeInput> employees) {}

  public record EmployeeInput(
      @Size(max = 191) String externalUserId,
      @NotBlank @Size(max = 100) String name,
      @NotBlank @Pattern(regexp = "^1[0-9]{10}$") String phone,
      @Size(max = 254) String email,
      @Size(max = 100) String employeeNo,
      @Size(max = 10) String effectiveDate) {
    static PreOnboardingIntegrationService.EmployeeInput from(EmployeeInput input) {
      return new PreOnboardingIntegrationService.EmployeeInput(input.externalUserId(), input.name(), input.phone(), input.email(), input.employeeNo(), input.effectiveDate());
    }
  }
}
