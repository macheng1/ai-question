import { apiClient } from "@/lib/api/client";

type DailySummary = {
  pushedAt: string;
  total: number;
  created: number;
  updated: number;
  unchanged: number;
  failed: number;
};

type Unread = { unreadCount: number };
export type DailyNotification = {
  date: string;
  summary: DailySummary;
  unreadIds: readonly string[];
};
export type NotificationPage = Unread & {
  today: string;
  rows: DailyNotification[];
  page: number;
  pageSize: number;
  total: number;
  batchCount: number;
  unreadBatchCount: number;
};

const path = "/management/notifications";

export function getUnreadCount(signal: AbortSignal) {
  return apiClient.get<Unread>(`${path}/daily/unread-count`, undefined, { signal, timeout: 10000 });
}

export function getNotifications(page: number, signal: AbortSignal) {
  return apiClient.get<NotificationPage>(`${path}/daily`, { page, pageSize: 10 }, { signal, timeout: 10000 });
}

export function getUnreadSnapshot(signal: AbortSignal) {
  return apiClient.get<{ batchCount: number; ids: readonly string[] }>(
    `${path}/daily/unread-ids`, undefined, { signal, timeout: 10000 },
  );
}

export type ReadTarget = { date?: string; ids: readonly string[] };

export function markNotificationsRead(target: ReadTarget, signal: AbortSignal) {
  return apiClient.post<Unread>(`${path}/daily/read`, target, { signal, timeout: 10000 });
}
