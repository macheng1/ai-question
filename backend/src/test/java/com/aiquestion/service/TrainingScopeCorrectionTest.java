package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.aiquestion.common.BusinessException;
import com.aiquestion.repository.TrainingAudienceRepository;
import com.aiquestion.repository.TrainingRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TrainingScopeCorrectionTest {
    private final TrainingAudienceRepository audience = mock(TrainingAudienceRepository.class);
    private final TrainingEligibilityService eligibility = mock(TrainingEligibilityService.class);
    private final TrainingRepository trainings = mock(TrainingRepository.class);
    private final TrainingScopeCorrection corrections = new TrainingScopeCorrection(audience, eligibility, trainings, new ObjectMapper());

    @BeforeEach void fixtures() {
        when(audience.lockTraining(1L)).thenReturn(List.of(Map.of("created_by", 2L, "publication_status", "PUBLISHED", "assessment_id", 3L)));
        when(audience.findActiveDepartmentIds(2L)).thenReturn(List.of(100L, 200L));
        when(audience.findActiveEmployees(2L)).thenReturn(List.of(
                employee(11L, 100L), employee(12L, 100L), employee(13L, 200L), employee(14L, 200L), employee(15L, 200L)));
        when(audience.findAssignments(1L)).thenReturn(List.of(Map.of("employee_id",11L), Map.of("employee_id",12L), Map.of("employee_id",13L)));
        when(audience.findEmployeesWithHistory(1L)).thenReturn(List.of(11L));
        when(eligibility.excludedEmployees(3L,2L,1L)).thenReturn(Set.of(15L));
        when(eligibility.bind(3L,2L,1L,14L)).thenReturn(true);
    }

    @Test void removesOnlyUnusedAssignmentsAndKeepsSharedBinding() {
        var scope = new TrainingAudienceService.Scope("DEPARTMENT", List.of(200L));
        when(trainings.findDeletionBindings(1L,2L)).thenReturn(List.of(
                Map.of("employee_id",12L, "paper_id",4L,"training_ids","[1,5]"),
                Map.of("employee_id",12L, "paper_id",6L,"training_ids","[1]"),
                Map.of("employee_id",11L, "paper_id",4L,"training_ids","[1]")));
        var preview = corrections.preview(1,2,scope);
        assertEquals(1, preview.added());
        assertEquals(1, preview.removed());
        assertEquals(1, preview.retained());
        verifyNoInteractions(trainings);
        verify(audience,never()).deleteAssignment(anyLong(),anyLong());
        assertEquals(preview, corrections.apply(1,2,scope));
        verify(audience).insertAssignment(1L,14L,"E14","P14",200L,"D200",null);
        verify(audience).deleteAssignment(1L,12L);
        verify(audience,never()).deleteAssignment(1L,11L);
        verify(trainings).updateDeletionBinding(2L,12L,4L,"[5]",false);
        verify(trainings).deleteEmptyBinding(2L,12L,6L);
        verify(trainings,never()).deleteEmptyBinding(2L,11L,4L);
        verify(audience).updateAudienceType("DEPARTMENT",1L);
        verify(audience).insertScopeTarget(1L,200L);
    }

    @Test void rejectsIneligibleExplicitUserAndForeignDepartment() {
        assertThrows(BusinessException.class, () -> corrections.preview(1,2,new TrainingAudienceService.Scope("USERS",List.of(15L))));
        assertThrows(BusinessException.class, () -> corrections.preview(1,2,new TrainingAudienceService.Scope("DEPARTMENT",List.of(300L))));
    }

    @Test void fingerprintChangesIfDifferentEmployeesHaveHistoryDespiteEqualCounts() {
        var scope = new TrainingAudienceService.Scope("USERS",List.of(13L));
        var before = corrections.preview(1,2,scope);
        when(audience.findEmployeesWithHistory(1L)).thenReturn(List.of(12L));
        var after = corrections.preview(1,2,scope);
        assertEquals(before.retained(),after.retained());
        assertNotEquals(before.fingerprint(),after.fingerprint());
    }

    @Test void allEmployeesIncludesEligibleUnassignedUsers() {
        var counts = corrections.preview(1,2,new TrainingAudienceService.Scope("ALL",List.of()));
        assertEquals(1,counts.added());
        assertEquals(0,counts.removed());
        assertEquals(0,counts.retained());
    }

    private static Map<String,Object> employee(long id, long dept) {
        return Map.of("id",id,"name","E"+id,"phone","P"+id,"department_id",dept,"department_name","D"+dept);
    }
}
