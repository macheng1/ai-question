import { apiClient } from "@/lib/api/client";

export type CleanupKind = "TRAININGS" | "DEPARTMENT" | "EMPLOYEES" | "ENTERPRISE";
export type FilterValues = Partial<Record<"trainingName" | "trainingStatus" | "category" | "requirementType" | "employeeName" | "phone" | "employeeNo" | "employeeStatus" | "learnerType" | "createdFrom" | "createdTo", string>>;
export type Selection = { kind: CleanupKind; trainingIds: number[]; departmentId: number | null; employeeIds?: number[]; employeeMode?: "RECORDS_ONLY" | "WITH_EMPLOYEES"; filters?: FilterValues };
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
  retained: string[]; confirmation: string; selection?: Selection;
};
export type Operation = { id: string; status: "PREVIEW" | "SUCCEEDED"; preview: Preview };
const base = "/management/maintenance";
export const maintenanceApi = {
  options: () => apiClient.get<Options>(`${base}/options`),
  preview: (selection: Selection) => apiClient.post<Preview>(`${base}/preview`, selection, { timeout: 90000 }),
  execute: (id: string, confirmation: string) => apiClient.post<Operation>(`${base}/operations/${encodeURIComponent(id)}/execute`, { confirmation }, { timeout: 90000 }),
  history: () => apiClient.get<Operation[]>(`${base}/operations`),
};
