// Keep only known media diagnostics. Browser error messages can contain signed URLs.
const details = /\b(PIPELINE_ERROR_DECODE|DEMUXER_ERROR_COULD_NOT_OPEN|DEMUXER_ERROR_NO_SUPPORTED_STREAMS|ERR_CONNECTION_RESET|ERR_CONNECTION_TIMED_OUT|ERR_NETWORK_CHANGED|ERR_INTERNET_DISCONNECTED|ERR_CONTENT_LENGTH_MISMATCH)\b/;

async function sendPlayerDiagnostic(src: string, media: HTMLVideoElement, code: number, detail?: string) {
  const url = new URL(src, window.location.href);
  const ticket = url.searchParams.get("ticket");
  if (!ticket) return;
  const ranges = media.buffered;
  let bufferedAheadSeconds = 0;
  for (let i = 0; ranges && i < ranges.length; i++) {
    if (ranges.start(i) <= media.currentTime && media.currentTime < ranges.end(i)) {
      bufferedAheadSeconds = Math.round((ranges.end(i) - media.currentTime) * 100) / 100;
      break;
    }
  }
  const body = JSON.stringify({
    ticket, code, detail, bufferedAheadSeconds, paused: media.paused,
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

export async function reportPlayerError(src: string, media: HTMLVideoElement) {
  if (!media.error) return;
  await sendPlayerDiagnostic(src, media, media.error.code, media.error.message?.match(details)?.[1]);
}

export async function reportPlayerStall(src: string, media: HTMLVideoElement) {
  await sendPlayerDiagnostic(src, media, 0, "PLAYBACK_STALLED");
}

type PlaybackEvent = "PLAY_REQUESTED" | "PLAYING" | "PROGRESS_SAVE_BLOCKED" | "PLAY_REJECTED" | "RESYNC_FAILED";

export function createPlaybackReporter(src: string, media: HTMLVideoElement) {
  const reported = new Set<PlaybackEvent>();
  return (event: PlaybackEvent) => {
    if (reported.has(event)) return;
    reported.add(event);
    void sendPlayerDiagnostic(src, media, 0, event).catch(() => {});
  };
}
