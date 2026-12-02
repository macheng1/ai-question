import type { Metadata } from "next";
import { BackendLogsPage } from "@/features/maintenance/components/BackendLogsPage";
export const metadata: Metadata = { title: "后端日志", robots: { index: false, follow: false } };
export default function Page() { return <BackendLogsPage />; }
