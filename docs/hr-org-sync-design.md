# 组织架构 / 人员同步对接方案（HR 开放平台 → ai-question）

> **状态**：方案待评审 · 生成日期 2026-11-21 · 基于分支 `codex/training-upgrade`
> **本文仅为设计文档，未修改任何业务代码、未执行任何数据库变更、未提交 Git。**
> **资料来源**：① 通过本机 Chrome 实读 Open Api Docs `10.0.2026.0201.01`（雷池 WAF 对服务端出口拦截，浏览器通道可读）；② 对本项目 `backend/` 的只读代码调研。

---

## 0. 结论先行（请先读这一节）

1. **方向必须掰清楚**：文档里名为「同步部门 / 同步分部 / 同步人员」的接口是 **OA 提供给第三方、把数据写入 OA** 的推送接口（`/api/hrm/restful/syncDepartment`、`syncEmployee`），方向是 **本项目 → OA**。而本需求是把 OA 的组织架构拉进本项目，方向是 **OA → 本项目**，因此**必须使用查询类接口**：`queryOrg`（组织）、`queryEmployee`（人员）。用错方向会导致数据写反、甚至污染 OA 生产组织数据。
2. **最大的结构冲突**：OA 是「分部(subcompany) + 部门(department)」两级甚至多级，且人员 `department` 是**数组**（一人可属多部门）；本项目 `organization_department` 是**一级平面表**（无 `parent_id`），`organization_employee.department_id` 是**单值**，产品文档明确「一级部门；每名员工一个部门」。这是本方案第一决策点。
3. **最大的上线风险**：当前分支 `V61__reset_business_data_and_admin.java` 是**无条件清库**迁移，会 `DELETE` 掉 `organization_department`、`organization_employee`、`organization_external_identity` 并重建 `id=1` 管理员。同步成果（含外部 ID 映射关系）会被清空 → 映射丢失后重跑同步会重复插入。**必须先处理 V61，再谈同步上线。**
4. **好消息**：项目在 V37 已经为「泛微同步」预留了 `organization_external_identity` 外部映射表（含 `source_system / entity_type / external_id / local_id / external_updated_at / last_synced_at` 与两个复合唯一键）、`organization_employee.employee_no` 和 `data_source` 字段，**但零业务接入**。本次可直接复用，不必重新设计匹配键。
5. **两种触发方式的实现形态**：初始化一次性同步推荐「管理端手动触发 + dry-run 预览」，**不建议**应用启动时自动跑；定期同步用 `@Scheduled` + 独立线程池 + MySQL `GET_LOCK` 多实例互斥，且**HTTP 拉取阶段不得持有数据库事务**。

---

## 1. 需求理解与范围

| 项 | 理解 | 待确认 |
|---|---|---|
| 目标 | 把 OA 开放平台的组织架构（分部 / 部门）与人员同步进 ai-question，作为学员/员工基础数据 | — |
| 场景一：初始化 | 系统首次部署 / 数据初始化时**全量同步一次** | 「初始化」是指「首次上线执行一次」还是「每次应用启动执行一次」？本文按前者设计 |
| 场景二：定期 | 按周期**同步成员**（人员），并同步其组织归属变化 | 周期频率、是否每次都全量拉组织 |
| 同步方向 | OA → 本项目（拉取） | 见第 0 节，请确认 |
| 同步范围 | 单企业（默认 `enterprise_id=1`）还是多企业 | 本项目是逻辑多租户（`enterprise_id = app_user.id`），需确定 corpid 与企业账号的映射 |

**不在本次范围**：单点登录 / 免登、回调订阅、把本项目数据回写 OA、业务模块（考勤/流程/日报等）同步。

---

## 2. 文档侧：接口能力清单（浏览器实读）

> 文档示例基址为 `http://192.168.9.160:10600/papi/openapi/...`（另在 token 示例中出现 `https://api.eteams.cn/oauth2/access_token`）。**均为示例地址，实际环境地址、应用路径前缀需联调核对并替换。**
> 文档为 JS 渲染，站内点击切换有 1 拍延迟；以下路径以页面 DOM 提取文本为准。

### 2.1 认证（所有业务接口都需 `access_token`）

| 接口 | URL | 方式 | 关键参数 |
|---|---|---|---|
| 获取 code 信息 | `/oauth2/authorize` | GET / POST | `corpid`(必选)、`response_type=code`(固定)、`state`(必选，≤128 字节) |
| 获取 accessToken 信息 | `/oauth2/access_token` | POST，`application/x-www-form-urlencoded` | `app_key`(必选)、`app_secret`(必选)、`grant_type=authorization_code`(固定)、`code`(必选) |
| 刷新 accessToken 信息 | 目录存在，未展开 | — | 待联调 |

- `app_key` / `app_secret` 在「开放平台创建应用」并**审核通过后显示**；应用类型含「通用的应用 / eteams免登第三方 / 第三方免登eteams / e-cology免登eteams / 回调集成套件」。
- `access_token` 的传递位置按接口而异：`queryOrg` 明确标为 **params**（query string），其余接口页多标为参数表首项，需联调确认是否支持 body。
- ⚠️ **自动化阻塞点**：`/oauth2/authorize` 是 OAuth2 授权端点，通常需要浏览器重定向/用户授权才能拿到 `code`。**后台无人值守的定时同步如何获得 `code`**（应用级凭证？长期 token？首次人工授权后缓存 refresh token 并自动刷新？）是联调第一优先问题，见附录 B。

