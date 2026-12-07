import type { Metadata } from "next";
import { SemiInitializer } from "@/components/SemiInitializer";
import "./tailwind.css";
import "./globals.css";
import "./interaction.css";
import "./h5.css";

export const metadata: Metadata = {
  title: "e-learning | 企业考试平台",
  icons: { icon: [{ url: "/e-learning-logo.svg", type: "image/svg+xml" }] },
  description: "面向企业培训与人才测评的题库、组卷、考试、判分和数据分析平台。",
};

export default function RootLayout({ children }: Readonly<{ children: React.ReactNode }>) {
  return <html lang="zh-CN" suppressHydrationWarning><body><SemiInitializer>{children}</SemiInitializer></body></html>;
}
