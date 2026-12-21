import type { RosterScope } from "@/lib/api/mailJobs";
import type { DashboardQuery } from "./types";

export function rosterScope({ tab, status }: DashboardQuery): RosterScope | undefined {
  if (tab === "failedExams" || tab === "incomplete") return tab;
  if (tab === "learners" && status === "OVERDUE") return "overdue";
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
