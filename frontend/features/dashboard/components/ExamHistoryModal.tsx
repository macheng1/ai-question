"use client";

import { useEffect, useState } from "react";
import { Banner, Button, Modal, Space, Table, Tag } from "@douyinfe/semi-ui";
import type { ColumnProps } from "@douyinfe/semi-ui/lib/es/table/interface";
import { apiClient } from "@/lib/api/client";
import { formatBeijingTime } from "@/lib/dateTime";
import { useCompactViewport } from "@/lib/hooks/useCompactViewport";
import { reportFilters } from "../report";
import type { DashboardQuery, DashboardRow } from "../types";

const statuses = {
  IN_PROGRESS: { label: "考试中", color: "blue" },
  PENDING_REVIEW: { label: "待批阅", color: "orange" },
  PASSED: { label: "已通过", color: "green" },
  FAILED: { label: "未通过", color: "red" },
} as const;

type Attempt = {
  trainingId: number;
  trainingName: string;
  examName: string;
  attemptId: number;
  attemptNo: number;
  latest: boolean;
  startedAt: string;
  submittedAt?: string | null;
  score?: number | null;
  totalScore: number;
  passScore?: number | null;
  examStatus: keyof typeof statuses;
  resultVisible: boolean;
};

type HistoryPage = { rows: Attempt[]; total: number; page: number; pageSize: number };

const historyColumns = (compact: boolean): ColumnProps<Attempt>[] => [
  { title: "培训名称", dataIndex: "trainingName", width: 180 },
  { title: "考试名称", dataIndex: "examName", width: 155 },
  {
    title: "考试次数", width: 130, render: (_, item) => (
      <Space><span>第 {item.attemptNo} 次</span>{item.latest && <Tag color="blue">最新</Tag>}</Space>
    ),
  },
  { title: "开始时间", width: 158, render: (_, item) => formatBeijingTime(item.startedAt) },
  { title: "交卷时间", width: 158, render: (_, item) => formatBeijingTime(item.submittedAt) },
  {
    title: "考试成绩", width: 112, render: (_, item) => item.score == null ? "—" : (
      <span className="whitespace-nowrap tabular-nums text-slate-500">
        <strong className={item.examStatus === "FAILED" ? "text-red-600" : "text-emerald-700"}>
          {item.score}
        </strong> / {item.totalScore}
      </span>
    ),
  },
  { title: "及格分", width: 82, render: (_, item) => item.passScore ?? "—" },
  {
    title: "考试状态", width: compact ? 100 : 146, fixed: "right", render: (_, item) => (
      <Space wrap>
        <Tag color={statuses[item.examStatus].color}>{statuses[item.examStatus].label}</Tag>
        {!item.resultVisible && item.score != null && <Tag color="grey">未公布</Tag>}
      </Space>
    ),
  },
];

export function ExamHistoryModal({ row, query, onClose }: {
  row: DashboardRow;
  query: DashboardQuery;
  onClose: () => void;
}) {
  const compact = useCompactViewport();
  const columns = historyColumns(compact);
  const [params, setParams] = useState(() => ({
    ...reportFilters(query), employeeId: row.employeeId, page: 1, pageSize: 10,
  }));
  const [data, setData] = useState<HistoryPage>();
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    setLoading(true);
    setError("");
    apiClient.get<HistoryPage>("/management/dashboard/exam-history", params, { signal })
      .then((value) => { if (!signal.aborted) setData(value); })
      .catch((e) => {
        if (!signal.aborted) setError(e instanceof Error ? e.message : "考试记录加载失败");
      })
      .finally(() => { if (!signal.aborted) setLoading(false); });
    return () => controller.abort();
  }, [params]);

  return (
    <Modal
      visible
      title={row.name + " · 考试记录"}
      width="min(1200px, calc(100vw - 24px))"
      style={{ top: 24 }}
      bodyStyle={{ maxHeight: "calc(100vh - 180px)", overflowY: "auto" }}
      onCancel={onClose}
      footer={<Button onClick={onClose}>关闭</Button>}
    >
      {error ? (
        <div className="space-y-3">
          <Banner type="danger" description={error} closeIcon={null} />
          <Button onClick={() => setParams({ ...params })}>重试</Button>
        </div>
      ) : (
        <Table<Attempt>
          columns={columns}
          rowKey={(item) => item?.trainingId + "-" + item?.attemptId}
          dataSource={data?.rows ?? []}
          empty="暂无考试记录"
          loading={loading}
          scroll={{ x: `max(100%, ${columns.reduce((sum, column) => sum + Number(column.width), 0)}px)` }}
          pagination={{
            total: data?.total ?? 0,
            currentPage: data?.page ?? 1,
            pageSize: data?.pageSize ?? params.pageSize,
            showSizeChanger: !compact,
            pageSizeOpts: [10, 20, 50],
            // 切换每页条数时由这里回到首页，避免 Semi 再按旧页首条记录换算页码。
            preventPageChangeOnPageSizeChange: true,
            onPageChange: (page) => setParams(previous => ({ ...previous, page })),
            onPageSizeChange: (pageSize) => setParams(previous => ({ ...previous, page: 1, pageSize })),
          }}
        />
      )}
    </Modal>
  );
}
