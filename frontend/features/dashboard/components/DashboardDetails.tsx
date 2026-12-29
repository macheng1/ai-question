"use client";
import { sendMailJob } from "@/lib/api/mailJobs";
import { useState } from "react";
import { useMountedRef } from "@/lib/hooks/useMountedRef";
import { OverdueEmailDialog } from "./OverdueEmailDialog";
import { apiClient } from "@/lib/api/client";
import { Checkbox, Modal } from "@douyinfe/semi-ui";
import { IconDownload } from "@douyinfe/semi-icons";
import { exportDashboardRows, exportSummary } from "../api";
import { reportFilters } from "../report";
import { notificationSummary, pendingStatusFilter, rosterScope, rowKeys, toggleRowKeys, selectedSummaryIds, selectedLearnerCount, type LearnerNotificationResult } from "../roster";
import { useCompactViewport } from "@/lib/hooks/useCompactViewport";
import { formatStudyDuration, formatDuration } from "@/lib/duration";
import { formatBeijingTime } from "@/lib/dateTime";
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
  FailedExamDetail,
} from "../types";
import { StatHint } from "./StatHint";
import { detailTitles, type DetailTarget } from "../navigation";
import { trainingColumns, peopleColumns, effectiveDateColumn } from "./summaryColumns";
import { ExamHistoryModal } from "./ExamHistoryModal";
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
function failedResultColumns<T extends DashboardRow | FailedExamDetail>(compact: boolean): ColumnProps<T>[] {
  return [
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
    {
      title: "考试状态",
      width: 158,
      fixed: compact ? undefined : "right",
      render: (_, row) => (
        <Space wrap>
          {statusTag(row.examStatus)}
          {row.resultVisible === false && <Tag color="grey">未公布</Tag>}
        </Space>
      ),
    },
  ];
}

function attemptText(row: DashboardRow | FailedExamDetail) {
  return row.maxAttempts ? `${row.attemptCount} / ${row.maxAttempts} 次` : `${row.attemptCount} 次`;
}

