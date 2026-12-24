"use client";

import { IconBellStroked } from "@douyinfe/semi-icons";
import { Popover } from "@douyinfe/semi-ui";
import { useEffect, useRef, useState, useSyncExternalStore } from "react";
import { useAuthStore } from "@/features/auth/store";
import { TOKEN_KEY } from "@/lib/api/http";
import { getNotifications, getUnreadCount, getUnreadSnapshot, markNotificationsRead, type NotificationPage, type ReadTarget } from "./api";
import { NotificationList } from "./NotificationList";
import { pollWhenVisible } from "./polling";

function onSessionChange(refresh: () => void) {
  window.addEventListener("storage", refresh);
  return () => window.removeEventListener("storage", refresh);
}

// 写入可能已成功但响应丢失。只核对原批次，后来收到的通知仍保持未读。
async function readConfirmed(list: NotificationPage, target: ReadTarget, signal: AbortSignal) {
  if (!list.unreadCount) return true;
  const original = new Set(target.ids);
  const stillUnread = (id: string) => original.has(id);
  const day = list.rows.find(row => row.date === target.date);
  if (day) return !day.unreadIds.some(stillUnread);

  // 全部已读或目标日期移出当前页时，仅在本页不足以判断时查询跨页记录。
  const visible = list.rows.flatMap(row => row.unreadIds);
  if (visible.some(stillUnread)) return false;
  if (visible.length === list.unreadBatchCount) return true;
  const { ids } = await getUnreadSnapshot(signal);
  return !ids.some(stillUnread);
}

// 其他标签页退出或切换管理员后，旧页面不能继续用新凭证读写通知。
export function NotificationBell() {
  const token = useAuthStore(state => state.accessToken);
  const current = useSyncExternalStore(onSessionChange, () => localStorage.getItem(TOKEN_KEY), () => null);
  return token && current === token ? <Bell /> : null;
}

function Bell() {
  const [unread, setUnread] = useState<number>();
  const [page, setPage] = useState<number | null>(null);
  const [data, setData] = useState<NotificationPage>();
  const [loading, setLoading] = useState(false);
  const [loadError, setLoadError] = useState("");
  const [marking, setMarking] = useState<string | null>(null);
  const [failedRead, setFailedRead] = useState<ReadTarget | null>(null);
  const activeRead = useRef<AbortController | null>(null);
  const initial = unread === undefined;

  useEffect(() => () => activeRead.current?.abort(), []);

  // 新增批次和已读可能抵消，展开时直接刷新当前页，收起时只轮询角标。
  useEffect(() => {
    if (marking) return;
    return pollWhenVisible(async signal => {
      if (page === null) {
        const result = await getUnreadCount(signal);
        if (!signal.aborted) setUnread(result.unreadCount);
        return;
      }
      try {
        const list = await getNotifications(page, signal);
        if (signal.aborted) return;
        const confirmed = failedRead && await readConfirmed(list, failedRead, signal);
        if (signal.aborted) return;
        setPage(list.page);
        setData(list);
        setUnread(list.unreadCount);
        if (confirmed) setFailedRead(null);
        setLoadError("");
      } catch {
        if (!signal.aborted && loading) setLoadError("通知加载失败，请重试");
      } finally {
        if (!signal.aborted) setLoading(false);
      }
    }, initial || loading);
  }, [page, loading, initial, marking, failedRead]);

  function showPage(next: number | null) {
    setLoadError("");
    setFailedRead(null);
    setLoading(next !== null);
    if (next === null) {
      activeRead.current?.abort();
      activeRead.current = null;
      setMarking(null);
      setData(undefined);
    }
    setPage(next);
  }

  async function markRead(target?: ReadTarget) {
    if (activeRead.current || loading) return;
    const request = new AbortController();
    activeRead.current = request;
    const { signal } = request;
    setFailedRead(null);
    setMarking(target?.date ?? "all");
    try {
      // 仅首次点击「全部已读」获取跨页快照，写入失败后按原 ID 集合重试。
      if (target === undefined) {
        const { batchCount, ids } = await getUnreadSnapshot(signal);
        if (signal.aborted) return;
        const pending = new Set(ids);
        // 新增终态批次会增加总批次数，即使另一页同时有人已读，未读数量刚好不变。
        if (!data || !ids.length || data.batchCount !== batchCount || data.unreadBatchCount !== pending.size
            || data.rows.some(row => row.unreadIds.some(id => !pending.has(id)))) {
          setLoadError("未读通知已变化，请刷新后重新操作");
          return;
        }
        target = { ids };
      }
      const result = await markNotificationsRead(target, signal);
      if (signal.aborted) return;
      setUnread(result.unreadCount);
      setLoading(true);
    } catch {
      if (signal.aborted) return;
      if (target === undefined) {
        setLoadError("获取未读批次失败，请刷新后重新操作");
      } else {
        setFailedRead(target);
        setLoading(true);
      }
    } finally {
      if (!signal.aborted) {
        activeRead.current = null;
        setMarking(null);
      }
    }
  }

  return (
    <Popover
      trigger="custom"
      position="bottomRight"
      margin={12}
      visible={page !== null}
      onClickOutSide={() => showPage(null)}
      onEscKeyDown={() => showPage(null)}
      content={
        <NotificationList data={data} loading={loading} marking={marking}
          error={failedRead && !loading ? "标记已读失败，请重试" : loadError}
          onPage={showPage} onRead={markRead} onReadAll={() => markRead()}
          onRetry={() => failedRead ? markRead(failedRead) : showPage(page)} />
      }
    >
      <button type="button" aria-label={initial ? "HR 推送通知" : `HR 推送通知，${unread} 条未读`}
        aria-haspopup="dialog" aria-expanded={page !== null} onClick={() => showPage(page === null ? 1 : null)}
        title="HR 推送通知"
        className="relative inline-flex h-9 w-9 cursor-pointer items-center justify-center rounded border-0 bg-transparent text-blue-600 hover:bg-blue-50 focus-visible:outline-2 focus-visible:outline-blue-600">
        <IconBellStroked size="large" aria-hidden="true" />
        {unread !== undefined && unread > 0 && (
          <span aria-hidden="true" className="absolute -right-1 -top-0.5 min-w-4 rounded-full bg-red-600 px-1 text-center text-xs font-semibold leading-4 text-white">
            {unread > 99 ? "99+" : unread}
          </span>
        )}
      </button>
    </Popover>
  );
}
