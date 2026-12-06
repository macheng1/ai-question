# Historical Logs Implementation Plan
**Goal:** 企业管理员可在现有页面查询默认7天的历史日志。
**Architecture:** 已脱敏日志通过有界队列异步写本地分卷文件；独立历史接口采用有界扫描与游标。实时接口不变。
**Tech Stack:** Java NIO, Jackson, Spring, Next.js.
**Spec:** docs/superpowers/specs/2026-12-06-history-logs.md
- [x] 先测试持久化重开、企业隔离、筛选分页、无效游标和损坏行。
- [x] 实现 BackendLogArchive，连接 BackendLogService 和控制器；容量与保留期清理。
- [x] 页面增加历史模式、起止时间和继续加载；复用详情、下载和打印。
- [x] 配置 Docker 持久化目录、权限和部署文档。
- [x] 运行日志相关回归、前端类型与测试，检查差异。

验证结果：后端日志相关 16 项测试通过；前端 48 项测试与 TypeScript 检查通过；Compose 配置和 git diff --check 通过。本地浏览器验证历史查询、关键词筛选、重置及脱敏详情。尚未提交或部署。