export function DashboardDetails({
  data,
  query,
  loading,
  onChange,
  onTraining,
  onLearner,
  modalMode,
}: {
  data: DashboardData;
  query: DashboardQuery;
  loading: boolean;
  onChange: (change: Partial<DashboardQuery>) => void;
  onTraining?: (id: number, status?: DashboardStatus) => void;
  onLearner?: (row: DashboardRow) => void;
  modalMode?: DetailTarget["kind"];
}) {
  const learnerLog = modalMode === "learnerLog";
  const simplified = learnerLog || modalMode === "learners";
  const compact = useCompactViewport();
  const [exporting, setExporting] = useState(false);
  const scope = rosterScope(query);
  const hasSummary = data.overview.assignedPeople != null;
  const people = query.tab === "people" || query.tab === "pendingPeople";
  const summary = people || query.tab === "trainings";
  const selectable = summary || Boolean(scope);
  const selectionWidth = compact ? 48 : 64;
  const [historyRow, setHistoryRow] = useState<DashboardRow>();
  const [failedRow, setFailedRow] = useState<DashboardRow>();
  const failedExams = scope === "failedExams";
  // 旧接口每场考试返回一行，不能把旧分页的记录数当作学员数。
  const groupedFailures = failedExams && data.rows.every(row => row.failedExamDetails != null);
  const groupedRoster = scope === "incomplete" || failedExams;
  const [selected, setSelected] = useState<string[]>([]);
  const selectedKeys = new Set(selected);
  const learnerCount = scope ? selectedLearnerCount(selected) : 0;
  const quantity = people || groupedFailures ? "人" : summary ? "场" : "条";
  const selectedCount = query.tab === "pendingPeople" || groupedFailures ? learnerCount : selected.length;
  const [selecting, setSelecting] = useState(false);
  const [emailOpen, setEmailOpen] = useState(false);
  const filters = reportFilters(query);
  const mailFilters = { ...filters, ...pendingStatusFilter(query) };
  const [notifyFailures, setNotifyFailures] = useState<LearnerNotificationResult["failures"]>([]);
  const activeList = useMountedRef();
  const [notifying, setNotifying] = useState(false);
  async function notifyLearners() {
    if (!scope || notifying || !selected.length) return;
    setNotifying(true);
    try {
      const result = await sendMailJob<LearnerNotificationResult>(
        { kind: "NOTIFY", scope, selection: { ...mailFilters, records: selected } },
        data => !activeList.current && data.failures.length > 0);
      setSelected(result.unsentKeys);
      setNotifyFailures(result.failures);
      const { level, message } = notificationSummary(result);
      Toast[level](message);
    } catch (e) { Toast.error(e instanceof Error ? e.message : "发送失败"); }
    finally { setNotifying(false); }
  }
  async function selectAllRecords() {
    if (!selectable) return;
    setSelecting(true);
    try {
      const keys = summary
        ? await apiClient.get<string[]>("/management/dashboard/summary/keys", { ...filters, tab: query.tab, status: query.status })
        : await apiClient.get<string[]>(`/management/dashboard/${scope}/keys`, filters);
      setSelected(keys);
    } catch (e) { Toast.error(e instanceof Error ? e.message : "获取名单失败"); }
    finally { setSelecting(false); }
  }
  async function handleExport() {
    setExporting(true);
    try {
      if (summary || query.tab === "learners") {
        await exportSummary(query, summary ? selectedSummaryIds(query.tab, selected) : []);
      } else {
        await exportDashboardRows(query);
      }
    } catch (error) {
      Toast.error(error instanceof Error ? error.message : "导出失败，请重试");
    } finally {
      setExporting(false);
    }
  }
  const examAttempts: ColumnProps<DashboardRow> = {
    title: groupedFailures ? summaryHeader("考试次数", "已考次数 / 该培训的考试上限，含首次。点击查看学员在筛选范围内的全部考试记录。") : "考试次数",
    width: groupedFailures ? (compact ? 110 : 132) : (compact ? 84 : 100), fixed: "right",
    render: (_, row) => {
      if (!row.attemptCount) return "—";
      const text = groupedFailures ? attemptText(row) : `${row.attemptCount} 次`;
      return hasSummary ? (
        <Button theme="borderless" aria-label={`查看${row.name}的考试记录 · ${row.trainingName}`}
          onClick={() => setHistoryRow(row)}>{text}</Button>
      ) : text;
    },
  };
  const trainingName = (row: DashboardRow | FailedExamDetail) => onTraining ? (
    <Button theme="borderless" style={{ color: "#246c58", maxWidth: "100%" }}
      onClick={() => {
        if (failedRow) setFailedRow(undefined);
        onTraining(row.trainingId!);
      }}>
      <span className="truncate" title={row.trainingName}>{row.trainingName}</span>
    </Button>
  ) : row.trainingName;
  const training: ColumnProps<DashboardRow> = {
    title: "培训名称",
    dataIndex: "trainingName",
    width: onTraining ? (compact ? 136 : 220) : 240,
    fixed: onTraining ? "right" : undefined,
    render: (_, row) => {
      const name = trainingName(row);
      const count = row.failedExamDetails?.length ?? 0;
      if (!failedExams || count < 2) return name;
      return <div className="flex flex-col items-start">
        {name}
        <Button size="small" theme="borderless" aria-label={`查看${row.name}全部 ${count} 场未通过培训`}
          onClick={() => setFailedRow(row)}>查看全部 {count} 场</Button>
      </div>;
    },
  };
  const overdueReasons: ColumnProps<DashboardRow> = {
    title: "逾期情况", width: 200,
    render: (_, row) => row.overdue ? (
      <Space wrap>
        {row.overdueReasons?.map(reason => <Tag key={reason} color="orange">{reason}</Tag>)}
      </Space>
    ) : "—",
  };
  const columns: ColumnProps<DashboardRow>[] =
    query.tab === "trainings"
      ? trainingColumns(compact, onTraining)
      : people ? peopleColumns(compact, onLearner)
      : query.tab === "learnerHours" ? [
          { title: "学员姓名", dataIndex: "name", width: 200 },
          { title: "手机号", dataIndex: "phone", width: 180 },
          { title: summaryHeader("培训场次", "该学员在当前筛选范围内被安排的培训场数。"), dataIndex: "assigned", width: 150 },
          { title: summaryHeader("有效学时", "合计该学员在这些培训中看视频和阅读材料的有效时间。"), width: 160,
            render: (_, row) => formatStudyDuration(row.studiedHours) },
        ] : failedExams ? [
          { title: "姓名", dataIndex: "name", width: 110 },
          { title: "部门", width: 130, render: (_, row) => row.departmentName || "—" },
          ...failedResultColumns<DashboardRow>(compact),
          training,
          examAttempts,
        ] : [
          ...(learnerLog ? [] : [
            { title: "姓名", dataIndex: "name", width: 110 },
            { title: "手机号", dataIndex: "phone", width: 140 },
            { title: "部门", dataIndex: "departmentName", width: 140 },
            ...(query.tab !== "exams" && (hasSummary || query.tab !== "learners") ? [effectiveDateColumn] : []),
          ]),
          ...(!onTraining ? [training] : []),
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
                overdueReasons,
                ...(query.tab === "logs" || query.tab === "learners"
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
                      ...(learnerLog ? [] : [{
                        title: "答题次数",
                        dataIndex: "attemptCount",
                        width: 100,
                      }]),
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
          ...(onTraining ? [training] : []),
          ...(learnerLog ? [examAttempts] : []),
        ];
  return (
    <Card bodyStyle={{ padding: 0 }} className="min-w-0">
      {historyRow && <ExamHistoryModal row={historyRow} query={query} onClose={() => setHistoryRow(undefined)} />}
      {failedRow && <Modal visible title={`${failedRow.name} · 考试未通过明细`}
        width="min(960px, calc(100vw - 24px))" style={{ top: 24 }}
        bodyStyle={{ maxHeight: "calc(100vh - 180px)", overflowY: "auto" }}
        onCancel={() => setFailedRow(undefined)} footer={<Button onClick={() => setFailedRow(undefined)}>关闭</Button>}>
        <p className="mb-3 text-sm text-slate-500">每场培训显示最后一次考试成绩，按交卷时间从新到旧排列。</p>
        <Table<FailedExamDetail> rowKey="trainingId" dataSource={failedRow.failedExamDetails}
          pagination={{ pageSize: 10 }} scroll={{ x: "max(100%, 905px)" }}
          columns={[
            { title: "已考 / 上限", width: 132, render: (_, item) => attemptText(item) },
            ...failedResultColumns<FailedExamDetail>(compact),
            { title: "培训名称", width: compact ? 136 : 200, fixed: "right", render: (_, item) => trainingName(item) },
          ]} />
      </Modal>}
      <Modal title="需核对的学员" visible={notifyFailures.length > 0} onCancel={() => setNotifyFailures([])} footer={<Button onClick={() => setNotifyFailures([])}>关闭</Button>}>
        <div className="max-h-96 overflow-auto"><table className="w-full text-left text-sm"><thead><tr><th>学员</th><th>原因</th></tr></thead><tbody>{notifyFailures.map(item => <tr key={item.employeeId}><td className="py-2 pr-3">{item.name}</td><td>{item.reason}</td></tr>)}</tbody></table></div>
      </Modal>
      <div className={simplified ? "flex justify-end px-4 py-2" : "flex flex-wrap items-center justify-between gap-3 p-4"}>
        {!simplified && <div>
          <span className="inline-flex items-center gap-1">
            <strong>{detailTitles[query.tab]}</strong>
            {summary && <Tag color="blue" className="ml-1">{data.total} {quantity}</Tag>}
            {failedExams && <Tag color="red" className="ml-1">
              {hasSummary ? `${data.overview.failedPeople} 人` : `${data.total} ${query.employeeId == null ? "人次" : "场"}`}
            </Tag>}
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
              ? groupedFailures
                ? "仅列出考试次数已达培训上限（含首次）且最后一次已判分、未通过的学员。每人一行，多场时展示最近一场。通知时跳过未公布的成绩。"
                : "按最近一次考试记录统计，仅包含已判分且未通过的记录。通知学员时自动跳过未公布的成绩。"
              : people ? "每位学员一行，点击学习日志查看培训记录"
              : query.tab === "trainings" ? "点击人数查看对应学员"
              : query.tab === "learners" && query.trainingId != null
              ? "当前培训的学员学习及考试完成情况"
              : query.tab === "learnerHours" ? "每位学员一行，合计多场培训的有效学时"
              : query.tab === "exams"
              ? "每名员工每场培训展示最后一次答卷"
              : "同一员工参加多场培训，分别统计"}
          </span>
        </div>}
        <Space wrap>
          {selectable && (
            <>
              {selected.length > 0 && <span className="text-xs text-slate-500">
                已选 {selectedCount} {quantity}{scope && !people && !groupedFailures && `，共 ${learnerCount} 名学员`}
              </span>}
              <Button loading={selecting} disabled={loading || notifying || selecting || !data.total}
                onClick={selectAllRecords}>选择全部 {data.total} {quantity}</Button>
              {selected.length > 0 && <Button disabled={selecting || notifying} onClick={() => setSelected([])}>清空选择</Button>}
            </>
          )}
          {scope && <>
            <Button theme="solid" loading={notifying} disabled={!selected.length || loading || notifying || selecting} onClick={notifyLearners}>通知学员（{learnerCount}）</Button>
            <Button disabled={!selected.length || loading || notifying || selecting} onClick={() => setEmailOpen(true)}>转发名单</Button>
          </>}
          {(summary || (hasSummary && query.tab === "learners") || query.tab === "logs" || groupedRoster) && (
            <Button icon={<IconDownload />} loading={exporting} disabled={loading || selecting || notifying || exporting || data.total === 0}
              onClick={handleExport}>{summary && selected.length ? "导出已选 Excel" : "导出 Excel"}</Button>
          )}
          {(people || modalMode === "completionRate") && (
            <Select
              disabled={loading || notifying || selecting}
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
                ...(query.tab === "pendingPeople" ? [] : [{ value: "COMPLETED", label: "已完成" }]),
              ]}
            />
          )}
        </Space>
      </div>
      <Table<DashboardRow>
        size={compact ? "small" : undefined}
        className="max-md:[&_.semi-table-row-head]:!px-1.5 max-md:[&_.semi-table-row-cell]:!px-1.5 [&_.semi-table-pagination-outer]:!m-0 [&_.semi-table-pagination-outer]:flex-wrap [&_.semi-table-pagination-outer]:gap-3 [&_.semi-table-pagination-outer]:!px-4 [&_.semi-table-pagination-outer]:!py-4"
        columns={selectable ? [{
          title: "选择", width: selectionWidth, fixed: people && !compact ? "left" : undefined,
          render: (_: unknown, row: DashboardRow) => {
            const keys = rowKeys(query.tab, row);
            const checked = keys.length > 0 && keys.every(key => selectedKeys.has(key));
            return <Checkbox aria-label={`选择 ${row.name}${!groupedFailures && row.trainingName ? " · " + row.trainingName : ""}`}
              disabled={loading || notifying || selecting || !keys.length}
              checked={checked} indeterminate={!checked && keys.some(key => selectedKeys.has(key))}
              onChange={e => setSelected(prev => toggleRowKeys(query.tab, prev, row, Boolean(e.target.checked)))} />;
          },
        }, ...columns] : columns}
        dataSource={data.rows}
        loading={loading}
        rowKey={(row) =>
          groupedFailures ? String(row?.employeeId) : String(row?.id ?? `${row?.trainingId}-${row?.employeeId}`)
        }
        empty="暂无符合条件的数据"
        scroll={{
          x: `max(100%, ${columns.reduce(
            (sum, column) => sum + Number(column.width || 100),
            selectable ? selectionWidth : 0,
          )}px)`,
        }}
        pagination={{
          total: data.total,
          currentPage: data.page,
          pageSize: data.pageSize,
          showSizeChanger: !compact,
          pageSizeOpts: [10, 20, 50],
          preventPageChangeOnPageSizeChange: true,
          onPageChange: (page) => onChange({ page }),
          onPageSizeChange: (pageSize) => onChange({ page: 1, pageSize }),
        }}
      />
      {!simplified && !scope && !summary && query.tab !== "logs" && (
        <div className="border-t border-solid border-slate-100 px-4 py-3 text-xs leading-6 text-slate-500">
          <p className="m-0">
            <span className="font-medium text-slate-600">完成口径：</span>
            独立培训完成全部材料；有关联考试时还须交过一次答卷。满意度评估单独统计。
          </p>
          <p className="m-0">未完成人员清单包含已分配培训的未开始和进行中学员。</p>
        </div>
      )}
      {scope && emailOpen && <OverdueEmailDialog scope={scope} records={selected} filters={mailFilters} onClose={() => setEmailOpen(false)} />}
    </Card>
  );
}
