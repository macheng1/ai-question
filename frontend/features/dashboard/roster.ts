import type { RosterScope } from "@/lib/api/mailJobs";
import type { DashboardQuery, DashboardRow, DashboardTab } from "./types";

export function rosterScope({ tab, status }: DashboardQuery): RosterScope | undefined {
  if (tab === "pendingPeople") return "incomplete";
  if (tab === "failedExams" || tab === "incomplete") return tab;
  if (tab === "learners" && status === "OVERDUE") return "overdue";
}

export function pendingStatusFilter({ tab, status }: DashboardQuery) {
  return tab === "pendingPeople" && (status === "NOT_STARTED" || status === "IN_PROGRESS")
    ? { pendingLearnerStatus: status } as const : {};
}

// Record keys are trainingId-employeeId. One learner can have several selected trainings.
export function selectedLearnerCount(records: string[]) {
  return new Set(records.map(key => key.split("-")[1])).size;
}

export type LearnerNotificationResult = {
  sent: number;
  missingEmail: number;
  failed: number;
  unknown: number;
  skippedUnpublished?: number;
  unsentKeys: string[];
  failures: { employeeId: number; name: string; reason: string }[];
};

export function notificationSummary(result: LearnerNotificationResult) {
  const { sent, missingEmail, failed, unknown, skippedUnpublished = 0 } = result;
  const details = [
    missingEmail && `缺少有效邮箱 ${missingEmail} 人`,
    failed && `发送失败 ${failed} 人`,
    unknown && `结果待确认 ${unknown} 人，请先核对收件情况`,
    skippedUnpublished && `已跳过 ${skippedUnpublished} 条成绩未公布的记录`,
  ].filter(Boolean);
  if (!details.length) return { level: "success", message: `发送成功，已通知 ${sent} 名学员` } as const;
  return { level: "warning", message: [`已通知 ${sent} 人`, ...details].join("，") } as const;
}

// 每人一行的名单仍用「培训-学员」键发送，保留筛选范围内每场符合条件的培训。
export function rowKeys(tab: DashboardTab, row: DashboardRow): string[] {
  if (tab === "trainings") return [String(row.id)];
  if (tab === "people") return [String(row.employeeId)];
  if (tab === "failedExams" && row.failedExamDetails) {
    if (row.employeeId == null) return [];
    return row.failedExamDetails.map(item => `${item.trainingId}-${row.employeeId}`);
  }
  if (tab === "pendingPeople") {
    if (row.employeeId == null) return [];
    return (row.pendingTrainingIds ?? []).map(id => `${id}-${row.employeeId}`);
  }
  return [`${row.trainingId}-${row.employeeId}`];
}

export function toggleKeys(selected: string[], keys: string[], checked: boolean): string[] {
  if (checked) return [...new Set([...selected, ...keys])];
  const remove = new Set(keys);
  return selected.filter(key => !remove.has(key));
}

export function toggleRowKeys(tab: DashboardTab, selected: string[], row: DashboardRow, checked: boolean): string[] {
  if (tab !== "pendingPeople" && !(tab === "failedExams" && row.failedExamDetails))
    return toggleKeys(selected, rowKeys(tab, row), checked);
  if (row.employeeId == null) return selected;
  // 翻页期间名单可能变化。按学员清除全部旧键，重新勾选时只加入当前场次。
  const suffix = `-${row.employeeId}`;
  const others = selected.filter(key => !key.endsWith(suffix));
  return checked ? toggleKeys(others, rowKeys(tab, row), true) : others;
}

export function selectedSummaryIds(tab: DashboardTab, keys: string[]) {
  return tab === "pendingPeople"
    ? [...new Set(keys.map(key => Number(key.split("-")[1])))]
    : keys.map(Number);
}
