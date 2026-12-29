import { Button, Tag } from "@douyinfe/semi-ui";
import type { ColumnProps } from "@douyinfe/semi-ui/lib/es/table/interface";
import { effectiveDateHint, formatEffectiveDate } from "@/lib/dateTime";
import type { DashboardRow, DashboardStatus } from "../types";
import { StatHint } from "./StatHint";

export const effectiveDateColumn: ColumnProps<DashboardRow> = {
  title: <span className="inline-flex items-center">预计入职时间<StatHint label="预计入职时间" text={effectiveDateHint} /></span>,
  width: 160, dataIndex: "effectiveDate", render: formatEffectiveDate,
};

const trainingStates = {
  NOT_STARTED: "未开始",
  IN_PROGRESS: "进行中",
  ENDED: "已结束",
};

function trainingStatus(row: DashboardRow) {
  return row.trainingStatus
    ? <Tag color={row.trainingStatus === "IN_PROGRESS" ? "blue" : "grey"}>{trainingStates[row.trainingStatus]}</Tag>
    : "—";
}

export function trainingColumns(compact: boolean, open?: (id: number, status: DashboardStatus) => void): ColumnProps<DashboardRow>[] {
  function count(title: string, shortTitle: string, key: "assigned" | "completed" | "pending", status: DashboardStatus): ColumnProps<DashboardRow> {
    return {
      title: compact ? shortTitle : title, width: compact ? 60 : key === "assigned" ? 110 : 136,
      fixed: "right", align: "center",
      render: (_, row) => !row[key] || !row.id ? <span className="text-slate-400">0</span> : (
        <Button theme="borderless" className="max-md:w-full max-md:!px-1" aria-label={`${row.name} · ${title} ${row[key]}`}
          onClick={() => open?.(row.id!, status)}>{row[key]}</Button>
      ),
    };
  }
  const identity: ColumnProps<DashboardRow>[] = compact ? [
    { title: "培训名称", width: 110, render: (_, row) => (
      <div className="flex flex-col items-start gap-1">
        <span className="break-all">{row.name}</span>
        {trainingStatus(row)}
      </div>
    ) },
  ] : [
    { title: "培训名称", dataIndex: "name", width: 270 },
    { title: "培训状态", width: 120, render: (_, row) => trainingStatus(row) },
  ];
  return [
    ...identity,
    count("培训人数", "总人数", "assigned", "ALL"),
    count("已完成培训人数", "已完成", "completed", "COMPLETED"),
    count("未完成培训人数", "未完成", "pending", "PENDING"),
  ];
}

export function peopleColumns(compact: boolean, open?: (row: DashboardRow) => void): ColumnProps<DashboardRow>[] {
  const identity: ColumnProps<DashboardRow>[] = [
    { title: "手机号", width: 135, render: (_, row) => row.phone || "—" },
    { title: "部门", width: 130, render: (_, row) => row.departmentName || "—" },
    { title: "邮箱", width: 180, render: (_, row) => <span className="break-all">{row.email || "—"}</span> },
    effectiveDateColumn,
  ];
  const details: ColumnProps<DashboardRow> = {
    title: "详情", width: compact ? 92 : 106, fixed: "right",
    render: (_, row) => <Button theme="borderless" aria-label={`查看${row.name}的学习日志`}
      onClick={() => open?.(row)}>学习日志</Button>,
  };
  const counts: ColumnProps<DashboardRow>[] = [
    { title: compact ? "应参加" : "应参与培训数", dataIndex: "assigned", width: compact ? 82 : 116 },
    { title: compact ? "已完成" : "已完成培训数", dataIndex: "completed", width: compact ? 82 : 116 },
    { title: compact ? "进行中" : "正在进行培训数", dataIndex: "inProgress", width: compact ? 82 : 130 },
    { title: compact ? "待完成" : "待完成培训数", dataIndex: "pending", width: compact ? 82 : 116 },
  ];
  const status: ColumnProps<DashboardRow> = {
    title: "培训状态", width: 100, fixed: compact ? undefined : "right",
    render: (_, row) => row.status === "COMPLETED"
      ? <Tag color="green">已完成</Tag> : row.status === "IN_PROGRESS"
      ? <Tag color="blue">进行中</Tag> : <Tag color="grey">未开始</Tag>,
  };
  return [
    { title: "姓名", dataIndex: "name", width: 115, fixed: compact ? undefined : "left" },
    ...(compact ? [...counts, status, ...identity] : [...identity, ...counts, status]),
    details,
  ];
}
