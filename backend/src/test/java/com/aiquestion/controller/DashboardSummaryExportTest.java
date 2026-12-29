package com.aiquestion.controller;

import com.aiquestion.service.DashboardFilters;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.aiquestion.common.BusinessException;
import com.aiquestion.service.DashboardService;
import com.aiquestion.service.DashboardSummaryExporter;
import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class DashboardSummaryExportTest {
  private static final String BASE = "/management/dashboard/summary";
  private final DashboardService dashboard = mock(DashboardService.class);
  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new DashboardController(dashboard))
      .defaultRequest(get("/").requestAttr("managementUserId", 4L)).build();

  @Test void selectedTrainingsExportTheSameFilteredRecordsAsSelectAll() throws Exception {
    when(dashboard.exportSummary(4, DashboardFilters.of(null, null, LocalDate.of(2026,12,1), null, null, 6L, null, null), "trainings", "ALL"))
        .thenReturn(List.of(Map.of("id",9,"name","培训一"), Map.of("id",11L,"name","=1+2",
            "trainingStatus","ENDED","assigned",5,"completed",3,"pending",2)));
    mvc.perform(get(BASE+"/keys").param("tab","trainings").param("inviteStart","2026-12-01").param("departmentId","6"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data", org.hamcrest.Matchers.contains("9","11")));
    var bytes = mvc.perform(post(BASE+"/export").param("tab","trainings").param("inviteStart","2026-12-01")
            .param("departmentId","6").contentType(MediaType.APPLICATION_JSON).content("[11,11]"))
        .andExpect(status().isOk()).andExpect(header().string("Cache-Control","private, no-store"))
        .andReturn().getResponse().getContentAsByteArray();
    try (var book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
      var sheet = book.getSheet("培训清单");
      assertEquals(1, sheet.getLastRowNum());
      var row = sheet.getRow(1);
      assertEquals(CellType.STRING,row.getCell(0).getCellType());
      assertEquals("=1+2",row.getCell(0).getStringCellValue());
      assertEquals("已结束",row.getCell(1).getStringCellValue());
      assertEquals(2,row.getCell(4).getNumericCellValue());
    }
  }

  @Test void pendingRosterUsesTrainingEmployeeKeysForMailButEmployeeIdsForExport() throws Exception {
    var rows = List.<Map<String,Object>>of(Map.of("employeeId",7L,"name","张三","assigned",3,"completed",1,
        "pending",2,"notStarted",1,"inProgress",1,"pendingTrainingIds",List.of(2L,5L),"status","IN_PROGRESS","effectiveDate","2026-12-05"),
        Map.of("employeeId",8L,"name","李四","pendingTrainingIds",List.of(2L)));
    when(dashboard.exportSummary(4, DashboardFilters.of(null, null, null, null, null, null, null, null), "pendingPeople", "IN_PROGRESS"))
        .thenReturn(rows);
    mvc.perform(get(BASE+"/keys").param("tab","pendingPeople").param("status","IN_PROGRESS"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data",org.hamcrest.Matchers.contains("2-7","5-7","2-8")));
    var bytes = mvc.perform(post(BASE+"/export").param("tab","pendingPeople").param("status","IN_PROGRESS")
            .contentType(MediaType.APPLICATION_JSON).content("[7]"))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
    try (var book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
      var sheet=book.getSheet("待完成人员清单");
      assertEquals(1,sheet.getLastRowNum());
      var row=sheet.getRow(1);
      assertEquals("张三",row.getCell(0).getStringCellValue());
      assertEquals("预计入职时间",sheet.getRow(0).getCell(4).getStringCellValue());
      assertEquals("2026-12-05",row.getCell(4).getStringCellValue());
      assertEquals(3,row.getCell(5).getNumericCellValue());
      assertEquals(1,row.getCell(7).getNumericCellValue());
      assertEquals(1,row.getCell(8).getNumericCellValue());
      assertEquals(2,row.getCell(9).getNumericCellValue());
      assertEquals("进行中",row.getCell(10).getStringCellValue());
    }
  }

  @Test void unselectedExportIncludesAllMatchesAndDetailIncludesUnstartedLearners() throws Exception {
    when(dashboard.exportSummary(4, DashboardFilters.of(null, null, null, null, null, null, null, null), "people", "ALL"))
        .thenReturn(List.of(Map.of("employeeId",7L,"effectiveDate",LocalDate.of(2026,12,5),"pushedAt","2026-11-30T16:05:00Z"),
            Map.of("employeeId",8L,"pushedAt","2026-11-30T16:05:00Z")));
    mvc.perform(get(BASE+"/keys").param("tab","people"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data",org.hamcrest.Matchers.contains("7","8")));
    var bytes = mvc.perform(post(BASE+"/export").param("tab","people").contentType(MediaType.APPLICATION_JSON))
        .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
    try (var book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
      var sheet = book.getSheet("应完成人员清单");
      assertEquals(2,sheet.getLastRowNum());
      assertEquals("预计入职时间",sheet.getRow(0).getCell(4).getStringCellValue());
      assertEquals("2026-12-05",sheet.getRow(1).getCell(4).getStringCellValue());
      assertEquals("—",sheet.getRow(2).getCell(4).getStringCellValue());
    }
    when(dashboard.exportSummary(4, DashboardFilters.of(null, null, null, null, 6L, null, null, null), "learners", "PENDING"))
        .thenReturn(List.of(Map.of("name","未学习学员","status","NOT_STARTED","trainingName","培训","effectiveDate","2027-01-10")));
    var details = mvc.perform(post(BASE+"/export").param("tab","learners").param("trainingId","6")
            .param("status","PENDING")).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
    try (var book = new XSSFWorkbook(new ByteArrayInputStream(details))) {
      assertEquals("未开始",book.getSheet("学习日志").getRow(1).getCell(4).getStringCellValue());
      assertEquals("2027-01-10",book.getSheet("学习日志").getRow(1).getCell(15).getStringCellValue());
    }
  }

  @Test void staleOrEmptySelectionNeverFallsBackToTheEntireRoster() {
    var rows = List.<Map<String,Object>>of(Map.of("employeeId",7L));
    assertThrows(BusinessException.class, () -> DashboardSummaryExporter.write("people",rows,Set.of(7L,8L)));
    assertThrows(BusinessException.class, () -> DashboardSummaryExporter.write("people",rows,Set.of()));
    assertThrows(BusinessException.class, () -> DashboardSummaryExporter.write("learners",rows,Set.of(7L)));
    assertThrows(BusinessException.class, () -> DashboardSummaryExporter.write("logs",rows,null));
  }
}
