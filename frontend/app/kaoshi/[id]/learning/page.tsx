import { H5Shell } from "@/features/exam/components/H5Shell";
import { ExamRunner } from "@/features/exam/components/ExamRunner";
import { ExpiredTrainingExamEntry } from "@/features/exam/components/ExpiredTrainingExamEntry";
import { loadExamPaper } from "@/features/exam/load-paper";
export default async function ExamLearningPage({ params, searchParams }: { params: Promise<{ id: string }>; searchParams: Promise<{ trainingId?: string; reviewAttemptId?: string }> }) {
  const { id } = await params;
  const query = await searchParams;
  const paper = await loadExamPaper(id);
  if (query.trainingId !== undefined && (!paper.trainingId || String(paper.trainingId) !== query.trainingId)) return <ExpiredTrainingExamEntry />;
  return <H5Shell title="培训学习" backHref={query.trainingId ? `/training/${encodeURIComponent(query.trainingId)}` : `/kaoshi/${id}`}><ExamRunner paper={paper} allowRestore={false} learningPage reviewAttemptId={query.reviewAttemptId && /^\d+$/.test(query.reviewAttemptId) ? query.reviewAttemptId : undefined} compact /></H5Shell>;
}
