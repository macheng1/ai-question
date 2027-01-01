import { apiClient } from "@/lib/api/client";
export type OrganizationStatus = "ACTIVE" | "INACTIVE";
export type Department = { id: number; name: string; status: OrganizationStatus; employeeCount: number };
export type Employee = { id: number; name: string; phone: string; email?: string | null; effectiveDate?: string | null; learnerType: "INTERNAL" | "EXTERNAL"; gender: "UNKNOWN" | "MALE" | "FEMALE"; employeeNo?: string | null; remark?: string | null; jobTitle: string; departmentId: number; departmentName: string; status: OrganizationStatus };
export type SaveDepartment = Pick<Department, "name" | "status">;
export type SaveEmployee = Omit<Employee, "id" | "departmentName" | "effectiveDate">;
export const getDepartments = () => apiClient.get<Department[]>("/management/departments");
export const getEmployees = (params?: { includeEffectiveDate: boolean; effectiveStart?: string; effectiveEnd?: string }) =>
  apiClient.get<Employee[]>("/management/employees", params);
export const saveDepartment = (id: number | undefined, data: SaveDepartment) => id ? apiClient.put<Department>(`/management/departments/${id}`, data) : apiClient.post<Department>("/management/departments", data);
export const saveEmployee = (id: number | undefined, data: SaveEmployee) => id ? apiClient.put<Employee>(`/management/employees/${id}`, data) : apiClient.post<Employee>("/management/employees", data);
export const moveEmployees = (employeeIds: number[], departmentId: number) =>
  apiClient.put<{ changedCount: number; unchangedCount: number }>(
    "/management/employees/department", { employeeIds, departmentId }, { timeout: 90000 },
  );

export const downloadEmployeeTemplate = () =>
  apiClient.download("/management/employees/import/template", { filename: "学员导入模板.xlsx" });

export function importEmployees(file: File) {
  const data = new FormData();
  data.append("file", file);
  return apiClient.post<number>("/management/employees/import", data);
}
