import axios from "axios";

export class ApiError extends Error {
  readonly status?: number;
  readonly code?: string;
  readonly traceId?: string;
  readonly details?: unknown;
  constructor(message: string, options?: { status?: number; code?: string; traceId?: string; details?: unknown }) {
    super(message); this.name = "ApiError"; this.status = options?.status; this.code = options?.code; this.traceId = options?.traceId; this.details = options?.details;
  }
}

export function normalizeApiError(error: unknown): ApiError {
  if (error instanceof ApiError) return error;
  if (axios.isAxiosError(error)) {
    const payload = error.response?.data as { message?: string; traceId?: string; code?: string } | undefined;
    return new ApiError(payload?.message ?? (error.code === "ECONNABORTED" ? "请求超时，请稍后重试" : "网络请求失败"), { status: error.response?.status, code: payload?.code, traceId: payload?.traceId ?? error.response?.headers?.["x-trace-id"] ?? error.config?.headers?.get?.("X-Trace-Id"), details: payload });
  }
  return new ApiError(error instanceof Error ? error.message : "未知错误");
}
