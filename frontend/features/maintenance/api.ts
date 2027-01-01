import { apiClient } from "@/lib/api/client";

export type CleanupKind = "AFTER_PASS" | "TRAININGS" | "DEPARTMENT" | "EMPLOYEES" | "ENTERPRISE";
export type FilterValues = Partial<Record<"trainingName" | "trainingStatus" | "category" | "requirementType" | "employeeName" | "phone" | "employeeNo" | "employeeStatus" | "learnerType" | "createdFrom" | "createdTo", string>>;
export type Selection = { kind: CleanupKind; attemptIds?: number[]; trainingIds: number[]; departmentId: number | null; employeeIds?: number[]; employeeMode?: "RECORDS_ONLY" | "WITH_EMPLOYEES"; filters?: FilterValues };
export type Target = { id: number; name: string; phone: string | null };
export type Account = { id: number; name: string; phone: string; unit_name: string | null };
export type Options = {
  account: Account;
  trainings: { id: number; name: string; assessment_id?: number | null }[];
  departments: { id: number; name: string }[];
  employees: { id: number; name: string; phone: string; department_id: number; status: string; data_source?: string }[];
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
export type HrCallbackQueueResult = {
  employeeId: number;
  status: "QUEUED" | "ALREADY_QUEUED" | "ALREADY_SENT" | "SKIPPED" | "ERROR";
  result: "PASS" | "FAIL" | null;
  reasons: string[];
};
export type RestoreBatch = { id: string; deletedAt: string; employees: Target[]; restored: number[] };
export type RecoveryRow = {
  employeeId: number; name: string; status: "READY" | "SKIP" | "REVIEW"; detail: string;
  confirmedAt: number | null; submittedAt: number | null;
  currentSeconds: number; historicalSeconds: number | null; estimatedSeconds: number | null;
};
export type RecoveryDuration = { oldVideoId: number; seconds: number; source: string };
export type RecoveryRequest = { reason: string; duration?: RecoveryDuration };
export type RecoveryTotals = {
  historicalCount: number; historicalSeconds: number;
  estimatedCount: number; estimatedSeconds: number; statusOnlyCount: number;
};
export type RecoveryPreview = {
  id: string | null; expiresAt: number; trainingName: string; fingerprint: string;
  durationCandidateCount: number; suggestedDurationSeconds: number | null;
  duration: RecoveryDuration | null; totals: RecoveryTotals;
  oldVideoId: number; currentVideoId: number; deletedAt: number; source: string;
  recoverable: number; skipped: number; review: number; rows: RecoveryRow[];
};
export type RecoveryChange = { trainingId: number; previousVersion: number };
export type RecoveryResult = {
  previousVersion: number;
  restored: number; withHours: number; oldVideoId: number; currentVideoId: number;
  totals?: RecoveryTotals; duration?: RecoveryDuration | null;
};
export type EffectiveDateInput = { name: string; phone: string; effectiveDate: string };
export type EffectiveDateRow = {
  employeeId: number | null; name: string; phoneTail: string; departmentName: string | null;
  effectiveDate: string; currentDate: string | null;
  status: "READY" | "EXISTS" | "MISMATCH" | "MISSING" | "DUPLICATE";
};
export type EffectiveDatePreview = {
  id: string | null; expiresAt: number; rows: EffectiveDateRow[]; ready: number; skipped: number;
};
export type EffectiveDateResult = { updated: number; skipped: number };
export type ExamTransferImpact = {
  sourceId: number; sourceName: string; targetId: number; targetName: string; examId: number; examName: string;
  startAt: string | null; endAt: string | null; attempts: number; activeAttempts: number; pendingReview: number;
  historicalEmployees: number; addedEmployees: number; existingTargetEmployees: number; unlinkedAttempts: number;
  sourceSessions: number; targetSessions: number; queuedCallbacks: number; sentCallbacks: number; failedCallbacks: number;
  addedEmployeeIds: number[]; targetEmployeeIds: number[];
  expiredAttempts?: number;
  blockingAttempts?: { attemptId: number; employeeId: number | null; name: string | null; startedAt: number; expired: boolean }[];
  blockingCallbacks?: { taskId: number; employeeId: number; status: "PENDING" | "PROCESSING" }[];
  blockers: string[];
};
export type ExamTransferPreview = { id: string | null; expiresAt: number; confirmation: string; impact: ExamTransferImpact };
export type ExamTransferResult = { id: string; appliedAt: number; impact: ExamTransferImpact };
const base = "/management/maintenance";
const recoveryPath = (training: number) => `${base}/trainings/${training}/learning-recovery`;
export const maintenanceApi = {
  previewExamTransfer: (sourceId: number, targetId: number) =>
    apiClient.post<ExamTransferPreview>(`${base}/exam-transfers/preview`, { sourceId, targetId }, { timeout: 90000 }),
  executeExamTransfer: (id: string, confirmation: string) =>
    apiClient.post<ExamTransferResult>(`${base}/exam-transfers/${encodeURIComponent(id)}/execute`, { confirmation }, { timeout: 90000 }),
  settleExpiredTransferAttempts: (sourceId: number, examId: number) =>
    apiClient.post<number>(`${base}/exam-transfers/settle-expired`, { sourceId, examId }, { timeout: 90000 }),
  examTransferHistory: () => apiClient.get<ExamTransferResult[]>(`${base}/exam-transfers`),
  previewEffectiveDates: (entries: EffectiveDateInput[]) =>
    apiClient.post<EffectiveDatePreview>(`${base}/effective-dates/preview`, { entries }),
  executeEffectiveDates: (id: string) =>
    apiClient.post<EffectiveDateResult>(`${base}/effective-dates/execute`, { id }),
  estimateRecovery: (training: number, input: RecoveryRequest) =>
    apiClient.post<RecoveryPreview>(`${recoveryPath(training)}/estimate`, input, { timeout: 90000 }),
  previewRecovery: (training: number, input: RecoveryRequest, fingerprint: string) =>
    apiClient.post<RecoveryPreview>(`${recoveryPath(training)}/preview`, { ...input, fingerprint }, { timeout: 90000 }),
  executeRecovery: (training: number, id: string) =>
    apiClient.post<RecoveryResult>(`${recoveryPath(training)}/execute`, { id }, { timeout: 90000 }),
  employeeArchives: (page: number) => apiClient.get<{ batches: RestoreBatch[]; hasMore: boolean }>(`${base}/employee-restores`, { page }),
  restoreEmployees: (id: string, employeeIds: number[]) => apiClient.post<boolean>(`${base}/employee-restores/${encodeURIComponent(id)}`, { employeeIds }, { timeout: 90000 }),
  retakes: (afterId: number) => apiClient.get<Retake[]>(`${base}/retakes?afterId=${afterId}`),
  options: () => apiClient.get<Options>(`${base}/options`),
  preview: (selection: Selection) => apiClient.post<Preview>(`${base}/preview`, selection, { timeout: 90000 }),
  execute: (id: string, confirmation: string) => apiClient.post<Operation>(`${base}/operations/${encodeURIComponent(id)}/execute`, { confirmation }, { timeout: 90000 }),
  history: () => apiClient.get<Operation[]>(`${base}/operations`),
  queueHrCallbacks: (employeeIds: number[]) =>
    apiClient.post<HrCallbackQueueResult[]>(`${base}/hr-callbacks/batch`, { employeeIds }, { timeout: 90000 }),
  failedHrCallbacks: (page: number, pageSize: number, keyword?: string) =>
    apiClient.get<HrCallbackFailurePage>(`${base}/hr-callbacks/failed`, { page, pageSize, keyword: keyword || undefined }),
  retryHrCallback: (id: number) => apiClient.post<{taskId: number; status: "PENDING"; message: string}>(`${base}/hr-callbacks/${id}/retry`),
};
