"use client";

import { IconBellStroked } from "@douyinfe/semi-icons";
import { Popover } from "@douyinfe/semi-ui";
import { useEffect, useRef, useState, useSyncExternalStore } from "react";
import { useAuthStore } from "@/features/auth/store";
import { TOKEN_KEY } from "@/lib/api/http";
import { getTodayNotification, getUnreadCount, markNotificationsRead, type TodayNotification } from "./api";
import { NotificationList } from "./NotificationList";
import { pollWhenVisible } from "./polling";

function onSessionChange(refresh: () => void) {
  window.addEventListener("storage", refresh);
  return () => window.removeEventListener("storage", refresh);
}

// 其他标签页退出或切换管理员后，旧页面不能继续用新凭证读写通知。
export function NotificationBell() {
  const token = useAuthStore(state => state.accessToken);
  const current = useSyncExternalStore(onSessionChange, () => localStorage.getItem(TOKEN_KEY), () => null);
  return token && current === token ? <Bell /> : null;
}

function Bell() {
  const [unread, setUnread] = useState<number>();
  const [open, setOpen] = useState(false);
  const [data, setData] = useState<TodayNotification>();
  const [loading, setLoading] = useState(false);
  const [loadError, setLoadError] = useState("");
  const [marking, setMarking] = useState(false);
  const [failedRead, setFailedRead] = useState<readonly string[] | null>(null);
  const activeRead = useRef<AbortController | null>(null);
  const initial = unread === undefined;

  useEffect(() => () => activeRead.current?.abort(), []);

  // 同日新增推送时角标可能仍为 1，展开时直接刷新今日汇总，收起时只轮询角标。
  useEffect(() => {
    if (marking) return;
    return pollWhenVisible(async signal => {
      if (!open) {
        const result = await getUnreadCount(signal);
        if (!signal.aborted) setUnread(result.unreadCount);
        return;
      }
      try {
        const today = await getTodayNotification(signal);
        if (signal.aborted) return;
        setData(today);
        setUnread(today.unreadCount);
        if (failedRead) {
          const pending = new Set(today.unreadIds);
          if (!failedRead.some(id => pending.has(id))) setFailedRead(null);
        }
        setLoadError("");
      } catch {
        if (!signal.aborted && loading) setLoadError("通知加载失败，请重试");
      } finally {
        if (!signal.aborted) setLoading(false);
      }
    }, initial || loading);
  }, [open, loading, initial, marking, failedRead]);

  function showNotification(visible: boolean) {
    setLoadError("");
    setFailedRead(null);
    setLoading(visible);
    if (!visible) {
      activeRead.current?.abort();
      activeRead.current = null;
      setMarking(false);
      setData(undefined);
    }
    setOpen(visible);
  }

  async function markRead() {
    // 只标记这次展示过的批次。即使响应丢失，也仅重试同一组 ID。
    const ids = failedRead ?? data?.unreadIds;
    if (activeRead.current || loading || !ids?.length) return;
    const request = new AbortController();
    activeRead.current = request;
    const { signal } = request;
    setMarking(true);
    try {
      const result = await markNotificationsRead(ids, signal);
      if (signal.aborted) return;
      setFailedRead(null);
      setUnread(result.unreadCount);
      setLoading(true);
    } catch {
      if (!signal.aborted) setFailedRead(ids);
    } finally {
      if (!signal.aborted) {
        activeRead.current = null;
        setMarking(false);
      }
    }
  }

  return (
    <Popover
      trigger="custom"
      position="bottomRight"
      margin={12}
      visible={open}
      onClickOutSide={() => showNotification(false)}
      onEscKeyDown={() => showNotification(false)}
      content={
        <NotificationList data={data} loading={loading} marking={marking}
          error={failedRead ? "标记已读失败，请重试" : loadError}
          onRead={markRead}
          onRetry={() => failedRead ? markRead() : showNotification(true)} />
      }
    >
      <button type="button" aria-label={initial ? "HR 推送通知" : `HR 推送通知，${unread} 条未读`}
        aria-haspopup="dialog" aria-expanded={open} onClick={() => showNotification(!open)}
        title="HR 推送通知"
        className="relative inline-flex h-9 w-9 cursor-pointer items-center justify-center rounded border-0 bg-transparent text-blue-600 hover:bg-blue-50 focus-visible:outline-2 focus-visible:outline-blue-600">
        <IconBellStroked size="large" aria-hidden="true" />
        {unread !== undefined && unread > 0 && (
          <span aria-hidden="true" className="absolute -right-1 -top-0.5 min-w-4 rounded-full bg-red-600 px-1 text-center text-xs font-semibold leading-4 text-white">
            {unread}
          </span>
        )}
      </button>
    </Popover>
  );
}