### 2.2 组织读取（本需求主用）

| 接口 | URL | 方式 | 关键参数 | 文档评价 |
|---|---|---|---|---|
| **组织查询（含分部、部门）-高级搜索** | `/api/hrm/restful/queryOrg` | POST | `access_token`(params, 必选)、`ids`([Long] 组织id)、`codeList`([String] 编号)、`typeList`([String]，取值 **`department` 部门 / `subcompany` 分部**)、`containDisableOrg`(bool 含停用)、`containExtend`(bool 含自定义)、`current`(分页当前页)、`pageSize`(页大小，**最大 1000**)、上级组织相关参数 | **推荐使用** |
| 查询部门列表 | `/department/v2/list` | GET | `access_token`、`depid`(不传取整企业)、`status`(默认启用 / `0` 禁用 / `all` 全部)、`isDelete`(默认未删除 / `1` 删除 / `all` 全部) | **老接口，不推荐，存在性能问题**，文档要求优先用 queryOrg |
| 查询部门 | 目录存在 | — | — | 备选 |
| **按更新时间查询部门信息** | 目录存在 | — | — | 部门增量候选，待读 |
| 同步分部 / 同步部门 | `syncDepartment` = `/api/hrm/restful/syncDepartment` | POST，body JSON | `access_token` + `data: Array[Object]`；部门对象 `name`(必选)、`fullname`、`code`、`parent`(必选，上级组织，可为分部或部门) | ⚠️ **反向写入接口，本次不用** |

### 2.3 人员读取（本需求主用）

| 接口 | URL | 方式 | 关键参数 | 文档评价 |
|---|---|---|---|---|
| **人员查询-高级搜索** | `/api/hrm/restful/queryEmployee` | POST | `access_token`、`jobNumList`([String] 工号)、`subcompanyIds`、`departmentIds`、`ids`([String] 人员id)、`containUserInfo`(bool 加载个人信息)、`containEmployeeExtend`、`containUserInfoExtend`、`current`(分页当前页)、`pageSize`(推测) | **推荐使用**（文档明确「老接口请优先使用本接口」） |
| 按更新时间查询人员信息 | `/user/v3/findUpdateUser` | GET | `access_token`、`beginDate`、`endDate`（`yyyy-MM-dd HH:mm:ss`） | **老接口，文档红字标注「不推荐使用」**，但语义正合增量 |
| 查询所有人员 / 查询人员 | 目录存在 | — | — | 全量备选 |
| **查询所有彻底删除人员id接口** | 目录存在 | — | — | 删除对账用 |
| 同步人员 | `/api/hrm/restful/syncEmployee` | POST | `access_token`、`username`(必选姓名)、`email`、`superior`(上级)、`mobile`、`other_superior`([String])、`alias`、`telephone` … | ⚠️ **反向写入接口，本次不用** |

**人员返回示例（实读 JSON 片段，字段名大小写不统一，需按实际响应做兼容）**：

```json
{
  "message": { "errmsg": "success", "errcode": "0" },
  "data": [{
    "userid": 5813994367639729021,
    "name": "峨嵋",
    "jobNum": "00",
    "department": [5810520369005873467],
    "status": "invited",
    "updateTime": 1589853861000,
    "position": "人事专员5",
    "superior": null,
    "hireDate": 1539943676000,
    "sex": null, "birthday": null, "id_NO": null,
    "education": null, "nation": null, "marital_Status": null
  }]
}
```

要点：`userid` 是雪花 ID（天然外部主键）；`department` 是**数组**；`updateTime` 是**毫秒时间戳**（可做增量水位）；`status` 值为 `invited` 等字符串（需值映射）；`mobile`/`email`/`telephone` 等字段在 `containUserInfo=true` 时返回。

### 2.4 通用约定（实读）

- **人员信息动态转换**：第三方未同步人员时，可在请求参数加 `userType` 把外部标识动态转换为 OA 人员 ID，取值 `JOB_NUM`(工号) / `EMAIL` / `MOBILE`(手机号) / `idNos`(身份证) / `loginID`(登录名)；另有「部门信息转换」。**这从侧面印证「先做人员同步」是官方推荐路径**。
- **接口数据加解密**：支持 AES 对称 / RSA 非对称，创建应用时绑定，**仅「通用型应用套件」支持**，文件上传类接口不支持。若客户启用，本机客户端需实现加解密。
- **组织有停用/删除状态**（`containDisableOrg`、`status`、`isDelete`），删除对账必须考虑。
- 目录另有「标准规范」「开发者认证」「创建应用」「认证参数的多种传递方式」「接口发布使用说明」「接口数据加解密功能」等说明页，联调前应补读。

---

## 3. 项目侧现状（只读调研结论）

### 3.1 组织与人员数据模型

