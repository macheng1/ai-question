# 企业数据维护

页面：`/profile/maintenance`，不在菜单展示。现有企业管理员登录后可访问；后端校验管理员身份，范围固定为登录账号所属企业。知道地址不等于获得权限。

## 操作

1. 选择指定培训、指定学员、部门当前学员或整个企业业务数据。
2. 预览名单和关联记录数，预览有效期为 10 分钟。
3. 备份后，在暂停学习、考试、人员同步的维护时段核对范围，输入“确认清理”执行。
4. 请求超时后刷新最近操作核对结果；同一操作编号执行成功后重复提交只返回原结果。

保留管理员账号与密码、审计与维护记录、平台公共数据、其他企业数据及物理文件。清空企业业务不是全库初始化；全局历史表与物理文件不在此接口范围。共享考试不会随单个培训删除；整体清理遇到公共或跨企业引用会拒绝。单表超过 50000 条时拒绝，需缩小范围。预览后人员、关联记录变化需要重新预览。

## 接口

统一前缀 `/api/management/maintenance`：

- `GET /options` 当前企业可选范围。
- `POST /preview` 创建预览，kind 为 TRAININGS / EMPLOYEES / DEPARTMENT / ENTERPRISE。
- `POST /operations/{id}/execute` 请求体 `{"confirmation":"确认清理"}`。
- `GET /operations` 最近 20 条预览与成功记录。未完成状态不代表尝试过删除；失败事务回滚，不记录失败详情。

## 部署

需要同时部署前后端。本次 V62 只新增维护操作记录表。

**部署前检查 Flyway 历史：仓库已有 V61__reset_business_data_and_admin 是清空业务与账号的旧迁移。本次未修改它；若目标数据库尚未执行 V61，不能直接启动升级，应先制定保留现有数据的迁移方案。**

## 验证

- 隔离 MySQL：管理员鉴权、租户隔离、预览不删除、关联删除、密码保留、重复执行、转部门导致旧预览失效、共享考试与混合试卷绑定保留、过期与错误确认、跨企业引用拒绝、外键失败整体回滚。
- 前端：类型检查、定向 ESLint、现有测试、生产构建。
- 浏览器模拟 API：确认门槛、切换范围清除旧预览、成功结果、手机布局和浏览器异常检查。尚未与线上数据库联调。

集成测试仅在设置 MAINTENANCE_TEST_PASSWORD 时启用，连接本机 13316 端口的独立 aiquestion_mybatis_test 数据库。数据库迁移会执行，必须使用一次性测试库。

## 参数化清理

参数是受校验的业务选择，不接受 SQL、表名或任意字段表达式。未知参数会拒绝，不会静默忽略。

| 参数 | 含义 |
| --- | --- |
| kind | TRAININGS 指定培训；EMPLOYEES 指定学员；DEPARTMENT 部门当前学员；ENTERPRISE 本企业业务 |
| trainingIds | TRAININGS 可指定；不填时必须提供有效 filters，最多 100 个正整数，重复编号归一化 |
| employeeIds | EMPLOYEES 可指定；不填时必须提供有效 filters，最多 100 个正整数，必须全部属于当前企业 |
| departmentId | DEPARTMENT 必填；EMPLOYEES 可选，填写时必须所有所选人员均属于此部门，否则整单拒绝 |
| employeeMode | EMPLOYEES / DEPARTMENT 支持 RECORDS_ONLY 或 WITH_EMPLOYEES |

RECORDS_ONLY 清理学习会话、学习进度、答卷和反馈等记录，保留人员、培训和考试名单、试卷分配及同步映射。WITH_EMPLOYEES 同时删除人员与其关联记录。页面默认仅清记录；指定学员接口省略模式时默认仅清记录；旧部门接口省略模式时仍保持原来的连人员清理行为。

示例：只重置 3、4、11 三位学员的学习考试记录，同时校验属于部门 3：

```json
{
  "kind": "EMPLOYEES",
  "employeeIds": [3, 4, 11],
  "departmentId": 3,
  "employeeMode": "RECORDS_ONLY"
}
```

