import { IconAlertCircle, IconInbox } from "@douyinfe/semi-icons";
import { Button, Pagination, Spin } from "@douyinfe/semi-ui";
import { formatBeijingTime } from "@/lib/dateTime";
import type { NotificationPage } from "./api";

type Props = {
  data?: NotificationPage;
  loading: boolean;
  error: string;
  marking: string | null;
  onRead: (id: string) => void;
  onReadAll: () => void;
  onPage: (page: number) => void;
  onRetry: () => void;
};

export function NotificationList({ data, loading, error, marking, onRead, onReadAll, onPage, onRetry }: Props) {
  const busy = loading || marking !== null;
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
        <Button className="ml-auto" theme="borderless" size="small" loading={marking === "all"}
          disabled={busy || !!error || !data?.unreadCount} onClick={onReadAll}>
          全部已读
        </Button>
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
              <li key={row.id}>
                <button type="button" disabled={busy || row.read} onClick={() => onRead(row.id)}
                  title={row.read ? undefined : "点击标为已读"}
                  className={`block w-full border-0 px-4 py-3 text-left leading-5 focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-blue-500 ${row.read
                    ? "cursor-default bg-white text-slate-600"
                    : "bg-blue-50/50 text-slate-900 enabled:cursor-pointer enabled:hover:bg-blue-50"}`}>
                  <span className="flex items-center justify-between gap-2">
                    <span className={row.read ? "" : "font-semibold"}>共推送 {row.total} 条学员数据</span>
                    {marking === row.id ? <Spin size="small" /> : row.read
                      ? <span className="text-xs text-slate-500">已读</span>
                      : <span className="inline-flex items-center gap-1.5 text-xs text-blue-700">
                          <span className="h-1.5 w-1.5 rounded-full bg-blue-600" />未读
                        </span>}
                  </span>
                  <span className="mt-1 flex flex-wrap gap-x-3 text-xs leading-5 text-slate-600">
                    {row.created > 0 && <span>新增 {row.created}</span>}
                    {row.unchanged > 0 && <span>已存在 {row.unchanged}</span>}
                    {row.updated > 0 && <span>更新 {row.updated}</span>}
                    {row.failed > 0 && <span className="font-semibold text-red-600">失败 {row.failed}</span>}
                  </span>
                  <span className="mt-1 flex flex-wrap justify-between gap-x-3 text-xs leading-5 text-slate-500">
                    <time dateTime={row.pushedAt} title="北京时间">{formatBeijingTime(row.pushedAt)}</time>
                    <span className="break-all">批次号 {row.batchCode}</span>
                  </span>
                </button>
              </li>
            ))}
          </ul>
        )}
      </div>

      {data && !error && data.total > data.pageSize && (
        <div className="flex shrink-0 items-center justify-between border-t border-slate-100 px-4 py-2">
          <span className="flex items-center gap-2 text-xs text-slate-500">
            共 {data.total} 批{loading && <Spin size="small" />}
          </span>
          <Pagination size="small" disabled={busy} currentPage={data.page} total={data.total}
            pageSize={data.pageSize} onPageChange={onPage} />
        </div>
      )}
    </section>
  );
}
