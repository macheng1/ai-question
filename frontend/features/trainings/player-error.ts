// Keep only known media diagnostics. Browser error messages can contain signed URLs.
const details = /\b(PIPELINE_ERROR_DECODE|DEMUXER_ERROR_COULD_NOT_OPEN|DEMUXER_ERROR_NO_SUPPORTED_STREAMS|ERR_CONNECTION_RESET|ERR_CONNECTION_TIMED_OUT|ERR_NETWORK_CHANGED|ERR_INTERNET_DISCONNECTED|ERR_CONTENT_LENGTH_MISMATCH)\b/;
export async function reportPlayerError(src: string, media: HTMLVideoElement) {
  const url = new URL(src, window.location.href);
  const ticket = url.searchParams.get("ticket");
  if (!ticket || !media.error) return;
  const body = JSON.stringify({
    ticket, code: media.error.code, detail: media.error.message?.match(details)?.[1],
    position: Number.isFinite(media.currentTime) ? media.currentTime : 0,
    readyState: media.readyState, networkState: media.networkState,
    online: navigator.onLine, occurredAt: Date.now(),
  });
  url.search = "";
  url.pathname += "/errors";
  const send = () => fetch(url, { method: "POST", headers: { "Content-Type": "application/json" }, body, keepalive: true });
  try {
    await send();
  } catch {
    // Keep one pending report per failed playback while the page is open.
    if (!navigator.onLine) window.addEventListener("online", () => { void send().catch(() => {}); }, { once: true });
  }
}
