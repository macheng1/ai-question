import { detailTitles } from "./navigation";
import { apiClient } from "@/lib/api/client";
import type { DashboardData, DashboardOptions, DashboardQuery } from "./types";
import { reportFilters } from "./report";
export const getDashboardOptions = () =>
  apiClient.get<DashboardOptions>("/management/dashboard/options");
export const getDashboard = (query: DashboardQuery & { completionPage?: number }) =>
  apiClient.get<DashboardData>("/management/dashboard", query);

export const exportDashboardReport = (query: DashboardQuery) =>
  apiClient.download("/management/dashboard/report/export", {
    params: reportFilters(query),
    filename: query.employeeId == null ? "企业培训报告.pdf" : "个人培训报告.pdf",
    config: { timeout: 120_000 },
  });

export const exportDashboardRows = (query: DashboardQuery) => {
  const scope = query.tab === "incomplete" || query.tab === "failedExams" ? query.tab : "logs";
  const filenames = {
    incomplete: "未完成人员名单.xlsx",
    failedExams: "考试未通过人员清单.xlsx",
    logs: "学习日志.xlsx",
  };
  return apiClient.download(`/management/dashboard/${scope}/export`, {
    params: { ...reportFilters(query), status: query.status },
    filename: filenames[scope],
  });
};

export function exportSummary(query: DashboardQuery, ids: number[] = []) {
  const filename = query.tab === "trainings" ? "培训清单"
    : query.tab === "learners" ? "学习日志" : detailTitles[query.tab];
  return apiClient.download("/management/dashboard/summary/export", {
    method: "POST",
    params: { ...reportFilters(query), tab: query.tab, status: query.status },
    data: ids.length ? ids : undefined,
    filename: `${filename}.xlsx`,
    config: { timeout: 120_000, headers: { "Content-Type": "application/json" } },
  });
}