| 表 | 关键结构 | 对同步的约束 |
|---|---|---|
| `organization_department` | `id`、`created_by`、`name`、`status`(ACTIVE/INACTIVE)、时间戳；**无 parent_id / path / level**，**name 无唯一约束**，无软删除 | 一级平面；**不能按名称做匹配**；停用靠 status |
| `organization_employee` | `id`、`created_by`、`department_id`(单值，**无外键**)、`name`、`phone`、`job_title`、`status`、`email`、`employee_no`、`data_source`(默认 `MANUAL`)、`learner_type`、`gender`、`remark`；**`phone` 全局唯一** + `(created_by, phone)` 复合唯一 | 一人一部门；手机号冲突不可自动合并；`name + phone` 是学员登录凭证匹配键，**改号/改名会让既有学员凭证失配** |
| `organization_external_identity` | `enterprise_id`、`source_system`、`entity_type`、`external_id`、`local_id`、`external_updated_at`、`last_synced_at`；唯一键 `(enterprise_id, source_system, entity_type, external_id)` 与 `(…, local_id)` | **V37 预留、零业务接入**；正是本次应复用的匹配键与水位存储 |
| `app_user` | 企业管理员表，`phone`/`name` 唯一；**无 enterprise_id 列** | 多租户是逻辑值：`enterprise_id = app_user.id`，靠各表 `created_by` 隔离 |

其余事实：

- 员工**不注册、无密码**，学员用「姓名 + 手机号」匹配在用员工后签发 EMPLOYEE 令牌（`LearnerIdentityService.confirm()`）。
- `OrganizationController` 只有 8 个接口（部门/员工的查、增、改、Excel 导入），**无删除接口、无任何同步接口**；Excel 导入是「逐行 INSERT、整批回滚」，**不 upsert、不写 `data_source`**。
- 全库**无物理删除、无软删除列**；停用统一 `status='INACTIVE'`。
- 迁移文件共 63 个（60 SQL + 3 Java），**下一个版本号是 V62**；`SeedMigrationConfiguration` 只允许 27.1/27.2 乱序补执行，插入低版本会阻止启动。

### 3.2 基础设施与设计规范

| 能力 | 现状 | 复用方式 |
|---|---|---|
| 定时任务 | `@EnableScheduling` 已开启；4 个 `@Scheduled` 全是 `fixedDelay`，**默认共享单线程调度器**；无 Quartz / ShedLock；无 `CommandLineRunner`/`ApplicationReadyEvent` 先例 | 用 `@Scheduled(cron=…, zone="Asia/Shanghai")`，并仿 `MaterialPreviewWorker` 建独立单线程池，避免阻塞其他任务 |
| 多实例互斥 | **MySQL `GET_LOCK/RELEASE_LOCK`** 命名锁（`MaterialPreviewRepository.xml`）+ `training_allocation_lock` 占位行锁 | 同步用 `GET_LOCK('org-sync:<enterpriseId>', 0)`，拿不到就跳过本轮 |
| HTTP 客户端 | **无任何通用 HTTP 客户端 Bean/先例**；有 Jackson `ObjectMapper`、hutool `JSONUtil`；外部适配集中在 `integration/`（阿里云 SDK 模式：延迟单例、10s/60s 超时、重试 2 次、凭证日志脱敏、异常转 `BusinessException`） | 新建 `EteamsOpenApiClient`，沿用该模式；不新增依赖 |
| 配置 | 四件套：`@ConfigurationProperties` record + `application.yml` 的 `${ENV:default}` + `.env.example` + `docker-compose.yml` 逐项透传；开关用 `@ConditionalOnProperty`；密钥只放环境变量 | 新增 `eteams.*` 一组，密钥留空、日志脱敏 |
| 分层规范 | `docs/development-standards.md`：controller 只接参、service 管业务与事务、repository 只做数据访问；**运行时 SQL 只能写 `resources/mapper/*.xml`，禁止 JdbcTemplate / 注解 SQL**；统一 `ApiResponse` + `BusinessException`/`ErrorCode` + `GlobalExceptionHandler`；**长耗时外部调用不得持有 DB 事务** | 严格遵守；`MapperContractTest` 会自动校验 XML 与 Repository 方法一一对应 |
| 鉴权 | 管理端接口挂 `/management/**`，由 `ManagementAccess` 拦截器鉴权，`ManagementAccess.userId()` 取当前企业 id | **定时任务/初始化绝对不能调用 `userId()`**（依赖 `RequestContextHolder`，无请求上下文会抛 UNAUTHORIZED），必须显式按企业遍历并逐层传 `ownerId` |
| 测试 | JUnit5 + Mockito 纯单测为主，Maven 3.9+ / Java 17 | 新增 Service 单测 + Repository XML；集成测试走独立 MySQL 门禁 |

### 3.3 ⚠️ V61 清库（上线前必须处理）

`V61__reset_business_data_and_admin.java` 无条件 `DELETE` 43 张业务表（含上述三张组织表），重建 `id=1` 默认管理员 `13800000000 / 12345678`。`deploy/database/README.md:46` 明确「所有尚未执行 V61 的数据库都会执行，包括测试库和生产库」。当前分支**没有** `V61_DATA_MODE=preserve` 开关（另一分支 `codex/ai-assistants` 有）。

**若不同步处理，任何一次未执行过 V61 的库在启动时都会把同步成果和映射关系清空。** 处理选项见第 12 项待拍板。

---

## 4. 关键差异与决策点

