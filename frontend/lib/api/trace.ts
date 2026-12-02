/** Correlation only, never an authentication credential. Works on HTTP intranet pages too. */
export function createTraceId(): string {
  const bytes = new Uint8Array(16);
  if (typeof globalThis.crypto?.getRandomValues === "function") {
    globalThis.crypto.getRandomValues(bytes);
  } else {
    // Legacy browser fallback: a trace ID is diagnostic, not a security token.
    for (let i = 0; i < bytes.length; i++) bytes[i] = Math.floor(Math.random() * 256);
  }
  return Array.from(bytes, byte => byte.toString(16).padStart(2, "0")).join("");
}

export function ensureRequestTrace(headers: { get(name: string): unknown; set(name: string, value: string): unknown }): string {
  const existing = headers.get("X-Trace-Id");
  const traceId = typeof existing === "string" && /^[A-Za-z0-9_-]{1,128}$/.test(existing) ? existing : createTraceId();
  headers.set("X-Trace-Id", traceId);
  return traceId;
}
