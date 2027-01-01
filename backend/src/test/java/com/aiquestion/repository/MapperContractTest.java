package com.aiquestion.repository;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.regex.Pattern;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/** Architectural contract: runtime persistence is named MyBatis statements, never arbitrary SQL. */
class MapperContractTest {
  // H2 的 MySQL 模式也支持窗口函数，单靠查询结果测试无法发现 MySQL 5.7 上的语法错误。
  @Test
  void runtimeMappersAvoidWindowFunctionsForMySql57() throws Exception {
    var window = Pattern.compile("\\)\\s*OVER\\s*\\(", Pattern.CASE_INSENSITIVE);
    var violations = new ArrayList<String>();
    try (var paths = Files.walk(Path.of("src/main/resources/mapper"))) {
      for (var path : paths.filter(p -> p.toString().endsWith(".xml")).toList()) {
        String xml = Files.readString(path).replaceAll("(?s)<!--.*?-->", "");
        if (window.matcher(xml).find()) violations.add(path.getFileName().toString());
      }
    }
    assertTrue(violations.isEmpty(), () -> "MySQL 5.7 不支持窗口函数: " + violations);
  }

  @Test
  void recoverySubqueryKeepsOuterReferencesOutOfJoinOnForMySql57() throws Exception {
    var configuration = new Configuration();
    try (var stream = getClass().getResourceAsStream("/mapper/TrainingRecoveryRepository.xml")) {
      new XMLMapperBuilder(stream, configuration, "TrainingRecoveryRepository.xml", configuration.getSqlFragments()).parse();
    }
    var statement = configuration.getMappedStatement(TrainingRecoveryRepository.class.getName() + ".learners");
    var join = Pattern.compile("(?is)\\bJOIN\\s+training_correction\\s+o\\s+ON\\s+(.*?)\\bWHERE\\b");
    for (boolean lock : new boolean[]{false, true}) {
      var sql = statement.getBoundSql(java.util.Map.of("training", 1L, "currentVideo", 22L,
          "oldVideo", 20L, "lock", lock)).getSql();
      var on = join.matcher(sql);
      assertTrue(on.find(), "缺少补录操作关联");
      assertFalse(Pattern.compile("(?i)\\bt\\.").matcher(on.group(1)).find(),
          () -> "子查询 ON 不应引用外层培训表：" + on.group(1));
      assertEquals(lock, sql.stripTrailing().endsWith("FOR UPDATE"));
    }
  }

  @Test
  void invitationFilterBuildsTenantScopedSqlForTrainingAndLearnerQueries() throws Exception {
    var configuration = new Configuration();
    try (var stream = Files.newInputStream(Path.of("src/main/resources/mapper/DashboardRepository.xml"))) {
      new XMLMapperBuilder(stream, configuration, "DashboardRepository.xml", configuration.getSqlFragments()).parse();
    }
    for (String statement : java.util.List.of("trainings", "rows")) {
      var mapped = configuration.getMappedStatement("com.aiquestion.repository.DashboardRepository." + statement);
      var filters = new java.util.HashMap<String, Object>();
      var params = java.util.Map.of("owner", 1L, "filters", filters);
      assertFalse(mapped.getBoundSql(params).getSql().contains("pre_onboarding_batch"));
      filters.put("inviteStart", java.time.LocalDateTime.of(2026, 12, 10, 0, 0));
      filters.put("inviteEnd", java.time.LocalDateTime.of(2026, 12, 11, 0, 0));
      String sql = mapped.getBoundSql(params).getSql();
      assertTrue(sql.contains("b.status IN ('COMPLETED', 'PARTIAL')"));
      assertTrue(sql.contains("bi.result IN ('CREATED', 'UPDATED', 'UNCHANGED')"));
      assertTrue(sql.contains("b.enterprise_id=?"));
      assertTrue(sql.contains("bi.employee_id=" + (statement.equals("trainings") ? "scope.employee_id" : "ta.employee_id")));
      assertFalse(sql.contains("${"));
    }
  }

  @Test
  void allXmlStatementsAndRepositoryMethodsAreBound() throws Exception {
    var configuration = new Configuration();
    configuration.setMapUnderscoreToCamelCase(true);
    var resources = new PathMatchingResourcePatternResolver().getResources("classpath*:mapper/*.xml");
    assertTrue(resources.length > 0);
    for (var resource : resources) {
      try (var stream = resource.getInputStream()) {
        new XMLMapperBuilder(stream, configuration, resource.toString(), configuration.getSqlFragments()).parse();
      }
    }
    configuration.getMappedStatementNames(); // Force deferred references/result maps to resolve.
    for (var mapper : configuration.getMapperRegistry().getMappers()) {
      for (var method : mapper.getMethods()) {
        if (!Modifier.isAbstract(method.getModifiers())) continue;
        assertTrue(configuration.hasStatement(mapper.getName() + "." + method.getName()),
            () -> "Missing XML statement: " + mapper.getSimpleName() + "." + method.getName());
      }
    }
  }

  @Test
  void callbackRetriesUseFixedFiveMinuteDelayAndStopAfterFiveAttempts() throws Exception {
    var configuration = new Configuration();
    try (var stream = Files.newInputStream(Path.of("src/main/resources/mapper/PreOnboardingIntegrationRepository.xml"))) {
      new XMLMapperBuilder(stream, configuration, "PreOnboardingIntegrationRepository.xml", configuration.getSqlFragments()).parse();
    }
    var statement = configuration.getMappedStatement("com.aiquestion.repository.PreOnboardingIntegrationRepository.markCallbackRetry");
    String sql = statement.getBoundSql(java.util.Map.of(
        "retryCount", 2, "httpStatus", 500, "error", "failed", "id", 1L,
        "requestId", "request", "claimToken", "claim")).getSql();
    assertTrue(sql.contains("DATE_ADD(CURRENT_TIMESTAMP(3), INTERVAL 5 MINUTE)"));
    assertTrue(sql.contains("WHEN ?&gt;=5" ) || sql.contains("WHEN ?>=5" ) || sql.contains("WHEN ? >= 5"));
    assertFalse(sql.contains("INTERVAL CASE"));
  }

  @Test
  void runtimeDoesNotExecuteSqlOutsideMapperXml() throws Exception {
    var violations = new ArrayList<String>();
    try (var paths = Files.walk(Path.of("src/main/java/com/aiquestion"))) {
      for (var path : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
        var source = Files.readString(path);
        if (source.contains("JdbcTemplate") || source.contains("NamedParameterJdbcTemplate")
            || source.matches("(?s).*@(Select|Insert|Update|Delete|SelectProvider|InsertProvider|UpdateProvider|DeleteProvider)\\s*\\(.*")
            || source.contains("org.apache.ibatis.annotations.Select(")) violations.add(path.toString());
      }
    }
    assertEquals(java.util.List.of(), violations, "Runtime SQL must live in mapper XML (Flyway migrations are excluded)");
  }
}