| # | 差异 | 影响 | 可选方案 | 推荐 |
|---|---|---|---|---|
| D1 | OA 分部+部门两级/多级 vs 本项目一级部门 | 层级信息丢失；同名部门无法区分 | **A 拍平**：只取 `department`（或按配置把 `subcompany` 也拍平），用 `fullname` 或「分部/部门」路径拼接作为 `name`；原始 id 与层级存映射表/扩展字段<br>**B 建树**：V62 给 `organization_department` 加 `parent_id`、`org_type`、`external_code`、`path`，前端与业务范围逻辑需评估改造<br>**C 只同步人员**：按人员所属自动建部门（复用 Excel 导入 `computeIfAbsent` 逻辑） | **A**（改动最小、可逆）；若业务需要按层级统计再升级到 B |
| D2 | OA `department` 是数组（一人多部门）vs 本项目单 `department_id` | 多部门人员只能保留一个 | 取 `department[0]` 作主部门，其余写入 `remark` 或扩展关联表；或改多对多（改动大） | 取 `[0]`，其余记入同步报告与 `remark` |
| D3 | OA `status` 为 `invited` 等字符串 | 无法直接映射 | 建立值映射表；未知值默认 `INACTIVE` + 告警 | 配置化映射 + 告警 |
| D4 | 手机号全局唯一，且 `name+phone` 为学员凭证 | 同步覆盖手机号会冲掉手工数据 / 使学员凭证失配 | ① 同步只更新非身份字段，手机号变化**跳过并告警**；② 允许覆盖但记录变更审计；③ 人工确认后覆盖 | **①**（最安全） |
| D5 | 部门 `name` 无唯一约束；Excel 导入按名字 `computeIfAbsent` | 按名匹配会误合并 | **统一用 `organization_external_identity.external_id` 做匹配**，禁止按名称匹配 | 强制 |
| D6 | 本项目逻辑多租户，`enterprise_id = app_user.id` | 同步落到哪个企业？映射表 `enterprise_id` 必填 | 单企业：配置项写死 `1`；多企业：配置 `corpid → enterpriseId` 映射表 | 先按单企业（`1`），预留映射配置 |
| D7 | `queryEmployee` 可见参数中**未见更新时间过滤** | 增量实现方式 | ① 全量分页 + 本地比对 `updateTime`（稳妥）；② 用老接口 `findUpdateUser(beginDate,endDate)`（文档不推荐但语义匹配）；③ 联调确认高级搜索是否隐藏了增量参数 | **① 为主，② 作为可选优化** |

---

## 5. 总体设计

### 5.1 分层与代码落点（严格按项目规范）

```
backend/src/main/java/com/aiquestion/
├── config/          EteamsProperties.java            @ConfigurationProperties(prefix="eteams")
├── integration/     EteamsOpenApiClient.java          token 获取/刷新、queryOrg/queryEmployee 分页、Jackson 解析、
│                                                      超时/重试、凭证脱敏、异常→BusinessException
│                    EteamsModels.java                 外部 DTO（record，字段兼容大小写）
├── service/         OrganizationSyncService.java     编排、字段映射、upsert、冲突处理、事务边界
│                    OrganizationSyncScheduler.java   @Scheduled + 独立线程池 + GET_LOCK 互斥
│                    OrganizationSyncReport.java      同步报告/冲突明细
├── repository/      ExternalIdentityRepository.java  + mapper/ExternalIdentityRepository.xml
│                    OrganizationSyncStateRepository.java + mapper/OrganizationSyncStateRepository.xml
│                    （扩展）OrganizationRepository.java 增加 upsert/批量方法 + 同名 XML statement
├── controller/      OrganizationSyncController.java  /management/org-sync/**（手动触发、dry-run 预览、报告查询）
└── db/migration/    V62__org_sync.sql                 见第 9 节
```

- 所有 Repository 方法必须在 `resources/mapper/*.xml` 有同名 statement（`MapperContractTest` 强制）。
- Controller 返回 `ApiResponse<T>`，不写 try/catch，异常抛 `BusinessException`（新增错误码登记到 `ErrorCode`）。
- 定时/初始化路径**显式传 `enterpriseId`**，禁止调用 `ManagementAccess.userId()`。

### 5.2 匹配键与幂等（复用 V37 预留）

| 项 | 取值 |
|---|---|
| `source_system` | `ETEAMS`（可配置，建议常量） |
| `entity_type` | `SUBCOMPANY` / `DEPARTMENT` / `EMPLOYEE` |
| `external_id` | OA 的 `userid` / 组织 `id`，`Long → String` |
| `local_id` | 本项目 `organization_department.id` / `organization_employee.id` |
| `external_updated_at` | OA `updateTime`（毫秒时间戳 → `DATETIME(3)`） |
| `last_synced_at` | 本轮同步时间（`BusinessTime.now()`，Asia/Shanghai） |

- 唯一键保证「一个外部实体只对应一条本地记录」，重复同步是 **upsert**，天然幂等。
- `organization_employee.data_source` 写入 `ETEAMS`（区分手工创建），`employee_no` 写 `jobNum`。
- 落库用 `INSERT … ON DUPLICATE KEY UPDATE` / 条件 UPDATE（项目已有先例），**不要整批大事务**。

### 5.3 字段映射表

