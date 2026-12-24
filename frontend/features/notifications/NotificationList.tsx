import { IconAlertCircle, IconInbox } from "@douyinfe/semi-icons";
import { Button, Spin } from "@douyinfe/semi-ui";
import { formatBeijingTime } from "@/lib/dateTime";
import type { TodayNotification } from "./api";

type Props = {
  data?: TodayNotification;
  loading: boolean;
  error: string;
  marking: boolean;
  onRead: () => void;
  onRetry: () => void;
};

export function NotificationList({ data, loading, error, marking, onRead, onRetry }: Props) {
  const busy = loading || marking;
  const row = data?.summary;
  const unread = !!data?.unreadCount;
  return (
    <section
      aria-label="HR 推送通知"
      aria-busy={busy}
      className="flex flex-col overflow-hidden rounded-lg bg-white text-left text-sm leading-5 text-slate-800"
      style={{ width: "min(390px, calc(100vw - 24px))", maxHeight: "calc(100dvh - 112px)" }}
    >
      <div className="flex shrink-0 flex-wrap items-center gap-2 border-b border-slate-100 px-4 py-3">
        <h2 className="m-0 text-base font-semibold text-slate-900">HR 推送通知</h2>
        {data && (
          <span aria-live="polite" className={`rounded-full px-2 text-xs leading-5 ${unread ? "bg-blue-50 text-blue-700" : "bg-slate-100 text-slate-500"}`}>
            {data.unreadCount} 条未读
          </span>
        )}
      </div>

      <div className="min-h-0 overflow-y-auto overscroll-contain">
        {error ? (
          <div role="alert" className="flex flex-col items-center gap-2 px-5 py-7 text-center">
            <IconAlertCircle size="large" className="text-red-600" aria-hidden="true" />
            <span className="max-w-full break-words text-slate-600">{error}</span>
            <Button size="small" disabled={busy} onClick={onRetry}>重试</Button>
          </div>
        ) : loading && !row ? (
          <div role="status" className="flex items-center justify-center gap-2 py-10 text-slate-500">
            <Spin size="small" />正在加载通知…
          </div>
        ) : !row ? (
          <div className="flex flex-col items-center gap-2 py-10 text-slate-500">
            <IconInbox size="extra-large" aria-hidden="true" />今日暂无 HR 推送通知
          </div>
        ) : (
          <button type="button" disabled={busy || !unread} onClick={onRead}
            className={`block w-full border-0 px-4 py-3 text-left leading-5 focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-blue-500 ${unread
              ? "bg-blue-50/50 text-slate-900 enabled:cursor-pointer enabled:hover:bg-blue-50"
              : "cursor-default bg-white text-slate-600"}`}>
            <span className="flex items-center justify-between gap-2">
              <span className={unread ? "font-semibold" : ""}>今日共推送 {row.total} 条学员数据</span>
              {marking ? <Spin size="small" /> : unread
                ? <span className="shrink-0 text-xs text-blue-700">标为已读</span>
                : <span className="shrink-0 text-xs text-slate-500">已读</span>}
            </span>
            {row.failed > 0 && (
              <span className="mt-1 flex gap-3 text-xs leading-5">
                <span>成功 {row.total - row.failed} 条</span>
                <span className="font-semibold text-red-600">失败 {row.failed} 条</span>
              </span>
            )}
            <span className="mt-1 flex flex-wrap gap-x-3 text-xs leading-5 text-slate-600">
              {row.created > 0 && <span>新增 {row.created}</span>}
              {row.unchanged > 0 && <span>已存在 {row.unchanged}</span>}
              {row.updated > 0 && <span>更新 {row.updated}</span>}
            </span>
            <span className="mt-1 block text-xs leading-5 text-slate-500">
              最近推送 <time dateTime={row.pushedAt} title="北京时间">{formatBeijingTime(row.pushedAt)}</time>
            </span>
          </button>
        )}
      </div>
    </section>
  );
}
