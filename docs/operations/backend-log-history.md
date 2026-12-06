# 企业历史日志部署

在现有 `/profile/maintenance/logs` 页面选择历史日志，设置起止时间（浏览器本地时区），可按级别、接口关键词和完整 traceId 筛选。每页100条，继续读取会替换当前页，下载/打印仅当前页。无数据库变更，不改变学习/考试数据。

## 持久化必需配置
仓库 backend/docker-compose.yml 已增加独立命名卷。流水线若使用 docker run，必须同样增加：

```sh
-v backend-log-history:/app/data/backend-log-history \
-e MAINTENANCE_LOGS_ARCHIVE_DIRECTORY=/app/data/backend-log-history \
-e MAINTENANCE_LOGS_ARCHIVE_RETENTION_DAYS=7 \
-e MAINTENANCE_LOGS_ARCHIVE_MAX_BYTES=2147483648
```

使用 bind mount 时宿主机目录需要允许容器 UID/GID 10001 写入；不能挂载任意全局系统日志目录。不要删除该卷。仅更新镜像而不挂载持久卷，重建容器仍会丢失日志。

默认开启，按日期和8MiB大小分卷，7天过期，全部企业合计2GiB；后台每分钟清理，峰值可能短暂超过上限。容量达到上限先清理旧记录，不能保证高流量时一定存满7天。可按流量提高容量。队列最多128条，满或写失败不阻断业务，但会显示本次运行的丢弃数及警告。正常关闭会尽量写完队列；进程被强杀仍可能丢失未落盘记录。

只归档现有脱敏、已归属企业的日志。日志查询本身不入档，避免递归。企业管理员只能读取本企业记录。单次扫描最多4MiB，筛选很窄时可能出现空页且需要继续读取。多实例请使用各自独立持久卷并访问对应实例，不支持共享卷并发清理或跨节点汇总。

部署前已从内存淘汰、且未另行保存的日志无法恢复。服务器原有 Docker stdout 历史日志不自动导入，因为没有可靠企业归属及正文脱敏保证。
