package com.aiquestion.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.aiquestion.common.BusinessException;
import com.aiquestion.common.ErrorCode;
import com.aiquestion.common.GlobalExceptionHandler;
import com.aiquestion.controller.OrganizationController;
import com.aiquestion.repository.OrganizationRepository;
import java.util.List;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

class OrganizationDepartmentTransferTest {
  @Test void transferIsTenantScopedAndRollsBackWhenAssignmentFails() throws Exception {
    var db = new JdbcDataSource();
    db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=FALSE");
    try (var connection = db.getConnection(); var sql = connection.createStatement()) {
      sql.execute("""
          CREATE TABLE organization_department(id BIGINT PRIMARY KEY, created_by BIGINT, status VARCHAR);
          CREATE TABLE organization_employee(id BIGINT PRIMARY KEY, created_by BIGINT, department_id BIGINT, status VARCHAR);
          INSERT INTO organization_department VALUES (1,7,'ACTIVE'),(2,7,'ACTIVE'),(3,8,'ACTIVE');
          INSERT INTO organization_employee VALUES (11,7,1,'ACTIVE'),(12,7,1,'INACTIVE'),(13,7,2,'ACTIVE'),(14,8,3,'ACTIVE');
          """);
      var jdbc = new JdbcTemplate(db);
      var factory = new SqlSessionFactoryBean();
      factory.setDataSource(db);
      factory.setMapperLocations(new ClassPathResource("mapper/DashboardRepository.xml"),
          new ClassPathResource("mapper/OrganizationRepository.xml"));
      var repository = new SqlSessionTemplate(factory.getObject()).getMapper(OrganizationRepository.class);
      var assignments = mock(RequiredTrainingAssignmentService.class);
      var transaction = new TransactionInterceptor();
      transaction.setTransactionManager(new DataSourceTransactionManager(db));
      transaction.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
      var proxy = new ProxyFactory(new OrganizationService(repository, assignments));
      proxy.addAdvice(transaction);
      var controller = new OrganizationController((OrganizationService) proxy.getProxy(), mock(EmployeeWorkbookService.class));
      var mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler())
          .defaultRequest(put("/").requestAttr("managementUserId", 7L).contentType(MediaType.APPLICATION_JSON)).build();

      String path = "/management/employees/department";
      String batch = "{\"employeeIds\":[13,12,11],\"departmentId\":2}";
      String departments = "SELECT department_id FROM organization_employee ORDER BY id";
      mvc.perform(put(path).content("{\"employeeIds\":[11,14],\"departmentId\":2}")).andExpect(status().isNotFound());
      mvc.perform(put(path).content("{\"employeeIds\":[11],\"departmentId\":3}")).andExpect(status().isBadRequest());
      assertEquals(List.of(1L, 1L, 2L, 3L), jdbc.queryForList(departments, Long.class));

      doThrow(new BusinessException(ErrorCode.BAD_REQUEST, "补分配失败")).doNothing()
          .when(assignments).assignEmployee(11L, 7L);
      mvc.perform(put(path).content(batch)).andExpect(status().isBadRequest());
      assertEquals(List.of(1L, 1L, 2L, 3L), jdbc.queryForList(departments, Long.class));
      mvc.perform(put(path).content(batch)).andExpect(status().isOk())
          .andExpect(jsonPath("$.data.changedCount").value(2)).andExpect(jsonPath("$.data.unchangedCount").value(1));
      assertEquals(List.of(2L, 2L, 2L, 3L), jdbc.queryForList(departments, Long.class));
      assertEquals("INACTIVE", jdbc.queryForObject("SELECT status FROM organization_employee WHERE id=12", String.class));
      mvc.perform(put(path).content(batch)).andExpect(status().isOk())
          .andExpect(jsonPath("$.data.changedCount").value(0)).andExpect(jsonPath("$.data.unchangedCount").value(3));
      verify(assignments, times(2)).assignEmployee(11L, 7L);
    }
  }
}
