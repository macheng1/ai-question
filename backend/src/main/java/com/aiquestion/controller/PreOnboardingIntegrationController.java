package com.aiquestion.controller;

import com.aiquestion.common.ApiResponse;
import com.aiquestion.service.PreOnboardingIntegrationService;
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

  public PreOnboardingIntegrationController(PreOnboardingIntegrationService service) { this.service = service; }

  @PostMapping("/employees")
  @ResponseStatus(HttpStatus.OK)
  public ApiResponse<Map<String, Object>> push(
      @RequestHeader(value = "X-API-Key", required = false) String apiKey,
      HttpServletRequest request,
      @Valid @RequestBody EmployeePushCommand command) {
    service.authenticate(apiKey, request.getRemoteAddr());
    return service.push(command.sourceSystem(), command.employees().stream().map(EmployeeInput::from).toList());
  }

  public record EmployeePushCommand(
      @NotBlank @Size(max = 50) String sourceSystem,
      @NotEmpty @Size(max = 500) List<@Valid EmployeeInput> employees) {}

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
