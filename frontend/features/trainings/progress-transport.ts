import { apiClient, ApiError } from "@/lib/api/client";

import { handleLearningUnauthorized } from "@/lib/api/learning-authorization";
import { createTraceId } from "@/lib/api/trace";

let sequence = 0;
const writer = `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;
// Correlation only; authentication remains the learner credential.
export const nextProgressRequestId = () => `${writer}-${++sequence}`;

/** Small progress payloads may finish after pagehide; this is best-effort, not an offline guarantee. */
export async function saveLearningProgress<T>(path: string, payload: unknown): Promise<T> {
  const traceId = createTraceId();
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 15000);
  const token = window.localStorage.getItem("aiquestion_learner_access_token");
  const authorization = token ? `Bearer ${token}` : "";
  try {
    const response = await fetch(`${apiClient.instance.defaults.baseURL || "/api"}${path}`, {
      method: "PUT", keepalive: true, signal: controller.signal,
      headers: { "Content-Type": "application/json", "X-Client": "aiquestion-web", "X-Trace-Id": traceId,
        Authorization: authorization },
      body: JSON.stringify(payload),
    });
    if (response.status === 401) {
      handleLearningUnauthorized(path, authorization);
      window.dispatchEvent(new CustomEvent("aiquestion:unauthorized"));
    }
    const body = await response.json();
    if (!response.ok || !body.success) {
      throw new ApiError(body.message || "进度保存失败，请重试", { status: response.status, code: body.code, traceId: body.traceId || response.headers.get("X-Trace-Id") || traceId });
    }
    return body.data as T;
  } finally { clearTimeout(timeout); }
}