示例：删除指定培训及关联记录：

```json
{"kind":"TRAININGS","trainingIds":[4,5]}
```

以上示例只创建预览；需要使用返回的操作编号执行确认接口。ID 是示例，并非线上固定目标。

扩展新类型时，在 Selection 中定义合法参数，snapshot 中解析企业内目标，在固定表范围/Mapper 中定义关联关系；所有类型复用快照复核、事务、幂等与历史机制。任何新筛选参数须加入持久化 Selection 与快照摘要，防止预览与执行范围不一致。组合筛选由 MaintenanceFilters 统一校验和匹配。

## 组合筛选 filters

所有条件取交集：ID 也参与交集。显式提供的 ID 先校验存在与企业归属，不会用筛选条件掩盖无效 ID。指定人员 ID 和部门时先校验全部归属；仅使用条件筛人时，部门参与交集。

- 培训：trainingName（名称包含）、trainingStatus（NOT_STARTED / ONGOING / ENDED / UNSET）、category（UNCATEGORIZED / ONBOARDING / SAFETY / POLICY）、requirementType（REQUIRED / ELECTIVE）。
- 人员：employeeName（姓名包含）、phone（完整匹配）、employeeNo（完整匹配）、employeeStatus（ACTIVE / INACTIVE）、learnerType（INTERNAL / EXTERNAL）。
- 两者均支持：createdFrom、createdTo，格式 YYYY-MM-DD，指目标培训/学员的创建日期，按服务器日期包含结束当天；并非学习记录的发生日期。
- 不支持将人员条件用于培训，反之亦然；ENTERPRISE 不接受有效筛选条件。未知字段、非法枚举、无效或倒置日期直接拒绝。
- 除整企业清理外，最终命中超过 100 个目标拒绝，不会截取部分目标。空白条件归一化，不能绕过“至少 ID 或有效条件”的要求。零命中预览显示无可清理记录，页面禁止执行。
- 培训状态按当前起止时间计算，与管理列表一致：结束优先，其次未开始、进行中、未设置。执行时重新计算，范围变化必须重新预览。

例如清理已结束的测试安全培训：

```json
{
  "kind": "TRAININGS",
  "filters": {
    "trainingName": "测试",
    "trainingStatus": "ENDED",
    "category": "SAFETY",
    "createdTo": "2026-11-30"
  }
}
```

页面提供重置全部条件；预览和历史显示筛选条件。修改任何条件立即作废当前页面预览。

本次验证：20 项维护相关测试（含 12 项隔离 MySQL 集成测试）及 2 项 Mapper 合约测试通过；前端定向 lint 和生产构建通过。浏览器使用模拟接口验证条件组装、无 ID 按条件预览、重置、修改条件使预览失效及移动布局，未操作线上数据。

## 后端日志页面

隐藏地址 `/profile/maintenance/logs`，数据维护页内有入口，不加入公开菜单。

- 企业管理员调用 `GET /api/management/maintenance/logs`，后端按当前企业隔离。
- 参数：after（非负游标）、level（INFO/WARN/ERROR，省略为全部）、keyword（最多160字符）、traceId（完整匹配，最多160字符）、limit（1–500，默认200）。
- 通过 Logback 附加采集器读取 com.aiquestion 下 INFO 以上日志；仅收集当前请求已通过身份校验的企业日志。原有控制台日志继续输出。
- AccountService 验证身份后设置请求归属；学员凭证请求按已确认学员归属；视频 ticket 验证后通过视频所属培训确认归属。请求结束清理线程上下文，客户端不能指定企业 ID。
- 日志查询本身不进入页面缓存，防止轮询自增长。
- 全实例内存缓存默认最多2000条、保留30分钟，每条最多2048字符；通过 maintenance.logs.capacity（上限10000）和 maintenance.logs.retention-minutes（上限120）配置。重启清空，容量满时淘汰旧记录。
- 含密码、token、ticket、密钥等敏感字段的整行隐藏，JWT、手机号、邮箱及链接查询参数作脱敏。异常仅附加异常类名及最多8条堆栈位置，不展开异常消息/原因中的业务参数。不能替代专门的集中日志审计系统。
- 不读取磁盘日志、启动日志或没有企业归属的异步任务日志；多实例不合并。页面显示实例变化时重新读取该实例近期记录。
- 页面每3秒串行刷新，后台标签页暂停；可按条件查询、暂停、刷新、清空当前显示、下载TXT及打印当前记录。最多显示1000条。
- “清空显示”不删除后端日志；下载和打印只包含页面当前记录。