| OA 字段 | 本项目字段 | 规则 |
|---|---|---|
| 组织 `id` | `external_identity.external_id` | `entity_type=SUBCOMPANY/DEPARTMENT` |
| 组织 `fullname` / `name` / `code` | `organization_department.name` | 拍平策略下用 `fullname` 或「分部/部门」拼接保证可读与区分；`code` 入扩展字段或 `remark` |
| 组织 `parent` / 上级 | 无（A 方案） | 丢弃但记入同步报告；B 方案映射 `parent_id` |
| `typeList` | 扩展 `org_type`（B 方案） | `subcompany` / `department` |
| 人员 `userid` | `external_identity.external_id` | `entity_type=EMPLOYEE`，**主键匹配键** |
| `name` | `organization_employee.name` | ⚠️ 变更影响学员凭证，按 D4 处理 |
| `jobNum` | `employee_no` | 仅展示，无唯一约束 |
| `mobile` / `telephone` | `phone` | ⚠️ 全局唯一；冲突跳过 + 告警；空值不写入（本项目 phone 必填） |
| `email` | `email` | 空值跳过 |
| `position` | `job_title` | |
| `department[0]` | `department_id` | 先按外部部门 id 查到 `local_id`；找不到则挂「待同步部门」或跳过 |
| `status` | `status` | 值映射（如 `invited` → 需确认是否 ACTIVE）；未知值 → `INACTIVE` + 告警 |
| `updateTime` | `external_identity.external_updated_at` | 增量水位 |
| `sex` | `gender` | 映射到 `UNKNOWN/MALE/FEMALE` |
| `superior` 等 | `remark` 或丢弃 | 视需要 |
| — | `data_source` | 固定 `ETEAMS` |
| — | `learner_type` | 保持默认 `EXTERNAL`，或按配置 |
| — | `created_by` | `enterpriseId`（D6） |

### 5.4 同步主流程（两种场景共用同一编排）

```
[1] 获取 access_token：缓存优先；失效则刷新；刷新失败沿用未过期缓存
[2] 拉组织：queryOrg(typeList=[subcompany,department], containDisableOrg=true,
            current=1..N, pageSize≤1000) → 全量外部组织快照
[3] upsert 部门：按 (enterprise_id, ETEAMS, {SUBCOMPANY|DEPARTMENT}, external_id)
            → 有则更新名称/状态，无则插入；写 external_updated_at / last_synced_at
[4] 拉人员：queryEmployee(containUserInfo=true, current=1..N, pageSize≤1000)
            → 全量外部人员快照（或按 D7 走增量）
[5] 逐条 upsert 人员：
      按 external_id 找映射 →
        存在：比较 updateTime，未变化跳过；变化则更新（phone/name 按 D4 谨慎处理）
        不存在：校验 phone 非空且不与现有记录冲突 → 插入 + 写映射
        冲突：跳过、计入冲突报告、告警，绝不自动合并
[6] 删除对账：查「查询所有彻底删除人员id接口」+ 组织停用/删除标记
            → 本地置 status='INACTIVE'（**不物理删除**），并保留映射
[7] 提交同步状态与报告：成功/更新/跳过/冲突/失败条数、耗时、水位
[8] 全程日志带 traceId，凭证脱敏，不打印 app_secret / access_token 明文
```

**事务边界**：步骤 2/4 的 HTTP 拉取**完全不持事务**；步骤 3/5 按每批 200 条开小事务，单条失败隔离并记录，不整批回滚（与现有 Excel 导入「一行失败整批回滚」不同，同步必须容错）。

---

## 6. 场景一：初始化一次性同步

**目标**：首次部署 / 数据初始化时，把 OA 组织与人员全量灌入本项目。

| 形态 | 做法 | 评价 |
|---|---|---|
| **A（推荐）** | 管理端新增「初始化同步」入口：`POST /management/org-sync/init`，先 `dryRun=true` 返回预览报告（将新增/更新/冲突各多少），管理员确认后 `dryRun=false` 执行 | 可控、可观察、可重跑；不阻塞启动；便于在 V61 清库后按业务时机执行 |
| B | `ApplicationReadyEvent` / `CommandLineRunner` 启动时自动跑一次 | ❌ 不推荐：外部系统不可用会拖慢甚至阻断启动；多实例重复执行；与 V61 清库时机冲突；项目无此先例 |
| C | 运维离线脚本导出 OA 数据 → 生成 SQL/Excel → 用现有导入 | 简单但不可重复、无映射关系，后续定期同步仍要另做 |

推荐 A 的具体约束：

- 接口挂 `/management/**`，走 `ManagementAccess.userId()` 鉴权（这是**有请求上下文**的合法场景）。
- 支持 `dryRun`、**幂等重跑**（按 external_id upsert，重跑不产生重复）。
- 执行前检查：是否已存在同步映射数据 → 若存在，提示「已初始化，是否覆盖」而非静默重建。
- 长任务异步化：接口立即返回任务 id，后台执行，管理端轮询进度（避免 HTTP 超时）。
- 与 V61 的顺序：**先完成 V61 处置并确认不再清库 → 再执行初始化同步**；否则白做。

---

## 7. 场景二：定期同步成员

### 7.1 调度、互斥与事务

```java
// 示意，非最终代码
@Scheduled(cron = "${eteams.sync.cron:0 0 2 * * *}", zone = "Asia/Shanghai")
public void scheduledSync() {
    if (!properties.enabled()) return;
    if (!lockRepository.tryLock("org-sync:" + enterpriseId)) return; // MySQL GET_LOCK
    try {
        executor.submit(() -> service.sync(enterpriseId, SyncMode.INCREMENTAL));
    } finally {
        lockRepository.releaseLock(...);
    }
}
```

- **独立线程池**：项目默认调度器是共享单线程，必须仿 `MaterialPreviewWorker` 用独立单线程池 + `@ConditionalOnProperty` 开关。
- **多实例互斥**：复用 `GET_LOCK/RELEASE_LOCK`（连接断开自动释放），拿不到锁直接跳过本轮。
- **开关**：`eteams.sync.enabled` 默认 `false`，上线后再开；避免配置未就绪时空跑报错。

