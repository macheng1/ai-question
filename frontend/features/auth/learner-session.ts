"use client";

import { apiClient } from "@/lib/api/client";
import type { AuthResult, UserProfile } from "./api";
import { useLearnerStore } from "./store";

const entryKey = "aiquestion-learner-entry";

function rememberEntry(path: string) {
  window.sessionStorage.setItem(entryKey, path);
  window.localStorage.removeItem(entryKey);
}

export function getLearnerProfile() {
  return apiClient.get<UserProfile>("/learner/me");
}

/** 入口校验由后端执行，学员身份不覆盖管理员会话。 */
export async function confirmLearner(type: "TRAINING" | "EXAM", id: number, name: string, phone: string, loginEntry?: string) {
  const result = await apiClient.post<AuthResult>("/learner/session", { type, id, name: name.trim(), phone: phone.trim() });
  useLearnerStore.getState().setSession(result, result.token.accessToken);
  if (loginEntry) rememberEntry(loginEntry);
  return result;
}

export async function loginLearnerCenter(name: string, phone: string) {
  const result = await apiClient.post<AuthResult>("/learner/session/center", { name: name.trim(), phone: phone.trim() });
  useLearnerStore.getState().setSession(result, result.token.accessToken);
  rememberEntry("/learner-login");
}

export function learnerEntry() {
  if (typeof window === "undefined") return null;
  const entry = window.sessionStorage.getItem(entryKey) ?? window.localStorage.getItem(entryKey);
  if (entry === "/learner-login") return entry;
  return entry && /^\/(training|kaoshi)\/\d+$/.test(entry) ? entry : null;
}
