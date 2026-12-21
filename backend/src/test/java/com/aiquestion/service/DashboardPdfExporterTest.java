package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;

class DashboardPdfExporterTest {
  private static String firstPage(org.apache.pdfbox.pdmodel.PDDocument pdf) throws Exception {
    var reader = new PDFTextStripper();
    reader.setEndPage(1);
    return reader.getText(pdf).replaceAll("\\s+", "");
  }

  @Test void enterpriseUsesGradedFailuresRatherThanAssignedMinusPassed() throws Exception {
    // 100 应考，80 通过，另有 13 人次尚无成绩。
    var overview = new DashboardService.Overview(1,100,87,8,5,55,100,80,7,0,0,87.0,80.0);
    var data = new DashboardService.Result(overview, List.of(), List.of(),
        List.of(Map.of("name","岗前培训","assigned",100L,"completed",87L,"completionRate",87.0,"studiedHours",55)),
        1,1,10,"2026-12-21T08:00:00Z");
    var report = new DashboardService.Report(data,List.of("培训时间：全部时间","学员：全部学员"),false);
    try (var pdf = Loader.loadPDF(DashboardPdfExporter.write(report))) {
      var top = firstPage(pdf);
      assertTrue(top.contains("考试未通过人次7人次"));
      assertTrue(top.contains("待完成人次13人次"));
      assertTrue(top.contains("培训完成分布"));
      assertEquals(3, pdf.getNumberOfPages());
    }
  }

  @Test void reportContainsChineseExactDurationsAndAllRowsAcrossPages() throws Exception {
    var rows = new ArrayList<Map<String,Object>>();
    for (int i=1;i<=85;i++) rows.add(Map.of("name", "培训"+i+"：企业新员工学习与安全培训长名称验证", "assigned", 4L,
        "completed", 2L, "completionRate", 50.0, "overdue", 1L, "studiedHours", 90/3600.0));
    var overview = new DashboardService.Overview(85,340,170,85,85,25+90/3600.0,100,80,7,85,0,50.0,80.0);
    var data = new DashboardService.Result(overview, List.of(Map.of("name","研发部门","assigned",340L,"completed",170L,"rate",50.0)),
        List.of(Map.of("date","2026-11-27","count",2L)),rows,85,1,10,"2026-11-27T08:00:00Z");
    var report = new DashboardService.Report(data,List.of("培训时间：全部时间", "学员：张三 · 当前部门：研发部门"),true);
    byte[] bytes = DashboardPdfExporter.write(report);
    try (var pdf=Loader.loadPDF(bytes)) {
      String text = new PDFTextStripper().getText(pdf);
      assertTrue(text.contains("个人培训报告"));
      assertTrue(text.contains("待完成课程数"));
      assertTrue(text.contains("170 场"));
      assertTrue(firstPage(pdf).contains("考试未通过场次7场"));
      assertFalse(text.contains("逾期需跟进"));
      assertTrue(text.contains("25小时1分30秒"));
      assertTrue(text.contains("培训85"));
      assertTrue(text.contains("统计口径"));
      assertTrue(pdf.getNumberOfPages()>3);
      for(var page:pdf.getPages()) assertTrue(page.getMediaBox().getWidth()<600);
    }
    Files.createDirectories(Path.of("target/report-preview"));
    Files.write(Path.of("target/report-preview/long-personal.pdf"),bytes);
  }

  @Test void emptyReportHasNoInventedRatesAndRemainsReadable() throws Exception {
    var data=new DashboardService.Result(new DashboardService.Overview(0,0,0,0,0,0,0,0,0,0,0,null,null),List.of(),List.of(),List.of(),0,1,10,"2026-11-27T08:00:00Z");
    byte[] bytes=DashboardPdfExporter.write(new DashboardService.Report(data,List.of("培训时间：全部时间"),false));
    try(var pdf=Loader.loadPDF(bytes)) {
      String text=new PDFTextStripper().getText(pdf);
      assertTrue(text.contains("暂无"));
      assertFalse(text.contains("NaN"));
      assertTrue(text.contains("企业培训报告"));
      assertTrue(text.contains("待完成人次"));
      assertTrue(text.contains("0 人次"));
      assertTrue(firstPage(pdf).contains("考试未通过人次0人次"));
      assertFalse(text.contains("逾期需跟进"));
    }
    Files.createDirectories(Path.of("target/report-preview"));
    Files.write(Path.of("target/report-preview/empty.pdf"),bytes);
  }
}