### 7.2 全量 / 增量策略

| 策略 | 做法 | 适用 |
|---|---|---|
| **P1（推荐，默认）** | 每轮**全量分页**拉 `queryOrg` + `queryEmployee`，本地按 `external_updated_at` / `updateTime` 比对，只更新变化项 | 最稳妥，不依赖接口增量能力；组织/人员量不大时成本可接受；天然补齐遗漏 |
| P2 | 用 `按更新时间查询人员信息` / `按更新时间查询部门信息` 传 `beginDate~endDate` 做增量 | 数据量大时优化；但两接口被文档标注为老接口/不推荐，需联调验证 |
| P3 | 高级搜索隐藏的增量参数（如 `lastUpdateTime`） | 需联调确认，见附录 B |

**水位**：`organization_sync_state.last_success_at` 记录上次成功时间；P1 下水位仅用于报告与监控，不用于裁剪拉取范围（避免边界漏数据）；P2 下用「上次成功时间 − 5 分钟重叠窗口」防漏。

### 7.3 删除 / 停用对账

- 人员：调用「查询所有彻底删除人员id接口」+ 比对本轮全量快照中消失的 `external_id` → 本地 `status='INACTIVE'`，**保留映射与学习记录**（项目无物理删除）。
- 组织：`containDisableOrg=true` / `isDelete=all` 拉到停用/删除组织 → 同样置 `INACTIVE`。
- ⚠️ 不做「本轮没出现就删除」的推断，除非确认拿到的是**全量**快照；否则分页失败会误停用。建议单独开关 `eteams.sync.deactivateMissing`（默认 `false`）。

### 7.4 失败与重试

| 场景 | 处理 |
|---|---|
| token 失效 | 自动刷新 1 次重试；仍失败则本轮终止，保留上次水位 |
| 网络超时 / 5xx | 按项目 OSS 客户端约定：连接 10s / 读 60s，重试上限 2 次，指数退避 |
| 单条数据冲突（手机号重复、状态未知） | 跳过 + 记入冲突报告 + 告警，**不中断整轮** |
| 整轮失败 | 记录 `sync_state.status=FAILED` 与错误摘要，下一轮从上次成功水位继续；不自动清空本地数据 |
| 分页中途失败 | 已成功落库的批次保留（幂等），下一轮重跑补齐 |

---

## 8. 配置清单（四件套）

| 配置项（`eteams.*`） | 环境变量 | 默认值 | 说明 |
|---|---|---|---|
| `base-url` | `ETEAMS_BASE_URL` | 空 | 实际 Open API 基址（**替换文档示例 `192.168.9.160:10600`**） |
| `app-key` | `ETEAMS_APP_KEY` | 空 | 应用审核通过后获得，**密钥** |
| `app-secret` | `ETEAMS_APP_SECRET` | 空 | **密钥**，仅环境变量 |
| `corp-id` | `ETEAMS_CORP_ID` | 空 | 获取 code 用 |
| `code` / `refresh-token` | `ETEAMS_CODE` / `ETEAMS_REFRESH_TOKEN` | 空 | 自动化授权方案确认后定（见附录 B） |
| `enterprise-id` | `ETEAMS_ENTERPRISE_ID` | `1` | 同步落到哪个企业；多企业时改为映射配置 |
| `source-system` | `ETEAMS_SOURCE_SYSTEM` | `ETEAMS` | 映射表来源标识 |
| `sync.enabled` | `ETEAMS_SYNC_ENABLED` | `false` | 总开关 |
| `sync.cron` | `ETEAMS_SYNC_CRON` | `0 0 2 * * *` | 每天 02:00（Asia/Shanghai） |
| `sync.page-size` | `ETEAMS_SYNC_PAGE_SIZE` | `500` | ≤1000 |
| `sync.batch-size` | `ETEAMS_SYNC_BATCH_SIZE` | `200` | 单事务条数 |
| `sync.org-scope` | `ETEAMS_SYNC_ORG_SCOPE` | `department` | `department` / `subcompany+department`（配合 D1） |
| `sync.deactivate-missing` | `ETEAMS_SYNC_DEACTIVATE_MISSING` | `false` | 是否停用本轮未出现的记录 |
| `connect-timeout-ms` / `read-timeout-ms` | `ETEAMS_*_TIMEOUT_MS` | `10000` / `60000` | 对齐 OSS 客户端约定 |
| `max-retries` | `ETEAMS_MAX_RETRIES` | `2` | |

落地方式：`EteamsProperties` record（`@ConfigurationProperties`）+ `application.yml` 加 `eteams:` 分组用 `${ENV:default}` + `.env.example` 加大写变量与中文注释（密钥留空）+ `docker-compose.yml` 逐项 `${VAR:-}` 透传。日志统一脱敏，不打印 `app_secret` / `access_token`。

---

## 9. 数据库改造（V62，仅新增、不改已执行脚本）

> 当前最高版本 V61，**必须用 V62**；`SeedMigrationConfiguration` 会阻止插入低版本。

**V62__org_sync.sql（建议内容，按 D1 选择分支）**

1. **同步状态表** `organization_sync_state`
   - `id`, `enterprise_id`, `source_system`, `sync_type`(ORG/EMPLOYEE/FULL), `last_success_at`, `last_watermark`, `status`(RUNNING/SUCCESS/FAILED), `total_count`, `inserted_count`, `updated_count`, `skipped_count`, `conflict_count`, `error_message`, `created_at`, `updated_at`
   - 唯一键 `(enterprise_id, source_system, sync_type)`
