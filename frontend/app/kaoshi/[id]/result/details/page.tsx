import { ExamAttemptPage } from "@/features/exam/components/ExamAttemptPage";
export default async function Page({ params, searchParams }: { params: Promise<{ id: string }>; searchParams: Promise<{ attemptId?: string; from?: string }> }) {
  const { id } = await params;
  const { attemptId, from } = await searchParams;
  return <ExamAttemptPage id={id} attemptId={attemptId} fromHistory={from === "history"} mode="details" />;
}
