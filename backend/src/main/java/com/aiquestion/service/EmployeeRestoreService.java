package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.repository.EmployeeRestoreRepository;
import com.aiquestion.repository.MaintenanceRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EmployeeRestoreService {
  public record Batch(String id, Object deletedAt, List<MaintenanceService.Target> employees, List<Long> restored) {}
  public record Page(List<Batch> batches, boolean hasMore) {}
  private static final List<String> TABLES = List.of(
      "organization_employee","organization_external_identity","training_scope_target","assessment_scope_target",
      "training_audience","assessment_roster","learner_paper_binding","candidate_learning_session",
      "candidate_video_progress","candidate_material_progress","training_recovery_credit","training_video_exemption","assessment_participant",
      "assessment_attempt","assessment_attempt_question","assessment_answer","assessment_candidate_guard",
      "learning_clock","training_survey_response","training_reminder_delivery");
  private final EmployeeRestoreRepository repo;
  private final MaintenanceRepository maintenance;
  private final TrainingAudienceService audience;
  private final ObjectMapper json;
  public EmployeeRestoreService(EmployeeRestoreRepository repo, MaintenanceRepository maintenance,
      TrainingAudienceService audience, ObjectMapper json) {
    this.repo=repo; this.maintenance=maintenance; this.audience=audience;
    this.json=json.copy().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
  }
  private <T> T read(String value, TypeReference<T> type) {
    try { return json.readValue(value,type); }
    catch (java.io.IOException e) { throw invalid("归档格式异常，请联系管理员核对"); }
  }
  @Transactional(readOnly=true)
  public Page list(long owner, int page) {
    if (page<1) throw invalid("页码无效");
    var rows=repo.batches(owner,(page-1L)*10);
    var result=new ArrayList<Batch>();
    for(var row:rows.stream().limit(10).toList()) {
      String id=row.get("id").toString();
      result.add(new Batch(id,row.get("completed_at"),read(row.get("employees").toString(), new TypeReference<>(){}),repo.restored(id)));
    }
    return new Page(result,rows.size()>10);
  }

  @Transactional
  public void restore(long owner, String operation, List<Long> ids) {
    if(ids==null || ids.isEmpty() || ids.size()>100 || ids.stream().anyMatch(id->id==null || id<=0))
      throw invalid("请选择 1 至 100 名学员");
    audience.lockAllocationOwner(owner);
    var op=maintenance.operation(owner,operation);
    if(op==null || !"SUCCEEDED".equals(op.get("status"))) throw invalid("找不到本企业的已完成删除操作");
    MaintenanceService.Preview preview=read(op.get("preview_json").toString(),new TypeReference<>(){});
    if(preview.selection()==null || !"WITH_EMPLOYEES".equals(preview.selection().employeeMode()) ||
        !preview.employees().stream().map(MaintenanceService.Target::id).toList().containsAll(ids))
      throw invalid("所选学员不属于本次删除归档");
    var selected=new HashSet<>(ids);
    selected.removeAll(repo.restored(operation));
    if(selected.isEmpty()) return;
    var tables=repo.archivedTables(operation);
    if(!tables.contains("organization_employee") || !TABLES.containsAll(tables)) throw invalid("归档缺失或包含当前版本不支持的数据");
    var sessions=new HashSet<Long>(); var participants=new HashSet<Long>(); var attempts=new HashSet<Long>();
    var employees=new HashSet<Long>();
    try {
      for(String table:TABLES) {
        if(!tables.contains(table)) continue;
        var types=new HashMap<String,String>();
        for(var column:repo.columns(table)) types.put(column.get("col").toString(),column.get("typ").toString());
        int count=0;
        for(int batch=0;;batch++) {
          String data=repo.archive(operation,table,batch);
          if(data==null) break;
          List<Map<String,Object>> rows=read(data,new TypeReference<>(){});
          count+=rows.size();
          for(var row:rows) {
            boolean belongs=switch(table) {
              case "organization_employee" -> selected.contains(number(row,"id"));
              case "organization_external_identity" -> selected.contains(number(row,"local_id"));
              case "training_scope_target","assessment_scope_target" -> selected.contains(number(row,"target_id"));
              case "candidate_video_progress","candidate_material_progress" -> sessions.contains(number(row,"session_id"));
              case "assessment_attempt" -> participants.contains(number(row,"participant_id"));
              case "assessment_attempt_question","assessment_answer" -> attempts.contains(number(row,"attempt_id"));
              default -> selected.contains(number(row,"employee_id"));
            };
            if(!belongs) continue;
            if(!types.keySet().containsAll(row.keySet())) throw invalid("数据表结构已变更，请核对归档");
            if(table.equals("organization_employee")) {
              if(number(row,"created_by")!=owner || repo.department(owner,number(row,"department_id"))!=1)
                throw invalid("学员原部门不存在或企业归属不一致，无法恢复");
              employees.add(number(row,"id"));
            } else if(table.equals("candidate_learning_session")) {
              sessions.add(number(row,"id"));
              row.put("token",UUID.randomUUID().toString());
            } else if(table.equals("assessment_participant")) participants.add(number(row,"id"));
            else if(table.equals("assessment_attempt")) attempts.add(number(row,"id"));
            if (table.equals("training_scope_target") && repo.userScopedTraining(owner,number(row,"training_id")) == null)
              throw invalid("原培训的分配范围已变化，请核对后恢复");
            if (table.equals("assessment_scope_target") && repo.userScopedExam(owner,number(row,"task_id")) == null)
              throw invalid("原考试的分配范围已变化，请核对后恢复");
            row.replaceAll((key,value)->value!=null && "timestamp".equals(types.get(key))
                ? Timestamp.from(LocalDateTime.parse(value.toString()).toInstant(ZoneOffset.UTC)) : value);
            if (table.equals("learning_clock")) {
              // Resume timing from the next playback heartbeat.
              row.remove("credited_at");
              row.put("video_key", null);
              row.put("video_carry_seconds", 0);
            }
            if (table.equals("training_recovery_credit")) {
              if (!sessions.contains(number(row,"session_id")) || repo.restoreCredit(owner,row)!=1)
                throw invalid("历史学时关联的培训或学习会话已变化，本次恢复已回滚");
            } else repo.insertRow(table,row);
          }
        }
        String label=MaintenanceTable.valueOf(table.toUpperCase(Locale.ROOT)).label;
        if(preview.items().stream().filter(item->label.equals(item.label())).mapToInt(MaintenanceService.Item::count).sum()!=count)
          throw invalid("归档记录数量不完整，请核对后恢复");
      }
      if(!employees.equals(selected) || preview.items().size()!=tables.size()) throw invalid("归档不完整，无法恢复");
      for(long employee:selected) repo.receipt(operation,employee);
    } catch(DataIntegrityViolationException e) {
      throw invalid("原编号、手机号等已占用，或关联数据已变化，本次恢复已回滚");
    }
  }

  private static long number(Map<String,Object> row,String key) {
    Object value=row.get(key);
    if(value instanceof Number n) return n.longValue();
    throw invalid("归档中的关联编号无效");
  }
  private static BusinessException invalid(String message) { return new BusinessException(ErrorCode.BAD_REQUEST,message); }
}
