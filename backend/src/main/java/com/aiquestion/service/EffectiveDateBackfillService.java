package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.repository.EffectiveDateBackfillRepository;
import com.aiquestion.repository.EffectiveDateBackfillRepository.Change;
import com.aiquestion.repository.EffectiveDateBackfillRepository.Employee;
import com.aiquestion.repository.TrainingEligibilityRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EffectiveDateBackfillService {
    public record Entry(String name, String phone, String effectiveDate) {}
    public record Row(Long employeeId, String name, String phoneTail, String departmentName,
                      String effectiveDate, String currentDate, String status) {}
    public record Preview(String id, long expiresAt, List<Row> rows, int ready, int skipped) {}
    public record Result(int updated, int skipped) {}
    private record Plan(List<Change> changes, String snapshot) {}

    private final EffectiveDateBackfillRepository repository;
    private final TrainingEligibilityRepository locks;
    private final ObjectMapper json;

    public EffectiveDateBackfillService(EffectiveDateBackfillRepository repository,
                                        TrainingEligibilityRepository locks, ObjectMapper json) {
        this.repository = repository;
        this.locks = locks;
        this.json = json;
    }

    @Transactional
    public Preview preview(long owner, List<Entry> entries) {
        if (entries == null || entries.isEmpty() || entries.size() > 100)
            throw bad("每次请提交 1 至 100 行名单");
        var inputs = new ArrayList<Entry>();
        for (int i = 0; i < entries.size(); i++) inputs.add(validate(entries.get(i), i + 1));
        var counts = inputs.stream().collect(Collectors.groupingBy(Entry::phone, Collectors.counting()));
        var matches = repository.matches(owner, List.copyOf(counts.keySet())).stream()
                .collect(Collectors.groupingBy(Employee::phone));
        var rows = new ArrayList<Row>();
        var selected = new ArrayList<Employee>();
        var changes = new ArrayList<Change>();
        for (var input : inputs) {
            var candidates = matches.getOrDefault(input.phone(), List.of());
            Employee employee = null;
            String status;
            if (counts.get(input.phone()) > 1) status = "DUPLICATE";
            else if (candidates.isEmpty()) status = "MISSING";
            else if (candidates.size() != 1 || !input.name().equals(candidates.get(0).name().strip())) status = "MISMATCH";
            else {
                employee = candidates.get(0);
                if (employee.currentDate() != null) status = "EXISTS";
                else {
                    status = "READY";
                    selected.add(employee);
                    changes.add(new Change(employee.id(), input.effectiveDate()));
                }
            }
            rows.add(new Row(employee == null ? null : employee.id(), input.name(), input.phone().substring(7),
                    employee == null ? null : employee.departmentName(), input.effectiveDate(),
                    employee == null ? null : employee.currentDate(), status));
        }
        if (changes.isEmpty()) return new Preview(null, 0, rows, 0, rows.size());
        String id = UUID.randomUUID().toString();
        int skipped = rows.size() - changes.size();
        long expires = System.currentTimeMillis() + 600_000;
        try {
            var plan = new Plan(changes, snapshot(selected));
            repository.insert(owner, id, json.writeValueAsString(plan), skipped, expires);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法生成补录预览", e);
        }
        return new Preview(id, expires, rows, changes.size(), skipped);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Result execute(long owner, String id) {
        if (id == null || id.isBlank() || id.length() != 36) throw bad("请先预览补录名单");
        // Same enterprise lock as HR pushes. Re-read identity and effective date before applying the plan.
        locks.lockAllocationOwner(owner);
        var op = repository.lockOperation(owner, id);
        if (op == null) throw new BusinessException(ErrorCode.NOT_FOUND, "找不到本企业的补录预览");
        Plan plan;
        try {
            plan = json.readValue(op.plan(), Plan.class);
        } catch (JsonProcessingException e) {
            throw bad("补录预览不可用，请重新预览");
        }
        var result = new Result(plan.changes().size(), op.skipped());
        if (op.applied()) return result;
        var ids = plan.changes().stream().map(Change::employeeId).toList();
        var employees = repository.lockEmployees(owner, ids);
        if (System.currentTimeMillis() >= op.expiresAt()) throw bad("预览已过期，请重新预览");
        if (employees.size() != ids.size() || !snapshot(employees).equals(plan.snapshot())
                || repository.updateDates(owner, plan.changes()) != ids.size()
                || repository.complete(owner, id) != 1)
            throw bad("学员资料或入职日期已变化，本次未写入，请重新预览");
        return result;
    }

    // Bind the preview to exact identities without retaining a second copy of names and phones.
    private String snapshot(List<Employee> employees) {
        try {
            var sorted = employees.stream().sorted(Comparator.comparingLong(Employee::id)).toList();
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(sorted)));
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("无法核对学员信息", e);
        }
    }

    private static Entry validate(Entry input, int line) {
        if (input == null || input.name() == null || input.name().isBlank() || input.name().length() > 100
                || input.phone() == null || !input.phone().strip().matches("1[0-9]{10}"))
            throw bad("第 " + line + " 行姓名或手机号无效");
        try {
            String day = input.effectiveDate();
            if (day != null && day.matches("[1-9][0-9]{3}-[0-9]{2}-[0-9]{2}"))
                return new Entry(input.name().strip(), input.phone().strip(), LocalDate.parse(day).toString());
        } catch (DateTimeParseException ignored) {
            // Report the input row, without exposing personal information.
        }
        throw bad("第 " + line + " 行预计入职时间无效，请使用 yyyy-MM-dd 格式");
    }

    private static BusinessException bad(String message) {
        return new BusinessException(ErrorCode.BAD_REQUEST, message);
    }
}
