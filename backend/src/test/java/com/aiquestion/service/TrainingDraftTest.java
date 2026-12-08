package com.aiquestion.service;

import com.aiquestion.common.BusinessException;
import com.aiquestion.repository.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TrainingDraftTest {
  final TrainingRepository repo = mock(TrainingRepository.class);
  final TrainingAudienceService audience = mock(TrainingAudienceService.class);
  final TrainingExamService exams = mock(TrainingExamService.class);
  final TrainingService service = spy(new TrainingService(repo, new ObjectMapper().findAndRegisterModules(), mock(AssessmentRosterService.class), audience, exams, mock(TrainingVideoStorage.class)));
  TrainingService.SaveTraining incomplete(String name) {
    return new TrainingService.SaveTraining(name,"说明",true,List.of(),1,null,null,null,new TrainingAudienceService.Scope("ALL",List.of()),null,null);
  }
  @Test void incompleteDraftDoesNotAllocateOrCreateExamAndRetriesReturnSameDraft() {
    when(repo.findDraftByRequest(2L,"draft-request")).thenReturn(List.of(7L));
    doReturn(Map.of("id",7L,"publicationStatus","DRAFT")).when(service).get(7L,2L);
    assertEquals(7L,service.saveDraft(incomplete("草稿"),2L,"draft-request").get("id"));
    verify(audience,never()).save(anyLong(),anyLong(),any());
    verifyNoInteractions(exams);
  }
  @Test void blankDraftNameRejectedBeforeWriting() {
    assertThrows(BusinessException.class,()->service.saveDraft(incomplete(" "),2L,"draft-request"));
    verifyNoInteractions(repo);
  }
  @Test void editingAnIncompleteDraftUpdatesTheOriginalWithoutPublishing() {
    when(repo.findById(7L,true)).thenReturn(List.of(Map.of("created_by",2L,"publication_status","DRAFT","version",1)));
    doReturn(Map.of("id",7L,"publicationStatus","DRAFT")).when(service).get(7L,2L);
    assertEquals("DRAFT",service.updateDraft(7L,incomplete("修改后"),2L).get("publicationStatus"));
    verify(repo).updateDraft(eq(7L),eq("修改后"),eq("说明"),anyString());
    verify(repo,never()).publishDraft(anyLong());
    verifyNoInteractions(audience,exams);
  }
  @Test void draftUpdateRejectsPublishedStaleAndForeignRecords() {
    for (var row : List.of(Map.<String,Object>of("created_by",2L,"publication_status","PUBLISHED","version",1),
        Map.<String,Object>of("created_by",2L,"publication_status","DRAFT","version",2),
        Map.<String,Object>of("created_by",3L,"publication_status","DRAFT","version",1))) {
      when(repo.findById(7L,true)).thenReturn(List.of(row));
      assertThrows(BusinessException.class,()->service.updateDraft(7L,incomplete("修改后"),2L));
    }
    verify(repo,never()).updateDraft(anyLong(),anyString(),anyString(),anyString());
  }
  @Test void draftCannotBeEnded() {
    when(repo.findById(7L,false)).thenReturn(List.of(Map.of("created_by",2L,"publication_status","DRAFT")));
    assertThrows(BusinessException.class,()->service.endTraining(7L,2L));
    verify(repo,never()).endTraining(anyLong());
  }
  @Test void draftCanBeDeletedWithoutSchedule() {
    when(repo.findById(eq(7L),anyBoolean())).thenReturn(List.of(Map.of("created_by",2L,"publication_status","DRAFT")));
    when(repo.countSurveyResponses(7L)).thenReturn(List.of(0L));
    when(repo.countSessionsBeforeDelete(7L)).thenReturn(List.of(0));
    when(repo.countMaterials(7L)).thenReturn(List.of(0));
    service.delete(7L,2L);
    verify(repo).deleteTraining(7L);
  }
}
