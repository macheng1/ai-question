export type DashboardTab =
  "trainings" | "people" | "pendingPeople" | "learnerHours" | "learners" | "incomplete" | "failedExams" | "exams" | "logs";
export type DashboardStatus =
  "ALL" | "NOT_STARTED" | "IN_PROGRESS" | "COMPLETED" | "PENDING" | "OVERDUE";
export type DashboardFilters = {
  start?: string;
  end?: string;
  effectiveStart?: string;
  effectiveEnd?: string;
  employeeId?: number;
  trainingId?: number;
  departmentId?: number;
  category?: string;
};
export type DashboardQuery = DashboardFilters & {
  tab: DashboardTab;
  status: DashboardStatus;
  page: number;
  pageSize: number;
};
export type DashboardOptions = {
  learners: { id: number; name: string; phone?: string; departmentName?: string }[];
  trainings: { id: number; name: string }[];
  departments: { id: number; name: string }[];
};
export type DashboardRow = {
  id?: number;
  name: string;
  trainingId?: number;
  trainingName?: string;
  assessmentId?: number;
  employeeId?: number;
  phone?: string;
  departmentName?: string;
  email?: string;
  trainingStatus?: "NOT_STARTED" | "IN_PROGRESS" | "ENDED";
  pending?: number;
  pendingTrainingIds?: number[];
  inProgress?: number;
  notStarted?: number;
  sessionId?: number;
  assigned?: number;
  completed: number | boolean;
  completionRate?: number | null;
  studiedHours: number;
  overdue: number | boolean;
  overdueReasons?: string[];
  status?: string;
  learningStatus?: string;
  progress?: number;
  examStatus?: string;
  resultVisible?: boolean;
  examName?: string;
  attemptCount?: number;
  maxAttempts?: number;
  failedExamDetails?: FailedExamDetail[];
  attemptId?: number;
  score?: number | null;
  totalScore?: number;
  passScore?: number | null;
  durationSeconds?: number | null;
  effectiveDate?: string | null;
  startedAt?: string;
  completedAt?: string;
  submittedAt?: string;
  missingDuration?: number;
};
export type FailedExamDetail = Pick<DashboardRow,
  "trainingName" | "examName" | "attemptCount" | "maxAttempts" | "examStatus" | "resultVisible" |
  "score" | "totalScore" | "passScore" | "submittedAt"> & { trainingId: number };
export type CompletionTraining = { id: number; name: string };
export type CompletionPage = {
  rows: {
    employeeId: number;
    name: string;
    departmentName?: string;
    completed: CompletionTraining[];
    pending: CompletionTraining[];
  }[];
  total: number;
  page: number;
  pageSize: number;
  maxAssigned: number;
};
export type DashboardData = {
  completion?: CompletionPage;
  overview: {
    trainingCount: number;
    assignedPeople: number;
    completedPeople: number;
    pendingPeople: number;
    notStartedPeople: number;
    inProgressPeople: number;
    failedPeople: number;
    assigned: number;
    completed: number;
    notStarted: number;
    inProgress: number;
    studiedHours: number;
    examAssigned: number;
    passed: number;
    failedExams: number;
    overdue: number;
    missingDuration: number;
    completionRate: number | null;
    passRate: number | null;
  };
  departments: {
    id: number;
    name: string;
    assigned: number;
    completed: number;
    rate: number;
  }[];
  trend: { date: string; count: number }[];
  rows: DashboardRow[];
  total: number;
  page: number;
  pageSize: number;
  updatedAt: string;
};
