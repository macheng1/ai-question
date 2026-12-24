import { IconAlertCircle, IconInbox } from "@douyinfe/semi-icons";
import { Button, Pagination, Spin } from "@douyinfe/semi-ui";
import type { DailyNotification, NotificationPage, ReadTarget } from "./api";

const beijingTime = new Intl.DateTimeFormat("zh-CN", {
  timeZone: "Asia/Shanghai", hour: "2-digit", minute: "2-digit", second: "2-digit", hour12: false,
});

type Props = {
  data?: NotificationPage;
  loading: boolean;
  error: string;
  marking: string | null;
  onRead: (target: ReadTarget) => void;
  onReadAll: () => void;
  onPage: (page: number) => void;
  onRetry: () => void;
};

export function NotificationList({ data, loading, error, marking, onRead, onReadAll, onPage, onRetry }: Props) {
  const busy = loading || !!marking;
  return (
    <section
      aria-label="HR 推送通知"
      aria-busy={busy}
      className="flex flex-col overflow-hidden rounded-lg bg-white text-left text-sm leading-5 text-slate-800"
      style={{ width: "min(390px, calc(100vw - 24px))", maxHeight: "min(560px, calc(100dvh - 112px))" }}
    >
      <div className="flex shrink-0 flex-wrap items-center gap-2 border-b border-slate-100 px-4 py-3">
        <h2 className="m-0 text-base font-semibold text-slate-900">HR 推送通知</h2>
        {data && (
          <span aria-live="polite" className={`rounded-full px-2 text-xs leading-5 ${data.unreadCount ? "bg-blue-50 text-blue-700" : "bg-slate-100 text-slate-500"}`}>
            {data.unreadCount} 条未读
          </span>
        )}
        {!!data?.rows.length && (
          <Button className="ml-auto" theme="borderless" size="small" loading={marking === "all"}
            disabled={busy || !!error || !data.unreadCount} onClick={onReadAll}>
            全部已读
          </Button>
        )}
      </div>

      <div key={data?.page} className="min-h-0 overflow-y-auto overscroll-contain">
        {error ? (
          <div role="alert" className="flex flex-col items-center gap-2 px-5 py-7 text-center">
            <IconAlertCircle size="large" className="text-red-600" aria-hidden="true" />
            <span className="max-w-full break-words text-slate-600">{error}</span>
            <Button size="small" disabled={busy} onClick={onRetry}>重试</Button>
          </div>
        ) : loading && !data?.rows.length ? (
          <div role="status" className="flex items-center justify-center gap-2 py-10 text-slate-500">
            <Spin size="small" />正在加载通知…
          </div>
        ) : !data?.rows.length ? (
          <div className="flex flex-col items-center gap-2 py-10 text-slate-500">
            <IconInbox size="extra-large" aria-hidden="true" />暂无 HR 推送通知
          </div>
        ) : (
          <ul className="m-0 list-none divide-y divide-slate-100 p-0">
            {data.rows.map(row => (
              <DayRow key={row.date} row={row} today={data.today} busy={busy}
                marking={marking === row.date} onRead={onRead} />
            ))}
          </ul>
        )}
      </div>

      {data && !error && data.total > data.pageSize && (
        <div className="flex shrink-0 items-center justify-between border-t border-slate-100 px-4 py-2">
          <span className="flex items-center gap-2 text-xs text-slate-500">
            共 {data.total} 天{loading && <Spin size="small" />}
          </span>
          <Pagination size="small" disabled={busy} currentPage={data.page} total={data.total}
            pageSize={data.pageSize} onPageChange={onPage} />
        </div>
      )}
    </section>
  );
}

type DayProps = {
  row: DailyNotification;
  today: string;
  busy: boolean;
  marking: boolean;
  onRead: Props["onRead"];
};

function DayRow({ row, today, busy, marking, onRead }: DayProps) {
  const { date, summary, unreadIds } = row;
  const unread = unreadIds.length > 0;
  const succeeded = summary.total - summary.failed;
  const pushedAt = Date.parse(summary.pushedAt);

  return (
    <li>
      <button type="button" disabled={busy || !unread} onClick={() => onRead({ date, ids: unreadIds })}
        title={unread ? "点击标为已读" : undefined}
        className={`block w-full border-0 px-4 py-3 text-left leading-5 tabular-nums focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-blue-500 max-[360px]:px-3 ${unread
          ? "bg-blue-50/50 text-slate-900 enabled:cursor-pointer enabled:hover:bg-blue-50"
          : "cursor-default bg-white text-slate-700"}`}>
        <span className="flex items-start justify-between gap-2">
          <span className={`flex flex-wrap items-baseline gap-x-3 ${unread ? "font-semibold" : "font-medium"}`}>
            <time dateTime={date} className="whitespace-nowrap">{date === today ? "今天" : date.replaceAll("-", "/")}</time>
            <span>共推送 {summary.total} 条学员数据</span>
          </span>
          {marking ? <Spin size="small" /> : unread
            ? <span className="shrink-0 text-xs leading-5 text-blue-700">标为已读</span>
            : <span className="shrink-0 text-xs leading-5 text-slate-500">已读</span>}
        </span>
        <span className="mt-1.5 flex flex-wrap items-center gap-x-2 gap-y-1 text-xs leading-5 text-slate-500">
          <span className="flex flex-wrap gap-x-4">
            <span className={`inline-flex items-center gap-1.5 whitespace-nowrap ${succeeded > 0 ? "text-emerald-700" : ""}`}>
              <span aria-hidden="true" className="h-1.5 w-1.5 rounded-full bg-current" />
              成功 {succeeded} 条
            </span>
            <span className={`inline-flex items-center gap-1.5 whitespace-nowrap ${summary.failed > 0 ? "font-semibold text-red-600" : ""}`}>
              <span aria-hidden="true" className="h-1.5 w-1.5 rounded-full bg-current" />
              失败 {summary.failed} 条
            </span>
          </span>
          <span className="ml-auto whitespace-nowrap">
            最近推送 <time dateTime={summary.pushedAt} title="北京时间">{Number.isFinite(pushedAt) ? beijingTime.format(pushedAt) : "—"}</time>
          </span>
        </span>
      </button>
    </li>
  );
}
