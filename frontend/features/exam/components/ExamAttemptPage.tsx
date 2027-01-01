"use client";

import { useSearchParams } from "next/navigation";
import { useEffect, useState } from "react";
import { Banner, Button, Spin } from "@douyinfe/semi-ui";
import { loadExamPaper } from "../load-paper";
import type { ExamPaper } from "../types";
import { ExamRunner } from "./ExamRunner";
import { ExpiredTrainingExamEntry } from "./ExpiredTrainingExamEntry";
import { H5Shell } from "./H5Shell";
import { ResultLoader } from "@/app/kaoshi/[id]/result/ResultLoader";
import { useLearnerStore } from "@/features/auth/store";

/** 答卷含个人信息，必须在浏览器携带学员凭证加载，不能在公开服务端页面读取。 */
export function ExamAttemptPage({ id, attemptId, mode, fromHistory = false }: { id: string; attemptId?: string; fromHistory?: boolean; mode: "answer" | "result" | "details" }) {
  const [paper, setPaper] = useState<ExamPaper>();
  const [error, setError] = useState("");
  const search = useSearchParams();
  const rawId = search.get("trainingId");
  const trainingId = rawId && /^\d+$/.test(rawId) ? rawId : null;
  const params = new URLSearchParams();
  if (trainingId) params.set("trainingId", trainingId);
  if (search.get("fromLearner") === "1" || fromHistory) params.set("fromLearner", "1");
  const entry = `/kaoshi/${id}${params.size ? `?${params}` : ""}`;
  useEffect(() => {
    let active = true;
    if (!attemptId || !/^\d+$/.test(attemptId)) { setError(fromHistory ? "缺少有效的答题记录，请从答题历史重新选择。" : "缺少有效的答题记录，请从考试入口进入。"); return; }
    loadExamPaper(id, { attemptId: Number(attemptId), revealAnswers: mode !== "answer" })
      .then(value => { if (active) setPaper(value); })
      .catch(reason => { if (active) setError(reason instanceof Error ? reason.message : "加载失败"); });
    return () => { active = false; };
  }, [id, attemptId, mode, fromHistory]);
  const user = useLearnerStore(state => state.user);
  if (mode === "answer" && paper && rawId !== null && (!paper.trainingId || String(paper.trainingId) !== rawId)) return <ExpiredTrainingExamEntry />;
  const linkedTrainingId = paper && trainingId ? paper.trainingId : trainingId;
  return <H5Shell title={mode === "answer" ? "考试答题" : mode === "details" ? "考试详情" : "考试结果"} backHref={linkedTrainingId ? `/training/${linkedTrainingId}` : mode === "answer" ? entry : "/learner"}>
    {error ? <div className="h5-empty"><Banner type="danger" description={error} />{fromHistory
      ? <Button className="!mt-4" onClick={() => window.location.reload()}>重新加载</Button>
      : <Button className="!mt-4" onClick={() => window.location.assign(entry)}>返回考试入口</Button>}</div>
      : !paper ? <div className="h5-empty"><Spin /><p>正在加载答题记录…</p></div>
      : mode === "answer" ? <ExamRunner key={attemptId} paper={paper} initialStage="answer" initialName={user?.name || ""} initialPhone={user?.phone || ""} initialAttemptId={Number(attemptId)} />
      : <ResultLoader paper={paper} attemptId={attemptId!} details={mode === "details"} />}
  </H5Shell>;
}
