import { apiClient } from "@/lib/api/client";

export type CleanupKind = "AFTER_PASS" | "TRAININGS" | "DEPARTMENT" | "EMPLOYEES" | "ENTERPRISE";
export type FilterValues = Partial<Record<"trainingName" | "trainingStatus" | "category" | "requirementType" | "employeeName" | "phone" | "employeeNo" | "employeeStatus" | "learnerType" | "createdFrom" | "createdTo", string>>;
export type Selection = { kind: CleanupKind; attemptIds?: number[]; trainingIds: number[]; departmentId: number | null; employeeIds?: number[]; employeeMode?: "RECORDS_ONLY" | "WITH_EMPLOYEES"; filters?: FilterValues };
export type Target = { id: number; name: string; phone: string | null };
export type Account = { id: number; name: string; phone: string; unit_name: string | null };
export type Options = {
  account: Account;
  trainings: { id: number; name: string }[];
  departments: { id: number; name: string }[];
  employees: { id: number; name: string; phone: string; department_id: number; status: string }[];
};
export type Preview = {
  id: string; kind: CleanupKind; expiresAt: number; account: Account;
  trainings: Target[]; employees: Target[];
  items: { label: string; count: number }[];
  retakes?: Retake[] | null; retained: string[]; confirmation: string; selection?: Selection;
};
export type Retake = {
  id: number; employeeId: number; candidateName: string; taskId: number; examName: string;
  status: "SUBMITTED" | "IN_PROGRESS" | "PENDING_REVIEW"; passId: number; passScore: number; passAt: string; score: number; passed: number; startedAt: string;
};
export type Operation = { id: string; status: "PREVIEW" | "SUCCEEDED"; preview: Preview };
export type HrCallbackFailure = {
  id: number; employeeId: number; name: string | null; phone: string | null; batchCode: string;
  result: "PASS" | "FAIL"; retryCount: number; lastHttpStatus: number | null;
  lastError: string | null; failedAt: string | null;
};
export type HrCallbackFailurePage = { records: HrCallbackFailure[]; total: number; page: number; pageSize: number };
export type RestoreBatch = { id: string; deletedAt: string; employees: Target[]; restored: number[] };
const base = "/management/maintenance";
export const maintenanceApi = {
  employeeArchives: (page: number) => apiClient.get<{ batches: RestoreBatch[]; hasMore: boolean }>(`${base}/employee-restores`, { page }),
  restoreEmployees: (id: string, employeeIds: number[]) => apiClient.post<boolean>(`${base}/employee-restores/${encodeURIComponent(id)}`, { employeeIds }, { timeout: 90000 }),
  retakes: (afterId: number) => apiClient.get<Retake[]>(`${base}/retakes?afterId=${afterId}`),
  options: () => apiClient.get<Options>(`${base}/options`),
  preview: (selection: Selection) => apiClient.post<Preview>(`${base}/preview`, selection, { timeout: 90000 }),
  execute: (id: string, confirmation: string) => apiClient.post<Operation>(`${base}/operations/${encodeURIComponent(id)}/execute`, { confirmation }, { timeout: 90000 }),
  history: () => apiClient.get<Operation[]>(`${base}/operations`),
  failedHrCallbacks: (page: number, pageSize: number, keyword?: string) =>
    apiClient.get<HrCallbackFailurePage>(`${base}/hr-callbacks/failed`, { page, pageSize, keyword: keyword || undefined }),
  retryHrCallback: (id: number) => apiClient.post<{taskId: number; status: "PENDING"; message: string}>(`${base}/hr-callbacks/${id}/retry`),
};
