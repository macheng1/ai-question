import { apiClient } from "@/lib/api/client";

export type NotificationRow = {
  id: string;
  batchCode: string;
  pushedAt: string;
  total: number;
  created: number;
  updated: number;
  unchanged: number;
  failed: number;
  status: "COMPLETED" | "PARTIAL" | "FAILED";
  read: boolean;
};

type Unread = { unreadCount: number };
export type NotificationPage = Unread & {
  rows: NotificationRow[];
  total: number;
  page: number;
  pageSize: number;
};

const path = "/management/notifications";

export function getUnreadCount(signal: AbortSignal) {
  return apiClient.get<Unread>(`${path}/unread-count`, undefined, { signal, timeout: 10000 });
}

export function getNotifications(page: number, signal: AbortSignal) {
  return apiClient.get<NotificationPage>(path, { page, pageSize: 10 }, { signal, timeout: 10000 });
}

export function getUnreadIds(signal: AbortSignal) {
  return apiClient.get<string[]>(`${path}/unread-ids`, undefined, { signal, timeout: 10000 });
}

export type ReadTarget = string | readonly string[];

export function markNotificationsRead(target: ReadTarget, signal: AbortSignal) {
  const options = { signal, timeout: 10000 };
  return typeof target === "string"
    ? apiClient.post<Unread>(`${path}/${target}/read`, undefined, options)
    : apiClient.post<Unread>(`${path}/read-all`, { ids: target }, options);
}