2. **冲突明细表** `organization_sync_conflict`（可选但强烈建议）
   - `id`, `run_id`, `entity_type`, `external_id`, `reason`(PHONE_CONFLICT / UNKNOWN_STATUS / MULTI_DEPARTMENT / MISSING_PHONE …), `payload`, `created_at`
3. **部门扩展字段（仅当 D1 选 B 建树）**：`ALTER TABLE organization_department ADD COLUMN parent_id BIGINT NULL, org_type VARCHAR(20) NULL, external_code VARCHAR(100) NULL, path VARCHAR(500) NULL`，并加索引。
4. **映射表补充**（若需要）：为 `organization_external_identity` 增加 `external_parent_id`、`external_name` 等冗余字段，便于排查；或保持原表不动，用 `external_id` 关联。
5. **索引**：`organization_employee.data_source`、`organization_external_identity.last_synced_at` 按查询需要加索引（遵循「高频查询字段建索引」）。

⚠️ **V61 清库清单包含 `organization_external_identity`**：即使加了 V62，只要 V61 在某个库首次执行，映射表仍会被清空。V61 处置是前置条件，不是可选项。

---

## 10. 代码落点与测试要点

**必须遵守**（来自 `docs/development-standards.md` 与 `MapperContractTest`）：

- 运行时 SQL 只写 `resources/mapper/*.xml`；Repository 每个抽象方法必须有同名 statement；禁止 `JdbcTemplate` / 注解 SQL。
- Service 构造器注入、`@Transactional` 标在 Service；**HTTP 拉取阶段不持事务**。
- 统一 `ApiResponse<T>` / `BusinessException` + `ErrorCode`；Controller 不 try/catch。
- 定时任务/初始化路径显式传 `enterpriseId`，禁用 `ManagementAccess.userId()`。
- 密钥只放环境变量，日志脱敏。

**测试**：

| 层 | 用例 |
|---|---|
| `EteamsOpenApiClient` | token 缓存/刷新、分页拼接、超时重试、错误码 `errcode != 0`、字段大小写兼容、脱敏 |
| `OrganizationSyncService` | 新增/更新/跳过、幂等重跑、手机号冲突跳过、多部门取主部门、状态未知、部门未同步时的处理、批次部分失败 |
| `OrganizationSyncScheduler` | 开关关闭不执行、拿不到锁跳过、cron 时区 |
| Repository | 补 XML 后由 `MapperContractTest` 自动校验；真实 SQL 用独立 MySQL 门禁测试 |
| 管理端接口 | `dryRun` 不落库、非管理员 403、返回 `ApiResponse` |

---

## 11. 风险清单（按优先级）

| 级别 | 风险 | 处置 |
|---|---|---|
| **P0** | **V61 无条件清库**：同步数据 + 外部映射被清空，重跑会重复插入 | 上线前必须二选一：合入另一分支的 `V61_DATA_MODE=preserve` 开关 / 移除 V61 / 明确接受并制定备份与重跑策略；且先备份、停旧实例与后台任务 |
| **P0** | **方向用反**：误调 `syncDepartment/syncEmployee` 会把数据写进 OA | 代码与配置层禁用写入接口；联调前书面确认方向 |
| **P0** | **后台无法自动获取 OAuth2 `code`** | 联调第一优先；若只能人工授权，则改为「预置长期 token + 到期前告警人工续期」，定期同步需有降级方案 |
| **P1** | 手机号全局唯一 + 学员凭证依赖 `name+phone` | 同步不覆盖身份字段；冲突跳过告警；变更前评估对既有学员的影响 |
| **P1** | 组织层级 / 一人多部门降级 | 按 D1/D2 明确取舍并写入同步报告，避免「静默丢数据」 |
| **P1** | 默认调度器单线程 + 无分布式锁 | 独立线程池 + `GET_LOCK`；否则长同步会阻塞考试状态等任务、多实例重复执行 |
| **P1** | 外部系统不可用 / 限流 | 开关默认关闭、超时重试、保留上次水位、失败不清本地数据；`pageSize ≤ 1000` |
| **P2** | 部门 `name` 无唯一约束、Excel 导入按名建部门 | 强制 external_id 匹配；同步创建的部门与手工部门并存时需在 UI 区分来源（`data_source`） |
| **P2** | 加解密（AES/RSA） | 若客户应用启用，客户端需实现；仅通用型应用套件支持，需提前确认 |
| **P2** | 示例地址/凭据 | `192.168.9.160:10600` 为文档示例；`app_key/app_secret/corpid` 待提供且需脱敏（`docs/security-secrets.md`） |
| **P2** | 日志与审计 | 同步报告留存、冲突可追溯；不打印密钥 |

---

## 12. 待拍板项汇总（请逐项确认后我再进入实现）

