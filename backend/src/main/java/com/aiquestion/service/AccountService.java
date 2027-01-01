package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.security.*;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import com.aiquestion.repository.AccountRepository;
import com.aiquestion.repository.RepositoryRows;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import java.util.List;
import java.util.Map;

/**
 * Resolves authenticated accounts; employee credentials never become management identities.
 */
@Service
public class AccountService {

    private final AccountRepository persistence;

    private final JwtTokenService tokens;

    private final PasswordEncoder encoder;

    public AccountService(AccountRepository persistence, JwtTokenService tokens, PasswordEncoder encoder) {
        this.persistence = persistence;
        this.tokens = tokens;
        this.encoder = encoder;
    }

    public record Profile(long userId, String name, String phone, String email, String unitName, String departmentName, AccountType accountType, long enterpriseId) {
    }

    public record LearnerProfile(@JsonUnwrapped Profile profile, String effectiveDate) {}

    public Profile loginAdministrator(String phone, String password) {
        record Administrator(long id, String name, String phone, String unitName, String hash) {
        }
        var rows = persistence.findActiveAdministratorsByPhone(phone).stream().map(rs -> new Administrator(com.aiquestion.repository.RepositoryRows.longValue(rs, "id"), com.aiquestion.repository.RepositoryRows.string(rs, "name"), com.aiquestion.repository.RepositoryRows.string(rs, "phone"), com.aiquestion.repository.RepositoryRows.string(rs, "unit_name"), com.aiquestion.repository.RepositoryRows.string(rs, "password_hash"))).toList();
        if (rows.size() != 1 || !encoder.matches(password, rows.get(0).hash()))
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
        var user = rows.get(0);
        return new Profile(user.id(), user.name(), user.phone(), null, user.unitName(), null, AccountType.ADMIN, user.id());
    }

    public AccountIdentity requireAdministrator(String authorization) {
        var identity = current(authorization);
        if (identity.accountType() != AccountType.ADMIN)
            throw new BusinessException(ErrorCode.FORBIDDEN);
        return identity;
    }

    public AccountIdentity current(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer "))
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        String subject;
        try {
            subject = tokens.subject(authorization.substring(7), false);
        } catch (RuntimeException error) {
            throw new BusinessException(ErrorCode.INVALID_TOKEN);
        }
        try {
            if (subject.startsWith("employee:")) {
                var profile = employee(Long.parseLong(subject.substring(9)));
                com.aiquestion.common.BackendLogContext.bind(profile.enterpriseId());
                return new AccountIdentity(profile.userId(), AccountType.EMPLOYEE, profile.enterpriseId());
            }
            long id = Long.parseLong(subject);
            if (com.aiquestion.repository.RepositoryRows.one(persistence.countActiveAdministrator(id)) != 1)
                throw new BusinessException(ErrorCode.UNAUTHORIZED);
            com.aiquestion.common.BackendLogContext.bind(id);
            return new AccountIdentity(id, AccountType.ADMIN, id);
        } catch (NumberFormatException error) {
            throw new BusinessException(ErrorCode.INVALID_TOKEN);
        }
    }

    public AccountIdentity requireEmployee(String authorization) {
        var identity = current(authorization);
        if (identity.accountType() != AccountType.EMPLOYEE)
            throw new BusinessException(ErrorCode.FORBIDDEN);
        return identity;
    }

    public Profile employee(long id) {
        return employeeProfile(requireActiveRow(persistence.findActiveEmployeeProfile(id)));
    }

    public LearnerProfile learnerProfile(String authorization) {
        var identity = requireEmployee(authorization);
        var row = requireActiveRow(persistence.findLearnerProfile(identity.enterpriseId(), identity.accountId()));
        return new LearnerProfile(employeeProfile(row), RepositoryRows.string(row, "effectiveDate"));
    }

    private Map<String, Object> requireActiveRow(List<Map<String, Object>> rows) {
        if (rows.size() != 1)
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        return rows.get(0);
    }

    private Profile employeeProfile(Map<String, Object> row) {
        return new Profile(RepositoryRows.longValue(row, "id"), RepositoryRows.string(row, "name"),
                RepositoryRows.string(row, "phone"), RepositoryRows.string(row, "email"),
                RepositoryRows.string(row, "unit_name"), RepositoryRows.string(row, "department_name"),
                AccountType.EMPLOYEE, RepositoryRows.longValue(row, "created_by"));
    }
}
