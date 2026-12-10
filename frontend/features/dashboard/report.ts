import type { DashboardFilters, DashboardQuery } from "./types";

/** Reports summarize all matching training; paging and detail status are not report filters. */
export function reportFilters(query: DashboardQuery): DashboardFilters {
  const { start, end, inviteStart, inviteEnd, trainingId, departmentId, employeeId, category } = query;
  return { start, end, inviteStart, inviteEnd, trainingId, departmentId, employeeId, category };
}
