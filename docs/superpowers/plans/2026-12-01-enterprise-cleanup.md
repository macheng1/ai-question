# Enterprise Cleanup Implementation Plan

> **For agentic workers:** Use superpowers:executing-plans to implement task-by-task.

**Goal:** 企业管理员通过无菜单入口的页面预览并清理本企业数据。
**Architecture:** ManagementAccess + MyBatis 固定范围查询 + 持久化预览和事务执行；前端复用 Semi UI 与 apiClient。
**Tech Stack:** Spring Boot, MySQL, MyBatis, Next.js, TypeScript.
**Spec:** docs/superpowers/specs/2026-12-01-enterprise-cleanup-design.md

## Global Constraints
- 只允许当前企业；保留管理员密码、审计、公共内容和物理文件。
- 10 分钟预览，执行重新核对范围；不关闭外键。
- 不在菜单添加入口，不自动提交或部署。

## Review Focus
- 其他企业 ID 与学员 token 必须拒绝。
- 预览后人员转部门、关联记录新增必须拒绝旧预览。
- 重复执行返回原结果，失败事务无部分删除。
- 共享考试和试卷引用不能误删。
- 清理后保留管理员与原密码、运维历史可查询。

### Task 1: 后端清理流程
- [x] 添加请求校验和事务集成测试，先观察缺失实现失败。
- [x] 新建维护操作迁移、MaintenanceRepository/XML、MaintenanceService、MaintenanceController。
- [x] 固定 SQL 选取关联数据；预览保存快照，事务中重查、删除和记录结果。
- [x] 验证 Mapper 合约、鉴权和隔离 MySQL 测试。

### Task 2: 隐藏页面
- [x] 增加 maintenance API 类型和组件，页面仅组合组件。
- [x] 实现选择范围、预览名单和数量、输入确认、执行与历史结果。
- [x] 切换条件立即清除旧预览，提交期间禁止重复操作；超时可刷新历史。

### Task 3: 验证
- [x] 前端类型、lint、测试及构建。
- [x] 浏览器检查空态、预览、确认及结果；生成截图。
- [x] 总结接口、页面地址和验证边界，不操作线上数据。

验证结果：后端测试通过（包含 10 项隔离 MySQL 清理集成测试）；前端类型、定向 lint、44 项现有测试和生产构建通过。浏览器使用模拟 API 验证预览、确认门槛、切换范围失效、成功结果和移动端无溢出；不是线上联调。

参数化扩展：指定培训/学员 ID、可选部门校验、RECORDS_ONLY/WITH_EMPLOYEES 两种模式；未知参数拒绝。14 项维护测试及 2 项 Mapper 合约通过，浏览器模拟接口验证 ID 输入去重与仅清记录模式。

组合筛选扩展：新增 MaintenanceFilters；培训名称/状态/分类/学习要求，人员姓名/手机号/工号/状态/类型，创建日期范围。条件与 ID 取交集、结果上限、预览复核共享原流程。20 项维护测试及 2 项 Mapper 合约通过。
