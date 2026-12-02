import type { Metadata } from "next";
import { MaintenancePage } from "@/features/maintenance/components/MaintenancePage";

export const metadata: Metadata = { title: "企业数据维护", robots: { index: false, follow: false } };
export default function Page() { return <MaintenancePage />; }