| # | 决策点 | 选项 | 推荐 |
|---|---|---|---|
| 1 | 同步方向 | OA → 本项目拉取（query*） / 本项目 → OA 推送（sync*） | **拉取** |
| 2 | 「初始化」语义 | 首次上线执行一次（手动触发） / 每次应用启动执行 / 离线导入 | **首次上线 + 管理端手动触发** |
| 3 | 组织层级 D1 | A 拍平 / B 建树 / C 只同步人员 | **A**，需要层级统计再升 B |
| 4 | 一人多部门 D2 | 取主部门 / 多对多改造 | **取 `[0]` + 其余入报告** |
| 5 | 手机号/姓名变更 D4 | 跳过并告警 / 允许覆盖 / 人工确认 | **跳过并告警** |
| 6 | 企业范围 D6 | 单企业(1) / corpid→enterpriseId 映射 | **先单企业，预留配置** |
| 7 | 增量策略 D7 | 全量分页比对 / 老接口按时间 / 隐藏参数 | **全量分页比对** |
| 8 | 定期同步频率 | 每日 02:00 / 每小时 / 其他 | **每日 02:00** |
| 9 | 删除策略 | 置 INACTIVE / 物理删除 / 不处理 | **置 INACTIVE，保留映射** |
| 10 | V61 处置 | 合开关 / 移除 / 接受清库+备份 | **合入 preserve 开关** |
| 11 | 自动化授权 | 应用级凭证 / refresh token / 人工续期 | **待联调确认（阻塞项）** |
| 12 | 文档产出位置 | 本地 `docs/`（不提交）/ 提交进 Git / 资料库 | 当前已生成在 `docs/`，**未提交**，请确认是否提交 |

---

## 13. 分阶段实施建议

| 阶段 | 内容 | 产出 |
|---|---|---|
| **0 前置** | 确认第 12 节全部选项；取得联调环境地址、`app_key/app_secret/corpid` 与授权方式；**处置 V61**；补读「标准规范 / 开发者认证 / 创建应用 / 认证参数的多种传递方式」 | 联调清单、V61 处置结论 |
| **1 只读联调** | 实现 `EteamsOpenApiClient` + `dryRun`：只拉取、解析、输出报告，**不落库** | 接口连通性报告、字段样例集、分页与总量数据 |
| **2 初始化同步** | V62 迁移、映射表接入、部门/人员 upsert、管理端初始化入口与预览 | 可重跑的一次性全量同步 |
| **3 定期同步** | Scheduler + 独立线程池 + `GET_LOCK`、增量/删除对账、冲突报告、失败重试 | 无人值守定时同步 |
| **4 可观测** | 同步状态表/报告查询接口、告警、前端「同步管理」页（可选） | 运维可查、可追溯 |

---

## 附录 A：实读接口速查表

| 用途 | 接口 | URL（示例基址 `/papi/openapi`） | 方式 | 方向 |
|---|---|---|---|---|
| 取 code | 获取code信息 | `/oauth2/authorize` | GET/POST | 认证 |
| 取 token | 获取accessToken信息 | `/oauth2/access_token` | POST(form) | 认证 |
| 刷新 token | 刷新accessToken信息 | 待读 | — | 认证 |
| **拉组织** | 组织查询（含分部、部门）-高级搜索 | `/api/hrm/restful/queryOrg` | POST | **OA → 本项目 ✅** |
| 拉组织（老） | 查询部门列表 | `/department/v2/list` | GET | OA → 本项目，不推荐 |
| 组织增量 | 按更新时间查询部门信息 | 待读 | — | OA → 本项目 |
| **拉人员** | 人员查询-高级搜索 | `/api/hrm/restful/queryEmployee` | POST | **OA → 本项目 ✅** |
| 人员增量（老） | 按更新时间查询人员信息 | `/user/v3/findUpdateUser` | GET | OA → 本项目，不推荐 |
| 删除对账 | 查询所有彻底删除人员id接口 | 待读 | — | OA → 本项目 |
| 写部门 | 同步部门 | `/api/hrm/restful/syncDepartment` | POST(JSON) | ⚠️ 本项目 → OA，本次不用 |
| 写人员 | 同步人员 | `/api/hrm/restful/syncEmployee` | POST | ⚠️ 本项目 → OA，本次不用 |

## 附录 B：联调必须确认的问题清单

1. **后台无人值守如何取得 `code` / `access_token`**？是否有应用级凭证或长期 token？refresh token 有效期与刷新方式？（阻塞项）
2. `access_token` 在各接口的传递位置：query / body / header？`queryOrg` 标注 params，其余是否一致？
3. `queryEmployee` / `queryOrg` 的**完整参数表**（`pageSize` 上限、是否支持按更新时间过滤、是否支持 `status`/`isDelete` 过滤）与**完整响应字段**（尤其 `mobile`、`email`、`telephone`、`loginid`、部门 id、组织 `parent`/`code`/`fullname`）。
4. `status` 的全部取值与业务含义（示例为 `invited`），如何映射在职/离职/停用？
5. 组织 `parent` 字段结构与层级深度；`subcompany` 与 `department` 是否都可能有上级？
6. 「查询所有彻底删除人员id接口」的请求方式与返回格式；删除数据保留多久？
7. `typeList`、`departmentIds`、`subcompanyIds` 的确切语义（文档把 `departmentIds` 说明写成「岗位id」，疑似笔误）。
8. 是否启用接口加解密（AES/RSA）？应用类型是否为「通用型应用套件」？
9. 接口限流、单次 `pageSize` 上限（组织页标注最大 1000）、建议同步时段与频率。
10. 实际环境基址、应用 `app_key/app_secret/corpid`，以及 `corpid` 与本项目 `enterpriseId` 的对应关系。
11. 组织/人员总量级（决定全量分页策略是否可接受）。
12. 时间字段时区（`updateTime` 毫秒时间戳、`BusinessTime` 为 Asia/Shanghai）。
