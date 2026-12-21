// 从上次请求结束后计时，隐藏页面和卸载组件时取消在途请求。
export function pollWhenVisible(refresh: (signal: AbortSignal) => Promise<void>, immediate = true) {
  let timer: number | undefined;
  let current: AbortController | undefined;

  function stop() {
    window.clearTimeout(timer);
    current?.abort();
  }

  function schedule() {
    timer = window.setTimeout(tick, 60_000);
  }

  async function tick() {
    stop();
    if (document.hidden) return;
    const request = new AbortController();
    current = request;
    try {
      await refresh(request.signal);
    } catch {
      // 后台刷新失败保留原角标，下次自动重试。
    } finally {
      if (!request.signal.aborted) schedule();
    }
  }

  document.addEventListener("visibilitychange", tick);
  if (immediate) void tick();
  else if (!document.hidden) schedule();
  return () => {
    document.removeEventListener("visibilitychange", tick);
    stop();
  };
}
