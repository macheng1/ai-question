import { Toast } from "@douyinfe/semi-ui";
import { apiClient } from "./client";
import { createTraceId } from "./trace";

export type RosterScope = "incomplete" | "overdue" | "failedExams";

type Command =
  | { kind: "TRAINING"; trainingId: number; reminder: { requestId: string; employeeIds: number[] } }
  | { kind: "NOTIFY" | "FORWARD"; scope: RosterScope; selection: {
      records: string[]; recipients?: string[]; inviteStart?: string; inviteEnd?: string;
      effectiveStart?: string; effectiveEnd?: string;
      pendingLearnerStatus?: "NOT_STARTED" | "IN_PROGRESS";
    } };
type Job<T> = { state: "QUEUED" | "RUNNING" | "DONE" | "FAILED" | "UNKNOWN"; result?: T; error?: string };

export function mailRequestId() {
  return createTraceId().replace(/^(.{8})(.{4})(.{4})(.{4})(.{12})$/, "$1-$2-$3-$4-$5");
}

// Keep only request IDs in storage. On an interrupted poll, the same selection resumes its task.
function taskKey(command: Command) {
  const parts: unknown[] = command.kind === "TRAINING"
    ? [command.kind, command.trainingId, [...new Set(command.reminder.employeeIds)].sort()]
    : [command.kind, command.scope, [...new Set(command.selection.records)].sort(),
       [...new Set(command.selection.recipients?.map(email => email.trim().toLowerCase()))].sort()];
  // 仅未完成名单附件展示筛选范围内的最近推送时间。未筛日期时沿用原任务键。
  if (command.kind === "FORWARD" && command.scope === "incomplete") {
    const { inviteStart, inviteEnd } = command.selection;
    if (inviteStart || inviteEnd) parts.push(inviteStart || "", inviteEnd || "");
  }
  const data = JSON.stringify(parts);
  let a = 5381, b = 0;
  for (let i = 0; i < data.length; i++) {
    a = Math.imul(a, 33) ^ data.charCodeAt(i);
    b = Math.imul(b, 31) + data.charCodeAt(i) | 0;
  }
  return `mail-job:${a}:${b}`;
}

export async function sendMailJob<T>(command: Command, keepResult?: (result: T) => boolean): Promise<T> {
  const key = taskKey(command);
  const previous = sessionStorage.getItem(key);
  const id = previous || (command.kind === "TRAINING" ? command.reminder.requestId : mailRequestId());
  const url = `/management/mail-jobs/${id}`;
  sessionStorage.setItem(key, id);
  let job: Job<T>;
  try {
    job = previous ? await apiClient.get<Job<T>>(url) : await apiClient.post<Job<T>>(url, command);
  } catch (error) {
    if (error instanceof Error && "status" in error && [400, 403, 404].includes(Number(error.status))) {
      sessionStorage.removeItem(key);
      throw error;
    }
    throw new Error("邮件任务状态未确认，请保持原选择再次查询，避免重复发送");
  }
  if (job.state === "QUEUED" || job.state === "RUNNING")
    Toast.info("邮件任务已提交，正在后台发送，可继续其他操作");
  let failures = 0;
  for (let poll = 0; job.state === "QUEUED" || job.state === "RUNNING"; poll++) {
    await new Promise(resolve => setTimeout(resolve, Math.min(1000 + poll * 250, 5000)));
    try {
      job = await apiClient.get<Job<T>>(url);
      failures = 0;
    } catch {
      if (++failures >= 3) throw new Error("暂时无法查询结果，请保持原选择再次查询，避免重复发送");
    }
  }
  const retain = job.state === "UNKNOWN" ||
    (job.state === "DONE" && job.result != null && keepResult?.(job.result));
  if (!retain && sessionStorage.getItem(key) === id) sessionStorage.removeItem(key);
  if (job.state !== "DONE" || job.result == null) throw new Error(job.error || "请核对邮件任务结果");
  return job.result;
}
