"use client";
import { sendMailJob } from "@/lib/api/mailJobs";
import { useState } from "react";
import { useMountedRef } from "@/lib/hooks/useMountedRef";
import { OverdueEmailDialog } from "./OverdueEmailDialog";
import { apiClient } from "@/lib/api/client";
import { Checkbox, Modal } from "@douyinfe/semi-ui";
import { IconDownload } from "@douyinfe/semi-icons";
import { exportDashboardRows } from "../api";
import { reportFilters } from "../report";
import { notificationSummary, rosterScope, selectedLearnerCount, type LearnerNotificationResult } from "../roster";
import { useCompactViewport } from "@/lib/hooks/useCompactViewport";
import { formatStudyDuration, formatDuration } from "@/lib/duration";
import { formatBeijingTime, pushTimeHint } from "@/lib/dateTime";
import {
  Button,
  Card,
  Select,
  Space,
  Table,
  Tag,
  Tooltip,
  Toast,
} from "@douyinfe/semi-ui";
import type { ColumnProps } from "@douyinfe/semi-ui/lib/es/table/interface";
import type {
  DashboardData,
  DashboardQuery,
  DashboardRow,
  DashboardStatus,
} from "../types";
import { StatHint } from "./StatHint";
import { dashboardTabs } from "../navigation";
const labels: Record<string, string> = {
  NOT_STARTED: "未开始",
  IN_PROGRESS: "进行中",
  COMPLETED: "已完成",
  PASSED: "已通过",
  FAILED: "未通过",
  PENDING_REVIEW: "待批阅",
  NONE: "无考试",
};
const colors = {
  NOT_STARTED: "grey",
  IN_PROGRESS: "blue",
  COMPLETED: "green",
  PASSED: "green",
  FAILED: "red",
  PENDING_REVIEW: "orange",
  NONE: "grey",
} as const;
function summaryHeader(label: string, tip: string) {
  return <span className="inline-flex items-center gap-1 whitespace-nowrap">
    {label}<StatHint label={label} text={tip} />
  </span>;
}
function statusTag(status?: string) {
  const key = status as keyof typeof colors;
  return <Tag color={colors[key] || "grey"}>{labels[key] || "—"}</Tag>;
}
export function DashboardDetails({
  data,
  query,
  loading,
  onChange,
  onTraining,
  hideTraining = false,
}: {
  data: DashboardData;
  query: DashboardQuery;
  loading: boolean;
  onChange: (change: Partial<DashboardQuery>) => void;
  onTraining?: (id: number) => void;
  hideTraining?: boolean;
}) {
  const compact = useCompactViewport();
  const [exporting, setExporting] = useState(false);
  const scope = rosterScope(query);
  const failedExams = scope === "failedExams";
  const groupedRoster = scope === "incomplete" || failedExams;
  const [selected, setSelected] = useState<string[]>([]);
  const learnerCount = selectedLearnerCount(selected);
  const [selecting, setSelecting] = useState(false);
  const [emailOpen, setEmailOpen] = useState(false);
  const filters = reportFilters(query);
  const [notifyFailures, setNotifyFailures] = useState<LearnerNotificationResult["failures"]>([]);
  const activeList = useMountedRef();
  const [notifying, setNotifying] = useState(false);
  async function notifyLearners() {
    if (!scope || notifying || !selected.length) return;
    setNotifying(true);
    try {
      const result = await sendMailJob<LearnerNotificationResult>(
        { kind: "NOTIFY", scope, selection: { ...filters, records: selected } },
        data => !activeList.current && data.failures.length > 0);
      setSelected(result.unsentKeys);
      setNotifyFailures(result.failures);
      const { level, message } = notificationSummary(result);
      Toast[level](message);
    } catch (e) { Toast.error(e instanceof Error ? e.message : "发送失败"); }
    finally { setNotifying(false); }
  }
  async function selectAllRecords() {
    if (!scope) return;
    setSelecting(true);
    try {
      setSelected(await apiClient.get<string[]>(`/management/dashboard/${scope}/keys`, filters));
    } catch (e) { Toast.error(e instanceof Error ? e.message : "获取名单失败"); }
    finally { setSelecting(false); }
  }
  async function handleExport() {
    setExporting(true);
    try {
      await exportDashboardRows(query);
    } catch (error) {
      Toast.error(error instanceof Error ? error.message : "导出失败，请重试");
    } finally {
      setExporting(false);
    }
  }
  const training: ColumnProps<DashboardRow> = {
    title: "培训名称",
    dataIndex: "trainingName",
    width: 240,
    render: (_, row) => onTraining ? (
      <Button
        theme="borderless"
        style={{ color: "#246c58", maxWidth: "100%" }}
        onClick={() => onTraining?.(row.trainingId!)}
      >
        <span className="truncate">{row.trainingName}</span>
      </Button>
    ) : row.trainingName,
  };
  const columns: ColumnProps<DashboardRow>[] =
    query.tab === "trainings"
      ? [
          { title: "培训名称", dataIndex: "name", width: 240 },
          {
            title: summaryHeader("类型", "本场关联了考试就显示“培训+考试”，否则显示“独立培训”。"),
            width: 120,
            render: (_, row) => (
              <Tag color={row.assessmentId ? "cyan" : "grey"}>
                {row.assessmentId ? "培训+考试" : "独立培训"}
              </Tag>
            ),
          },
          { title: summaryHeader("应完成人次", "本场培训名单中的学员，每人计一次。"), dataIndex: "assigned", width: 130 },
          { title: summaryHeader("已完成人次", "统计已完成学习的学员。有关联考试时，还须交过一次答卷。"), dataIndex: "completed", width: 130 },
          {
            title: summaryHeader("完成率", "本场已完成人次 ÷ 应完成人次。名单为空时显示“—”。"),
            width: 100,
            render: (_, row) =>
              row.completionRate == null ? "—" : `${row.completionRate}%`,
          },
          {
            title: summaryHeader("有效学时", "合计本场学员看视频和阅读材料的有效时间，按时、分、秒显示。"),
            width: 130,
            render: (_, row) => formatStudyDuration(row.studiedHours),
          },
          {
            title: summaryHeader("待完成人次", "本场培训中未开始和进行中的学员人数，不限是否逾期。"),
            width: 130,
            render: (_, row) => {
              const pending = Number(row.assigned) - Number(row.completed);
              return <Tag color={pending ? "orange" : "grey"}>{pending} 人次</Tag>;
            },
          },
          {
            title: "操作",
            width: 120,
            fixed: compact ? undefined : "right",
            render: (_, row) => (
              <Button
                theme="borderless"
                style={{ color: "#246c58" }}
                onClick={() => onTraining?.(row.id!)}
              >
                查看明细
              </Button>
            ),
          },
        ]
      : query.tab === "learnerHours" ? [
          { title: "学员姓名", dataIndex: "name", width: 200 },
          { title: "手机号", dataIndex: "phone", width: 180 },
          { title: summaryHeader("培训场次", "该学员在当前筛选范围内被安排的培训场数。"), dataIndex: "assigned", width: 150 },
          { title: summaryHeader("有效学时", "合计该学员在这些培训中看视频和阅读材料的有效时间。"), width: 160,
            render: (_, row) => formatStudyDuration(row.studiedHours) },
        ] : failedExams ? [
          { title: "姓名", dataIndex: "name", width: 110 },
          { title: "部门", width: 130, render: (_, row) => row.departmentName || "—" },
          training,
          { title: "考试名称", dataIndex: "examName", width: 200 },
          {
            title: "考试成绩",
            width: 125,
            render: (_, row) => row.score == null ? "—" : (
              <span className="whitespace-nowrap tabular-nums text-slate-500">
                <strong className="text-red-600">{row.score}</strong> / {row.totalScore ?? "—"}
              </span>
            ),
          },
          { title: "及格分", width: 90, render: (_, row) => row.passScore ?? "—" },
          { title: "考试次数", width: 100, render: (_, row) => row.attemptCount == null ? "—" : `${row.attemptCount} 次` },
          {
            title: "考试状态",
            width: 158,
            render: (_, row) => (
              <Space wrap>
                {statusTag(row.examStatus)}
                {row.resultVisible === false && <Tag color="grey">未公布</Tag>}
              </Space>
            ),
          },
        ] : [
          { title: "姓名", dataIndex: "name", width: 110 },
          { title: "手机号", dataIndex: "phone", width: 140 },
          { title: "部门", dataIndex: "departmentName", width: 140 },
          ...(query.tab === "incomplete" || query.tab === "logs" ? [{
            title: summaryHeader("推送时间", pushTimeHint),
            dataIndex: "pushedAt",
            width: 190,
            render: formatBeijingTime,
          }] : []),
          ...(hideTraining ? [] : [training]),
          ...(query.tab === "exams"
            ? [
                { title: "考试", dataIndex: "examName", width: 200 },
                {
                  title: "考试状态",
                  width: 110,
                  render: (_: unknown, row: DashboardRow) =>
                    statusTag(row.examStatus),
                },
                {
                  title: "成绩",
                  width: 100,
                  render: (_: unknown, row: DashboardRow) =>
                    row.score == null
                      ? "—"
                      : `${row.score} / ${row.totalScore}`,
                },
                { title: "答题次数", dataIndex: "attemptCount", width: 100 },
                {
                  title: "考试用时",
                  width: 110,
                  render: (_: unknown, row: DashboardRow) =>
                    row.durationSeconds == null
                      ? "—"
                      : formatDuration(row.durationSeconds),
                },
                {
                  title: "交卷时间",
                  width: 190,
                  render: (_: unknown, row: DashboardRow) =>
                    formatBeijingTime(row.submittedAt),
                },
              ]
            : [
                {
                  title: "整体状态",
                  width: 110,
                  render: (_: unknown, row: DashboardRow) =>
                    statusTag(row.status),
                },
                {
                  title: "学习进度",
                  width: 100,
                  render: (_: unknown, row: DashboardRow) =>
                    `${row.progress || 0}%`,
                },
                {
                  title: "有效学时",
                  width: 130,
                  render: (_: unknown, row: DashboardRow) => (
                    <Space spacing={4}>
                      {formatStudyDuration(row.studiedHours)}
                      {Boolean(row.missingDuration) && (
                        <Tooltip content="旧记录部分时长缺失，仅汇总已记录时长">
                          <Tag color="orange">缺失</Tag>
                        </Tooltip>
                      )}
                    </Space>
                  ),
                },
                {
                  title: "考试状态",
                  width: 110,
                  render: (_: unknown, row: DashboardRow) =>
                    statusTag(row.examStatus),
                },
                {
                  title: "逾期情况",
                  width: 200,
                  render: (_: unknown, row: DashboardRow) =>
                    row.overdue ? (
                      <Space wrap>
                        {row.overdueReasons?.map((reason) => (
                          <Tag key={reason} color="orange">
                            {reason}
                          </Tag>
                        ))}
                      </Space>
                    ) : (
                      "—"
                    ),
                },
                ...(query.tab === "logs"
                  ? [
                      {
                        title: "开始学习",
                        width: 190,
                        render: (_: unknown, row: DashboardRow) =>
                          formatBeijingTime(row.startedAt),
                      },
                      {
                        title: "整体完成",
                        width: 190,
                        render: (_: unknown, row: DashboardRow) =>
                          formatBeijingTime(row.completedAt),
                      },
                      {
                        title: "考试分数",
                        width: 100,
                        render: (_: unknown, row: DashboardRow) =>
                          row.score ?? "—",
                      },
                      {
                        title: "答题次数",
                        dataIndex: "attemptCount",
                        width: 100,
                      },
                      {
                        title: "考试用时",
                        width: 110,
                        render: (_: unknown, row: DashboardRow) =>
                          row.durationSeconds == null
                            ? "—"
                            : formatDuration(row.durationSeconds),
                      },
                    ]
                  : []),
              ]),
        ];
  return (
    <Card bodyStyle={{ padding: 0 }} className="min-w-0">
      <Modal title="需核对的学员" visible={notifyFailures.length > 0} onCancel={() => setNotifyFailures([])} footer={<Button onClick={() => setNotifyFailures([])}>关闭</Button>}>
        <div className="max-h-96 overflow-auto"><table className="w-full text-left text-sm"><thead><tr><th>学员</th><th>原因</th></tr></thead><tbody>{notifyFailures.map(item => <tr key={item.employeeId}><td className="py-2 pr-3">{item.name}</td><td>{item.reason}</td></tr>)}</tbody></table></div>
      </Modal>
      <div className="flex flex-wrap items-center justify-between gap-3 p-4">
        <div>
          <span className="inline-flex items-center gap-1">
            <strong>
              {query.tab === "learnerHours" ? "学时汇总 · 按学员" : dashboardTabs.find((tab) => tab.key === query.tab)?.label}
            </strong>
            {failedExams && <Tag color="red" className="ml-1">{data.total} 人次</Tag>}
            {query.tab === "logs" && (
              <StatHint
                label="学习日志"
                text="学员进入培训并产生学习记录后，就会出现在这里。每位学员每场培训显示一行，汇总学习进度和有效学时。"
              />
            )}
            {query.tab === "incomplete" && (
              <StatHint
                label="未完成人员清单"
                text="列出已分配培训且尚未完成的学员，包括未开始和进行中两种状态。学完全部材料（无材料时确认完成）即完成学习。有关联考试时，还须交过一次答卷。满意度评估单独统计。"
              />
            )}
          </span>
          <span className={`${failedExams ? "mt-1 block" : "ml-3"} text-xs text-slate-500`}>
            {failedExams
              ? "按最近一次考试记录统计，仅包含已判分且未通过的记录。通知学员时自动跳过未公布的成绩。"
              : hideTraining
              ? "当前培训的学员学习及考试完成情况"
              : query.tab === "learnerHours" ? "每位学员一行，合计多场培训的有效学时"
              : query.tab === "exams"
              ? "每名员工每场培训展示最后一次答卷"
              : "同一员工参加多场培训，分别统计"}
          </span>
        </div>
        <Space wrap>
        {groupedRoster && selected.length > 0 && <span className="text-xs text-slate-500">已选 {selected.length} 条，{failedExams ? `共 ${learnerCount} 名学员` : "按学员合并发送邮件"}</span>}
        {scope && <>
          <Button loading={selecting} disabled={loading || notifying || selecting || !data.total} onClick={selectAllRecords}>选择全部 {data.total} 条</Button>
          {selected.length > 0 && <Button disabled={selecting || notifying} onClick={() => setSelected([])}>清空选择</Button>}
          <Button theme="solid" loading={notifying} disabled={!selected.length || loading || notifying || selecting} onClick={notifyLearners}>通知学员{!failedExams && `（${groupedRoster ? learnerCount : selected.length}）`}</Button>
          <Button disabled={!selected.length || loading || notifying || selecting} onClick={() => setEmailOpen(true)}>转发名单</Button>
        </>}
        {(query.tab === "logs" || groupedRoster) && (
          <Button icon={<IconDownload />} loading={exporting} disabled={loading || data.total === 0} onClick={handleExport}>
            导出 Excel
          </Button>
        )}
        {(query.tab === "learners" || query.tab === "exams") && (
          <Select
            aria-label="明细状态"
            value={query.status}
            style={{ width: 160 }}
            onChange={(value) =>
              onChange({ status: value as DashboardStatus, page: 1 })
            }
            optionList={[
              { value: "ALL", label: "全部状态" },
              { value: "NOT_STARTED", label: "未开始" },
              { value: "IN_PROGRESS", label: "进行中" },
              { value: "COMPLETED", label: "已完成" },
              { value: "OVERDUE", label: "逾期需跟进" },
            ]}
          />
        )}
        </Space>
      </div>
      <Table<DashboardRow>
        className="[&_.semi-table-pagination-outer]:!m-0 [&_.semi-table-pagination-outer]:flex-wrap [&_.semi-table-pagination-outer]:gap-3 [&_.semi-table-pagination-outer]:!px-4 [&_.semi-table-pagination-outer]:!py-4"
        columns={scope ? [{
          title: "选择", width: 64, render: (_: unknown, row: DashboardRow) => {
            const key = row.trainingId + "-" + row.employeeId;
            return <Checkbox aria-label={`选择 ${row.name} · ${row.trainingName}`} disabled={loading || notifying || selecting}
              checked={selected.includes(key)} onChange={e => setSelected(prev =>
                e.target.checked ? [...prev, key] : prev.filter(item => item !== key))} />;
          },
        }, ...columns] : columns}
        dataSource={data.rows}
        loading={loading}
        rowKey={(row) =>
          String(row?.id ?? `${row?.trainingId}-${row?.employeeId}`)
        }
        empty="暂无符合条件的数据"
        scroll={{
          x: `max(100%, ${columns.reduce(
            (sum, column) => sum + Number(column.width || 100),
            scope ? 64 : 0,
          )}px)`,
        }}
        pagination={{
          total: data.total,
          currentPage: data.page,
          pageSize: data.pageSize,
          showSizeChanger: !compact,
          pageSizeOpts: [10, 20, 50],
          onPageChange: (page) => onChange({ page }),
          onPageSizeChange: (pageSize) => onChange({ page: 1, pageSize }),
        }}
      />
      {!groupedRoster && query.tab !== "logs" && (
        <div className="border-t border-solid border-slate-100 px-4 py-3 text-xs leading-6 text-slate-500">
          <p className="m-0">
            <span className="font-medium text-slate-600">完成口径：</span>
            独立培训完成全部材料；有关联考试时还须交过一次答卷。满意度评估单独统计。
          </p>
          <p className="m-0">未完成人员清单包含已分配培训的未开始和进行中学员。</p>
        </div>
      )}
      {scope && emailOpen && <OverdueEmailDialog scope={scope} records={selected} filters={filters} onClose={() => setEmailOpen(false)} />}
    </Card>
  );
}
