import { apiClient } from "@/lib/api/client";

type DailySummary = {
  pushedAt: string;
  total: number;
  created: number;
  updated: number;
  unchanged: number;
  failed: number;
};

type Unread = { unreadCount: 0 | 1 };
export type TodayNotification = Unread & {
  summary: DailySummary | null;
  unreadIds: readonly string[];
};

const path = "/management/notifications/today";

export function getUnreadCount(signal: AbortSignal) {
  return apiClient.get<Unread>(`${path}/unread-count`, undefined, { signal, timeout: 10000 });
}

export function getTodayNotification(signal: AbortSignal) {
  return apiClient.get<TodayNotification>(path, undefined, { signal, timeout: 10000 });
}

export function markNotificationsRead(ids: readonly string[], signal: AbortSignal) {
  return apiClient.post<Unread>(`${path}/read`, { ids }, { signal, timeout: 10000 });
}