验证：后端日志归属与越权、敏感字段隐藏、容量淘汰、增量游标、参数校验、查询自身排除、线程清理；浏览器模拟接口检查筛选/暂停轮询/下载/打印调用/清空/移动端宽度。浏览器打印测试只验证打印调用，不代表实际打印机输出。

### HTTP 请求详情

日志页面可展开查看已验证企业请求的查询参数、请求头、已被业务读取的 JSON 请求体、响应头、JSON 返回正文、状态码、耗时、写入字节数和异常类型。TXT 导出包含详情，打印时自动展开。

采集使用响应透传，不缓存完整视频或文件再发送。单个正文最大 32 KiB，超过上限不展示正文（避免不完整 JSON 无法脱敏）；非 JSON、二进制、异步响应仅展示摘要。请求体未被业务读取时不会主动读取。凭证字段递归脱敏，手机号、邮箱和带查询参数的链接隐藏；未列入安全名单的头保留名称、隐藏值。日志查询接口自身不采集；未验证归属的请求不展示。旧日志不会补生成详情。

日志仍有数量/时间上限，新增约 8M 字符的全实例内容预算，达到任一上限会淘汰最早记录。此页面不是永久、无损的审计存储。

### 在运维页恢复学员

在「数据维护 → 恢复学员」查询删除记录，选择批次和学员后确认恢复。支持从一次批量删除中单独选人。
系统恢复所选学员的原编号及归档的关联记录，保留答卷、分数、学习进度和有效学时。学习会话使用新凭证，播放计时从下次观看重新开始。
原部门缺失、唯一编号冲突或外键冲突会回滚本次选择。仅有 V73 起生成的学员删除归档可以恢复，页面及恢复回执需要 V74。

### 学员删除归档的离线恢复（V73 起）

在学员管理或运维中执行“删除学员及关联记录”时，原始行与删除操作在同一事务中写入
`maintenance_employee_delete_archive`。使用运行日志中的 `operationId`，或从当前企业的维护历史获取操作编号。
历史删除无法补记。归档只覆盖实际删除的数据。培训、部门、试卷等仍存在的父记录使用原 ID 引用。
HR 已发送的通知等外部副作用不会随数据库恢复而撤销。

在受限的运维目录导出**一个已成功执行**的操作，用 MySQL 客户端的
`--batch --raw --skip-column-names --default-character-set=utf8mb4` 选项执行以下查询，并将结果保存为 `archive.jsonl`。
将参数替换为已核对的企业 ID 与操作编号。

```sql
SELECT JSON_OBJECT('operation', a.operation_id, 'table', a.table_name, 'rows', a.rows_json)
FROM maintenance_employee_delete_archive a
JOIN maintenance_operation o ON o.id = a.operation_id
WHERE o.owner_id = <企业ID> AND o.id = '<操作编号>' AND o.status = 'SUCCEEDED'
ORDER BY a.table_name, a.batch_no;
```

生成整批恢复 SQL：

```bash
umask 077
python3 backend/scripts/employee-archive-to-sql.py < archive.jsonl > restore.sql
```

先在隔离数据库副本演练，核对企业、人员、培训和考试关联及各表行数。生成的 SQL 使用普通 INSERT，
遇到主键、手机号或外键冲突时应停止，使用批处理客户端且不要启用 --force。
恢复整批后会重新引入原学习会话及计时数据，上线前应检查会话凭证、过期时间和待处理业务。
归档及导出文件包含个人资料、答卷和学习凭证，按数据库备份限制访问。
