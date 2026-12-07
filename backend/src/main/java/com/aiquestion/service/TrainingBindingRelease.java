package com.aiquestion.service;

import com.aiquestion.repository.TrainingRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import java.util.function.LongPredicate;

final class TrainingBindingRelease {
    private TrainingBindingRelease() {}

    static void removeReferences(TrainingRepository trainings, ObjectMapper json, long trainingId,
                                 long owner, LongPredicate removeEmployee) {
        for (var binding : trainings.findDeletionBindings(trainingId, owner)) {
            long employee = ((Number) binding.get("employee_id")).longValue();
            if (!removeEmployee.test(employee)) continue;
            long paper = ((Number) binding.get("paper_id")).longValue();
            try {
                var ids = json.readValue(binding.get("training_ids").toString(), new TypeReference<List<Long>>() {});
                var remaining = ids.stream().filter(id -> id != trainingId).toList();
                if (remaining.isEmpty()) trainings.deleteEmptyBinding(owner, employee, paper);
                else trainings.updateDeletionBinding(owner, employee, paper, json.writeValueAsString(remaining), remaining.size() > 1);
            } catch (IOException e) {
                throw new IllegalStateException("培训试卷绑定数据异常", e);
            }
        }
    }
}
