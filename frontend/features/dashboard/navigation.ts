import type { DashboardData, DashboardQuery, DashboardStatus, DashboardTab } from "./types";

export type DashboardPanel = "trainings" | "people" | "pendingPeople" | "failedExams";
export type DashboardView = "overview" | "logs" | "hours" | "incomplete" | DashboardPanel;

export type DetailTarget =
  | { kind: "completionRate" }
  | { kind: "learnerLog"; employeeId: number; name: string }
  | { kind: "learners"; status: DashboardStatus; trainingId?: number; departmentId?: number };

// 完成率卡片和图表都能打开已完成明细，只有卡片需要完整的汇总和状态筛选。
export function learnerDetail(query: DashboardQuery, target: DetailTarget) {
  const initial: DashboardQuery = { ...query, tab: "learners", status: "ALL", page: 1 };
  if (target.kind === "completionRate") initial.status = "COMPLETED";
  else if (target.kind === "learnerLog") initial.employeeId = target.employeeId;
  else {
    initial.status = target.status;
    if (target.trainingId != null) initial.trainingId = target.trainingId;
    if (target.departmentId != null) initial.departmentId = target.departmentId;
  }
  return { query: initial, target };
}

export const dashboardTabs = [
  { key: "overview", label: "数据总览" },
  { key: "logs", label: "学习日志" },
] as const;

export const detailTitles: Record<DashboardTab, string> = {
  trainings: "培训数量",
  people: "应完成人员清单",
  pendingPeople: "待完成人员清单",
  learners: "学员明细",
  learnerHours: "学时汇总 · 按学员",
  incomplete: "未完成人员清单",
  failedExams: "考试未通过人员清单",
  logs: "学习日志",
  exams: "考试明细",
};

export function tabForView(view: DashboardView): DashboardTab {
  return view === "overview" || view === "hours" ? "trainings" : view;
}

export function activePanel(view: DashboardView): DashboardPanel | undefined {
  if (view === "overview" || view === "logs" || view === "hours") return;
  return view === "incomplete" ? "pendingPeople" : view;
}

// 选中一名学员时，概览仍按人数统计，各场培训的数量放在该学员的汇总行。
export function metricCounts(overview: DashboardData["overview"], personal: boolean) {
  const byPerson = overview.assignedPeople != null;
  return {
    byPerson,
    unit: byPerson ? "人" : personal ? "场" : "人次",
    assigned: byPerson ? overview.assignedPeople : overview.assigned,
    pending: byPerson ? overview.pendingPeople : overview.assigned - overview.completed,
    notStarted: byPerson ? overview.notStartedPeople : overview.notStarted,
    inProgress: byPerson ? overview.inProgressPeople : overview.inProgress,
    failed: byPerson ? overview.failedPeople : overview.failedExams,
  };
}

export function viewForScope(view: DashboardView, personal: boolean, supportsPeople: boolean): DashboardView {
  if (view === "logs" || view === "hours") return view;
  if (supportsPeople) return personal ? "people" : view;
  if (view === "people") return "overview";
  if (view === "pendingPeople") return "incomplete";
  return view;
}

// 前后端分批发布时，旧接口只能打开原有人次明细，不能把人次当成人数。
export function panelTarget(next: DashboardPanel, active: DashboardPanel | undefined,
  overview: DashboardData["overview"]): DashboardView | "learners" {
  if (active === next) return "overview";
  if (overview.assignedPeople == null) {
    if (next === "trainings") return "hours";
    if (next === "people") return "learners";
    if (next === "pendingPeople") return "incomplete";
  }
  return next;
}
