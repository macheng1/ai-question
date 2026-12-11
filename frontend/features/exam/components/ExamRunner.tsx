"use client";
import { useLearnerStore } from "@/features/auth/store";
import { Typography } from "@douyinfe/semi-ui";
import { Layout } from "@douyinfe/semi-ui";

import { IconClock, IconList, IconTick, IconArrowRight } from "@douyinfe/semi-icons";
import { ExamResultView, type QuestionGrade } from "./ExamResultView";
import { examEntryResult } from "@/features/learner/status";
import { getExamRecords } from "@/features/learner/api";
import { useCallback, useEffect, useRef, useState } from "react";
import "@douyinfe/semi-ui/react19-adapter";
import { Button, Input, TextArea, Toast, Modal, Radio, RadioGroup, Checkbox, CheckboxGroup, Progress } from "@douyinfe/semi-ui";
import { ExamTrainingMaterials } from "@/features/trainings/components/ExamTrainingMaterials";
import { loadExamLearning, type ExamLearning } from "@/features/trainings/components/ExamTrainingVideos";
import { isAnswered, questionLabels, readSavedAnswer, type ExamPaper } from "../types";
import { learningLoginPath } from "@/lib/api/learning-authorization";
import { loadExamPaper } from "../load-paper";
import {
  checkPublicExamEligibility,
  getPublicExamProgress,
  getPublicAttemptResult,
  savePublicAnswer,
  startPublicExam,
  submitPublicAttempt,
} from "../api";

async function entryResultUrl(examId: string, direct = false) {
  const attempt = examEntryResult(await getExamRecords(), Number(examId), direct);
  return attempt ? withTraining(`/kaoshi/${examId}/result?attemptId=${attempt.id}`) : null;
}

const withTraining = (path: string) => {
  if (typeof window === "undefined") return path;
  const source = new URLSearchParams(window.location.search);
  const trainingId = source.get("trainingId");
  const url = new URL(path, window.location.origin);
  if (trainingId && /^\d+$/.test(trainingId)) url.searchParams.set("trainingId", trainingId);
  if (source.get("fromLearner") === "1") url.searchParams.set("fromLearner", "1");
  return url.pathname + url.search;
};

const learningEntry = (examId: string | number) => withTraining(`/kaoshi/${examId}/learning`);

const remainingSeconds = (
  startedAt: string | undefined,
  durationMinutes: number,
  endAt?: string,
) => {
  const durationRemaining = startedAt
    ? (() => {
        const started = parseExamTime(startedAt);
        return Number.isNaN(started)
          ? durationMinutes * 60
          : durationMinutes * 60 - Math.floor((Date.now() - started) / 1000);
      })()
    : durationMinutes * 60;
  const parsedEndAt = parseExamTime(endAt);
  const taskRemaining = Number.isFinite(parsedEndAt)
    ? Math.ceil((parsedEndAt - Date.now()) / 1000)
    : durationRemaining;
  return Math.max(0, Math.min(durationRemaining, taskRemaining));
};

const parseExamTime = (value?: string) => {
  if (!value) return Number.NaN;
  const parsed = Date.parse(value);
  if (!Number.isNaN(parsed)) return parsed;
  return Date.parse(value.replace(" ", "T"));
};

/** 根据已保存的答案定位到第一道未完成的题目。 */
const getResumeIndex = (
  questions: ExamPaper["questions"],
  answers: Record<number, string[]>,
) => {
  const nextIndex = questions.findIndex(
    (question) => !isAnswered(answers[question.id]),
  );
  return nextIndex >= 0 ? nextIndex : Math.max(0, questions.length - 1);
};

export function ExamRunner({
  paper: initialPaper,
  practice = false,
  initialStage = "info",
  initialName = "",
  initialPhone = "",
  initialAttemptId,
  initialResult,
  initialAnswers,
  initialRemainingAttempts = 0,
  initialCandidateName = "",
  initialCandidatePhone = "",
  initialAttemptNo,
  initialStartedAt,
  initialSubmittedAt,
  initialShowAnswers = true,
  compact = false,
  allowRestore = true,
  learningPage = false,
  reviewAttemptId,
  details = false,
  initialGrades,
  resultAttemptId,
}: {
  paper: ExamPaper;
  practice?: boolean;
  initialStage?: "info" | "answer" | "result";
  initialName?: string;
  initialPhone?: string;
  /** 答题页从 URL 传入的正式答题记录 ID，固定组卷和随机组卷都使用。 */
  initialAttemptId?: number;
  initialResult?: {
    score: number;
    totalScore: number;
    passScore: number;
    passed: boolean;
  };
  initialAnswers?: Record<number, string[]>;
  initialRemainingAttempts?: number;
  initialCandidateName?: string;
  initialCandidatePhone?: string;
  initialAttemptNo?: number;
  initialStartedAt?: string;
  initialSubmittedAt?: string;
  /** 正式考试结果是否允许查看答案、正确答案和解析。 */
  initialShowAnswers?: boolean;
  compact?: boolean;
  /** 是否从本地草稿恢复答题进度；考试入口页需要关闭，独立答题页保持开启。 */
  allowRestore?: boolean;
  learningPage?: boolean;
  reviewAttemptId?: string;
  details?: boolean;
  initialGrades?: QuestionGrade[];
  resultAttemptId?: string;
}) {
  const [stage, setStage] = useState<"info" | "answer" | "result">(
    initialStage,
  );
  const [name, setName] = useState(initialName);
  const [phone, setPhone] = useState(initialPhone);
  const [index, setIndex] = useState(0);
  const [answers, setAnswers] = useState<Record<number, string[]>>(
    initialAnswers || {},
  );
  const [activeQuestions, setActiveQuestions] = useState(initialPaper.questions);
  const [runtimeTiming, setRuntimeTiming] = useState({ endAt: initialPaper.endAt, taskStatus: initialPaper.taskStatus, trainingStartAt: initialPaper.trainingStartAt, trainingEndAt: initialPaper.trainingEndAt });
  const paper = { ...initialPaper, ...runtimeTiming, questions: activeQuestions };
  const [entryClock, setEntryClock] = useState(() => Date.now());
  useEffect(() => {
    const timer = window.setInterval(() => setEntryClock(Date.now()), 1000);
    return () => window.clearInterval(timer);
  }, []);
  const entryEnded = !practice && (paper.taskStatus === "ENDED" || paper.taskStatus === "DISABLED" ||
    Boolean(paper.trainingEndAt && entryClock >= Date.parse(paper.trainingEndAt)) || Boolean(paper.endAt && entryClock >= Date.parse(paper.endAt)));
  const entryPending = !practice && !entryEnded && (Boolean(paper.trainingStartAt && entryClock < Date.parse(paper.trainingStartAt)) || Boolean(paper.startAt && entryClock < Date.parse(paper.startAt)));
  const entryBlocked = entryEnded || entryPending;
  const entryMessage = entryEnded ? "培训已结束，不能继续学习或考试" : "培训未开始，请在开放时间后参加";
  const [seconds, setSeconds] = useState(initialPaper.duration * 60);
  const [submitted, setSubmitted] = useState(false);
  const [attemptId, setAttemptId] = useState<number | null>(
    initialAttemptId ?? null,
  );
  const [attemptNo, setAttemptNo] = useState<number | null>(null);
  const [startedAt, setStartedAt] = useState<string | undefined>();
  const result = initialResult;
  const [remainingAttempts, setRemainingAttempts] = useState(
    initialRemainingAttempts,
  );
  const [restored, setRestored] = useState(false);
  const [starting, setStarting] = useState(false);
  const [cardOpen, setCardOpen] = useState(false);
  const [confirmOpen, setConfirmOpen] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [navigating, setNavigating] = useState(false);
  const [timeoutError, setTimeoutError] = useState("");
  const submissionPending = useRef(false);
  const autoSubmittedAttempt = useRef<number | null>(null);
  // 串行保存，避免快速改选时旧答案覆盖新答案；交卷等待已发出的保存结束。
  const answerQueue = useRef<Promise<boolean>>(Promise.resolve(true));
  const pendingEdits = useRef<Record<number, string[]>>({});
  const editedThisVisit = useRef(new Set<number>());
  const persistAnswer = useCallback((questionId: number, selected: string[]) => {
    if (!attemptId || practice) return Promise.resolve(true);
    pendingEdits.current[questionId] = selected;
    const save = answerQueue.current.then(async () => {
      // A later edit to the same question already has its own save in the queue.
      if (pendingEdits.current[questionId] !== selected) return true;
      try {
        await savePublicAnswer(attemptId, questionId, selected);
        if (pendingEdits.current[questionId] === selected) delete pendingEdits.current[questionId];
        return true;
      } catch (error) {
        Toast.error(error instanceof Error ? error.message : "答案保存失败");
        return false;
      }
    });
    answerQueue.current = save;
    return save;
  }, [attemptId, practice]);
  const timedOut = !practice && !!startedAt && seconds === 0;
  const [learning, setLearning] = useState<ExamLearning>();
  const [learningError, setLearningError] = useState("");
  useEffect(() => {
    if (!learningPage) return;
    const { user, accessToken } = useLearnerStore.getState();
    if (!accessToken || !user?.name || !user.phone) {
      window.location.replace(learningLoginPath(window.location.pathname, window.location.search)); return;
    }
    let active = true;
    setName(user.name);
    setPhone(user.phone);
    loadExamLearning(initialPaper.id, user.name, user.phone)
      .then(data => { if (active) setLearning(data); })
      .catch(e => { if (active) setLearningError(e.message || "学习进度加载失败"); });
    return () => { active = false; };
  }, [learningPage, initialPaper.id]);
  const draftKey = `aiquestion:exam-draft:${practice ? "practice" : "official"}:${paper.id}:${initialAttemptId || "entry"}`;
  const q = activeQuestions[index];
  const score = result?.score || 0;
  useEffect(() => {
    if (!allowRestore) {
      setRestored(true);
      return;
    }
    try {
      // 答题草稿只在当前浏览器标签页会话内保留，关闭浏览器后自动清除。
      const draft = JSON.parse(sessionStorage.getItem(draftKey) || "null");
      if (draft && draft.stage === "answer" && !draft.submitted && draft.attemptId === initialAttemptId) {
        setName(draft.name || "");
        setPhone(draft.phone || "");
        const draftAnswers = draft.answers || {};
        pendingEdits.current = draft.pendingEdits || {};
        setIndex(getResumeIndex(initialPaper.questions, draftAnswers));
        setAnswers(draftAnswers);
        setAttemptId(draft.attemptId || null);
        setStartedAt(draft.startedAt);
        setSeconds(
          draft.startedAt
            ? remainingSeconds(draft.startedAt, initialPaper.duration, initialPaper.endAt)
            : Math.max(0, Number(draft.seconds) || 0),
        );
        setStage("answer");
      }
    } catch {
      /* ignore a damaged local draft */
    }
    setRestored(true);
  }, [allowRestore, draftKey, initialAttemptId, initialPaper]);
  const entryTouched = useRef(false);
  useEffect(() => {
    let active = true;
    if (practice || initialStage !== "info" || learningPage) return;
    try {
      if (new URLSearchParams(window.location.search).get("reauth") === "1") return;
      const persisted = JSON.parse(
        localStorage.getItem("aiquestion-learner-auth") || "null",
      );
      const user = persisted?.state?.user;
      if (!user?.name || !/^1\d{10}$/.test(user.phone || "")) return;
      setName((current) => current || user.name);
      setPhone((current) => current || user.phone);
      if (new URLSearchParams(window.location.search).get("direct") === "1") return;
      const restoreEntry = async () => {
        if (new URLSearchParams(window.location.search).has("trainingId")) {
          const url = await entryResultUrl(paper.id);
          if (!active || entryTouched.current) return;
          if (url) { window.location.replace(url); return; }
        }
        const progress = await getPublicExamProgress(paper.id);
        if (!active || entryTouched.current || !progress.inProgress) return;
        const query = new URLSearchParams();
        if (progress.attemptId) {
          query.set("attemptId", String(progress.attemptId));
        }
        window.location.replace(
          withTraining(`/kaoshi/${paper.id}/answer?${query.toString()}`),
        );
      };
      void restoreEntry().catch(() => {
        /* 自动恢复失败时，学员仍可手动确认身份。 */
      });
    } catch {
      /* ignore an invalid persisted session */
    }
    return () => { active = false; };
  }, [initialStage, paper.id, practice, learningPage]);
  useEffect(() => {
    if (
      practice ||
      initialStage !== "answer" ||
      !initialAttemptId ||
      !name ||
      !/^1\d{10}$/.test(phone)
    )
      return;
    let active = true;
    getPublicExamProgress(paper.id)
      .then(async progress => {
        if (!active) return;
        if (!progress.inProgress || progress.attemptId !== initialAttemptId) {
          await getPublicAttemptResult(initialAttemptId);
          if (active) window.location.replace(withTraining(`/kaoshi/${paper.id}/result?attemptId=${initialAttemptId}`));
          return;
        }
        const restoredAnswers = Object.fromEntries(
          (progress.answers || []).map(item => [
            item.question_id,
            readSavedAnswer(initialPaper.questions.find(question => question.id === item.question_id)?.kind, item.answer_text),
          ]),
        );
        for (const [id, values] of Object.entries(pendingEdits.current)) {
          restoredAnswers[Number(id)] = values;
          if (!editedThisVisit.current.has(Number(id))) void persistAnswer(Number(id), values);
        }
        setStartedAt(progress.startedAt);
        setSeconds(remainingSeconds(progress.startedAt, initialPaper.duration, initialPaper.endAt));
        setAnswers(current => {
          for (const id of editedThisVisit.current) restoredAnswers[id] = current[id];
          return restoredAnswers;
        });
        if (!editedThisVisit.current.size) setIndex(getResumeIndex(initialPaper.questions, restoredAnswers));
      })
      .catch(() => {
        /* 保留本标签页的草稿，网络恢复后可继续保存。 */
      });
    return () => { active = false; };
  }, [initialAttemptId, initialStage, name, initialPaper, paper.id, phone, practice, persistAnswer]);

  useEffect(() => {
    if (practice || initialStage !== "answer" || attemptId) return;
    if (!name || !/^1\d{10}$/.test(phone)) return;
    startPublicExam(paper.id, { name, phone })
      .then(async (started) => {
        const runtimePaper = await loadExamPaper(String(paper.id), { attemptId: started.attemptId });
        setActiveQuestions(runtimePaper.questions);
        const questions = runtimePaper.questions;
        const restoredAnswers = Object.fromEntries(
          (started.answers || []).map((item) => [
            item.question_id,
            readSavedAnswer(
              questions.find(question => question.id === item.question_id)?.kind,
              item.answer_text,
            ),
          ]),
        );
        setAttemptId(started.attemptId);
        setAttemptNo(started.attemptNo || null);
        setStartedAt(started.startedAt);
        setSeconds(remainingSeconds(started.startedAt, paper.duration, paper.endAt));
        setAnswers(restoredAnswers);
        setIndex(getResumeIndex(questions, restoredAnswers));
        if (started.pendingReview || started.status === "PENDING_REVIEW" || started.status === "SUBMITTED") {
          window.location.replace(withTraining(`/kaoshi/${paper.id}/result?attemptId=${started.attemptId}`));
        }
      })
      .catch(() => {
        window.location.replace(withTraining(`/kaoshi/${paper.id}`));
      });
  }, [attemptId, initialStage, name, paper.id, phone, practice]);
  useEffect(() => {
    if (!restored || submitted || stage === "result") return;
    sessionStorage.setItem(
      draftKey,
      JSON.stringify({
        stage,
        name,
        phone,
        attemptId,
        startedAt,
        index,
        answers,
        pendingEdits: pendingEdits.current,
        seconds,
        submitted: false,
      }),
    );
  }, [
    restored,
    submitted,
    stage,
    name,
    phone,
    attemptId,
    startedAt,
    index,
    answers,
    seconds,
    draftKey,
  ]);
  useEffect(() => {
    if (stage !== "answer" || submitted) return;
    const update = () => {
      if (!practice && (paper.taskStatus === "ENDED" || paper.taskStatus === "DISABLED")) { setSeconds(0); return; }
      if (startedAt) setSeconds(remainingSeconds(startedAt, paper.duration, paper.endAt));
      else if (practice) setSeconds(value => Math.max(0, value - 1));
    };
    const timer = window.setInterval(update, 1000);
    window.addEventListener("focus", update);
    document.addEventListener("visibilitychange", update);
    return () => {
      window.clearInterval(timer);
      window.removeEventListener("focus", update);
      document.removeEventListener("visibilitychange", update);
    };
  }, [stage, submitted, startedAt, paper.duration, paper.endAt, paper.taskStatus, practice]);
  useEffect(() => {
    if (practice || stage === "result" || submitted) return;
    let active = true, pending = false;
    const refresh = async () => {
      if (pending) return;
      pending = true;
      try {
        const current = await loadExamPaper(paper.id);
        if (active) setRuntimeTiming({ endAt: current.endAt, taskStatus: current.taskStatus, trainingStartAt: current.trainingStartAt, trainingEndAt: current.trainingEndAt });
      } catch { /* Keep local countdown and retry on the next refresh. */ }
      finally { pending = false; }
    };
    void refresh();
    const timer = window.setInterval(refresh, 15000);
    window.addEventListener("focus", refresh);
    return () => { active = false; window.clearInterval(timer); window.removeEventListener("focus", refresh); };
  }, [practice, stage, submitted, attemptId, paper.id]);
  const updateAnswer = (selected: string[]) => {
    if (submitting || navigating || timedOut) return;
    // 切回后台页面到下一次计时刷新之间，也不能写入超时后的改选。
    if (!practice && startedAt && remainingSeconds(startedAt, paper.duration, paper.endAt) === 0) {
      setSeconds(0);
      return;
    }
    editedThisVisit.current.add(q.id);
    setAnswers(current => ({ ...current, [q.id]: selected }));
    void persistAnswer(q.id, selected);
  };
  const choose = (key: string) => updateAnswer([key]);
  const submitExpired = useCallback(async () => {
    if (!attemptId || submissionPending.current) return;
    submissionPending.current = true;
    setSubmitting(true);
    setTimeoutError("");
    setCardOpen(false);
    setConfirmOpen(false);
    try {
      await answerQueue.current;
      await submitPublicAttempt(attemptId);
      setSubmitted(true);
      sessionStorage.removeItem(draftKey);
      window.location.assign(withTraining(`/kaoshi/${initialPaper.id}/result?attemptId=${attemptId}`));
    } catch (error) {
      setTimeoutError(error instanceof Error ? error.message : "交卷失败，请重试");
    } finally {
      submissionPending.current = false;
      setSubmitting(false);
    }
  }, [attemptId, draftKey, initialPaper.id]);
  useEffect(() => {
    if (stage !== "answer" || !restored || !timedOut || submitted || !attemptId ||
        submitting || autoSubmittedAttempt.current === attemptId) return;
    autoSubmittedAttempt.current = attemptId;
    void submitExpired();
  }, [stage, restored, timedOut, submitted, attemptId, submitting, submitExpired]);
  const beginExam = useCallback(async () => {
    if (starting) return;
    entryTouched.current = true;
    if (entryBlocked) { Toast.warning(entryMessage); return; }
    if (!practice && (!name.trim() || !/^1\d{10}$/.test(phone))) {
      Toast.error("请填写正确的姓名和11位手机号");
      return;
    }
    setStarting(true);
    try {
      const entryQuery = new URLSearchParams(window.location.search);
      const trainingId = entryQuery.get("trainingId");
      const qrLogin = !learningPage && entryQuery.get("direct") !== "1" && entryQuery.get("fromLearner") !== "1";
      const loginEntry = qrLogin
        ? (trainingId && /^\d+$/.test(trainingId) ? `/training/${trainingId}` : `/kaoshi/${paper.id}`)
        : undefined;
      let eligibility: Awaited<ReturnType<typeof checkPublicExamEligibility>> | undefined;
      // 按已确认的学员身份查历史成绩，先于学习会话与开考请求。
      if (!practice && new URLSearchParams(window.location.search).has("trainingId")) {
        eligibility = await checkPublicExamEligibility(paper.id, { name, phone }, loginEntry);
        if (eligibility.attemptCount > 0) {
          // 点击学习页的“继续考试”与主动进入考试具有相同的含义。
          const direct = learningPage || new URLSearchParams(window.location.search).get("direct") === "1";
          const url = await entryResultUrl(paper.id, direct);
          if (url) { window.location.replace(url); return; }
        }
        if (!eligibility.inProgress) {
          const requiredLearning = await loadExamLearning(paper.id, name, phone);
          if (requiredLearning.videos.some(video => !video.optional && !video.completed) || requiredLearning.materials?.some(material => !material.completed)) {
            if (learningPage) setLearning(requiredLearning);
            else {
              window.location.assign(learningEntry(paper.id));
            }
            return;
          }
        }
      }
      const now = Date.now();
      if (paper.taskStatus === "DISABLED" || paper.taskStatus === "ENDED" || (paper.endAt && now >= Date.parse(paper.endAt))) throw new Error("考试已结束，不能继续答题");
      if (paper.startAt && now < Date.parse(paper.startAt)) throw new Error("考试尚未开始");
      // 先检查重考资格；服务端 start 接口仍会再次校验，防止并发或绕过前端。
      eligibility ??= await checkPublicExamEligibility(paper.id, { name, phone }, loginEntry);
      if (eligibility.pendingReview && eligibility.pendingAttemptId) {
        window.location.assign(withTraining(`/kaoshi/${paper.id}/result?attemptId=${eligibility.pendingAttemptId}`));
        return;
      }
      setRemainingAttempts(eligibility.remainingAttempts);
      // 续考和已用完次数的成绩跳转维持原逻辑；新答题实例必须先完成全部关联视频。
      if (eligibility.canStart && !eligibility.inProgress) {
        const requiredLearning = await loadExamLearning(paper.id, name, phone);
        if ((requiredLearning.videos.some(video => !video.optional && !video.completed) || requiredLearning.materials?.some(material => !material.completed))) {
          if (learningPage) setLearning(requiredLearning);
          else {
            window.location.assign(learningEntry(paper.id));
          }
          return;
        }
      }
      const started = await startPublicExam(paper.id, { name, phone });
      const runtimePaper = await loadExamPaper(String(paper.id), { attemptId: started.attemptId });
      setActiveQuestions(runtimePaper.questions);
      const questions = runtimePaper.questions;
      const restoredAnswers = Object.fromEntries(
        (started.answers || []).map((item) => [
          item.question_id,
          readSavedAnswer(
              questions.find(question => question.id === item.question_id)?.kind,
            item.answer_text,
          ),
        ]),
      );
      setAttemptId(started.attemptId);
      setAttemptNo(started.attemptNo || null);
      setStartedAt(started.startedAt);
      setSeconds(remainingSeconds(started.startedAt, paper.duration, paper.endAt));
      setAnswers(restoredAnswers);
      setIndex(getResumeIndex(questions, restoredAnswers));
      if (started.pendingReview || started.status === "PENDING_REVIEW" || started.status === "SUBMITTED") {
        setSubmitted(true);
        setRemainingAttempts(started.remainingAttempts || 0);
        sessionStorage.removeItem(draftKey);
        window.location.assign(
          withTraining(`/kaoshi/${paper.id}/result?attemptId=${started.attemptId}`),
        );
        return;
      }
      sessionStorage.setItem(
        draftKey,
        JSON.stringify({
          stage: "answer",
          name,
          phone,
          attemptId: started.attemptId,
          startedAt: started.startedAt,
          index: getResumeIndex(paper.questions, restoredAnswers),
          answers: restoredAnswers,
          seconds: remainingSeconds(started.startedAt, paper.duration, paper.endAt),
          submitted: false,
        }),
      );
      const query = new URLSearchParams({
        // 将本次随机抽题实例传给答题页，首屏直接加载固定的随机快照。
        attemptId: String(started.attemptId),
      });
      window.location.assign(withTraining(`/kaoshi/${paper.id}/answer?${query.toString()}`));
    } catch (error) {
      Toast.error(error instanceof Error ? error.message : "无法开始考试");
    } finally {
      setStarting(false);
    }
  }, [starting, entryBlocked, entryMessage, practice, name, phone, paper.id, paper.taskStatus, paper.endAt, paper.startAt, paper.totalScore, paper.passScore, paper.duration, paper.questions, learningPage, draftKey]);
  const submitAnswers = async () => {
    if (!practice && (!name.trim() || !/^1\d{10}$/.test(phone))) {
      Toast.error("请填写正确的姓名和11位手机号");
      return;
    }
    const unansweredIndex = paper.questions.findIndex(
      (question) => !isAnswered(answers[question.id]),
    );
    if (unansweredIndex >= 0 && (practice || seconds > 0)) {
      setIndex(unansweredIndex);
      Toast.error(`第 ${unansweredIndex + 1} 题未作答，请完成所有题目后再提交`);
      return;
    }
    if ((practice || seconds > 0) && !(await persistAnswer(q.id, answers[q.id] || []))) return;
    if (!practice) {
      try {
        if (!attemptId) throw new Error("考试记录不存在，请重新开始考试");
        await submitPublicAttempt(attemptId);
        setSubmitted(true);
        sessionStorage.removeItem(draftKey);
        window.location.assign(withTraining(`/kaoshi/${paper.id}/result?attemptId=${attemptId}`));
      } catch (error) {
        Toast.error(error instanceof Error ? error.message : "提交失败");
      }
      return;
    }
    setSubmitted(true);
    setStage("result");
    sessionStorage.removeItem(draftKey);
    // 在线自测属于临时练习，不写入 localStorage，避免关闭浏览器后继续保留。
    // sessionStorage 仅在当前标签页会话内有效，关闭标签页/浏览器后由浏览器清理。
    const old = JSON.parse(sessionStorage.getItem("aiquestion:records") || "[]");
    sessionStorage.setItem(
      "aiquestion:records",
      JSON.stringify([
        {
          title: paper.title,
          score,
          passed: score >= paper.passScore,
          date: new Date().toLocaleString(),
          name: name || "练习",
        },
        ...old,
      ]),
    );
    // 清理旧版本遗留的持久化自测记录，避免升级后仍显示历史数据。
    localStorage.removeItem("aiquestion:records");
  };
  const submit = async () => {
    if (timedOut) { await submitExpired(); return; }
    if (submissionPending.current) return;
    submissionPending.current = true;
    setSubmitting(true);
    try { await submitAnswers(); } finally { submissionPending.current = false; setSubmitting(false); setConfirmOpen(false); }
  };
  const requestSubmit = async () => {
    if (timedOut) { await submitExpired(); return; }
    if (navigating || submitting) return;
    setNavigating(true);
    const saved = (practice || seconds > 0) ? await persistAnswer(q.id, answers[q.id] || []) : true;
    setNavigating(false);
    if (!saved) return;
    const missing = paper.questions.findIndex(question => !isAnswered(answers[question.id]));
    if (missing >= 0 && (practice || seconds > 0)) {
      setIndex(missing); setCardOpen(false);
      Toast.warning(`第 ${missing + 1} 题未作答，请先完成`); return;
    }
    setCardOpen(false); setConfirmOpen(true);
  };
  const directStarted = useRef(false);
  useEffect(() => {
    if (practice || learningPage || initialStage !== "info" || !name || !phone || directStarted.current || new URLSearchParams(window.location.search).get("direct") !== "1") return;
    directStarted.current = true;
    void beginExam();
  }, [name, phone, practice, learningPage, initialStage, beginExam]);
  if (stage === "info" && learningPage) {
    if (entryBlocked) return <div className="h5-empty">{entryMessage}</div>;
    if (!learning) return <div className="flex flex-col gap-4 py-8 text-center"><p>{learningError || "正在恢复学习进度…"}</p>{learningError && <Button onClick={() => window.location.reload()}>重新加载</Button>}</div>;
    const returnFromLearning = () => {
      const query = new URLSearchParams(window.location.search);
      const trainingId = query.get("trainingId");
      const path = query.get("fromLearner") === "1" && trainingId && /^\d+$/.test(trainingId)
        ? `/learner/trainings/${trainingId}`
        : withTraining(reviewAttemptId ? `/kaoshi/${paper.id}/result?attemptId=${reviewAttemptId}` : `/kaoshi/${paper.id}`);
      window.location.assign(path);
    };
    return <ExamTrainingMaterials onDirectoryChange={setLearning} key={JSON.stringify([learning.token, learning.videos.map(video => video.id), learning.materials?.map(material => material.id)])} examId={paper.id} data={learning} starting={starting} onBack={returnFromLearning} onContinue={reviewAttemptId ? returnFromLearning : beginExam} continueLabel={reviewAttemptId ? "返回考试结果" : undefined} />;
  }
  if (stage === "info") return <Layout.Content className={compact ? "h5-form" : "h5-form h5-content"}>
    <Typography.Title heading={3} className="h5-section-title !text-base !mt-5 !mb-3">填写考生信息</Typography.Title><p className="h5-muted">{practice ? "无需登录，答完即可查看解析。" : "用于记录学习与成绩，请准确填写。"}</p>
    {!practice && <><label>姓名 <span>*</span><Input aria-label="姓名" size="large" maxLength={100} value={name} onChange={value => { entryTouched.current = true; setName(value); }} placeholder="请输入姓名" /></label><label>手机号 <span>*</span><Input aria-label="手机号" size="large" type="tel" maxLength={11} value={phone} onChange={value => { entryTouched.current = true; setPhone(value.trim()); }} placeholder="请输入11位手机号" /></label></>}
    <div className="h5-hint"><IconClock /><span>{entryBlocked ? entryMessage : "如关联培训材料，请完成学习后再参加考试。已完成的学习可直接进入考试。"}</span></div>
    <div className="h5-bottom h5-form-actions"><Button block theme="solid" size="large" className="h5-primary" loading={starting} disabled={starting || entryBlocked} onClick={beginExam}>{entryEnded ? "培训已结束" : entryPending ? "培训未开始" : starting ? "正在检查考试记录…" : practice ? "开始自测" : "确认信息，继续"}<IconArrowRight /></Button></div>
  </Layout.Content>;
  if (stage === "answer" && !q) return <div className="h5-empty">正在加载本次考试题目…</div>;
  if (stage === "result") return <ExamResultView paper={paper} score={score} passed={result?.passed ?? score >= paper.passScore} answers={answers} showAnswers={initialShowAnswers} grades={initialGrades} candidateName={initialCandidateName || name} candidatePhone={initialCandidatePhone || phone} attemptNo={initialAttemptNo ?? attemptNo ?? undefined} startedAt={initialStartedAt} submittedAt={initialSubmittedAt} remainingAttempts={remainingAttempts} attemptId={resultAttemptId} details={details} practice={practice} />;
  const picked = answers[q.id] || [];
  const options = q.options?.length
    ? q.options
    : q.kind === "judge"
      ? [
          { key: "A", text: "正确" },
          { key: "B", text: "错误" },
        ]
      : [];
  const time = `${String(Math.floor(seconds / 60)).padStart(2, "0")}:${String(seconds % 60).padStart(2, "0")}`;

  const moveTo = async (target: number) => {
    if (timedOut || navigating || submitting) return;
    setNavigating(true);
    try { if (await persistAnswer(q.id, picked)) { setIndex(target); setCardOpen(false); } }
    finally { setNavigating(false); }
  };
  const goNext = async () => {
    if (!isAnswered(picked)) { Toast.warning("请先完成本题后再进入下一题"); return; }
    await moveTo(Math.min(paper.questions.length - 1, index + 1));
  };
  const answeredCount = paper.questions.filter(question => isAnswered(answers[question.id])).length;
  const optionBody = (option: (typeof options)[number]) => <span className="h5-option-body"><span className="h5-option-key">{option.key}</span><span>{option.text}</span></span>;
  const answerCard = <div className="h5-answer-card-content">
    <div className="h5-answer-card-summary">
      <span>已答 <strong>{answeredCount}</strong> / {paper.questions.length} 题</span>
      <span>未答 <strong>{paper.questions.length - answeredCount}</strong> 题</span>
    </div>
    <div className="h5-answer-card-legend">
      <span><i className="answered" />已答</span>
      <span><i />未答</span>
      <span><i className="current" />当前题</span>
    </div>
    <div className="h5-card-grid">
      {paper.questions.map((question, i) => {
        const answered = isAnswered(answers[question.id]);
        return <Button key={question.id} aria-current={i === index ? "step" : undefined}
          aria-label={`第 ${i + 1} 题，${answered ? "已答" : "未答"}${i === index ? "，当前题" : ""}`}
          theme={answered ? "light" : "borderless"}
          className={`${answered ? "answered" : ""} ${i === index ? "current" : ""}`}
          disabled={timedOut || navigating || submitting} onClick={() => moveTo(i)}>{i + 1}</Button>;
      })}
    </div>
  </div>;
  const answerCardSubmit = <Button block size="large" theme="solid" onClick={requestSubmit}
    loading={submitting} disabled={navigating || submitting}>{timedOut ? (submitting ? "正在自动交卷…" : "重新提交") : "提交答卷"}</Button>;

  return <Layout.Content className="h5-answer-layout">
    <aside className="h5-desktop-answer-card"><h2 className="h5-section-title">答题卡</h2>{answerCard}<div className="h5-answer-card-footer">{answerCardSubmit}</div></aside>
    <div className="h5-answer-main">
    {timedOut && <div role={timeoutError ? "alert" : "status"} className="mx-6 mt-6 rounded-lg bg-amber-50 p-4 text-sm text-amber-800">
      <strong>考试时间已到，答案已锁定。</strong>
      <p className="mt-2">{timeoutError ? `自动交卷失败：${timeoutError}。请点击重新提交，已保存的答案不会丢失。` : "正在自动交卷，请稍候…"}</p>
      {timeoutError && <Button className="mt-3" onClick={submitExpired} loading={submitting}>重新提交</Button>}
    </div>}
    <div className="h5-exam-toolbar"><div className={`h5-timer ${seconds < 60 ? "urgent" : ""}`}><IconClock /><strong>{time}</strong><small>{timedOut ? "答题已结束" : "剩余时间"}</small></div><Button aria-label="打开答题卡" theme="borderless" className="h5-link" icon={<IconList />} onClick={() => setCardOpen(true)}>已答 {answeredCount}/{paper.questions.length}</Button></div>
    <Progress percent={(index + 1) / Math.max(1, paper.questions.length) * 100} showInfo={false} stroke="#60af91" style={{ height: 3 }} />
    <div className="h5-content h5-answer-content"><div className="h5-question-meta"><span className="h5-tag">{questionLabels[q.kind]}</span><span>本题 {q.score || 0} 分</span><b>{String(index + 1).padStart(2, "0")} <small>/ {String(paper.questions.length).padStart(2, "0")}</small></b></div>
      <h1 className="h5-question" id="exam-question-title">{q.title}</h1><p className="h5-muted">{q.kind === "short" ? "请在下方输入答案" : q.kind === "multi" ? "请选择所有符合题意的选项" : "请选择一个正确答案"}</p>
      {q.kind === "short" ? <TextArea aria-labelledby="exam-question-title" rows={7} maxLength={10000} value={picked[0] || ""} disabled={timedOut || navigating || submitting} onChange={value => updateAnswer(value ? [value] : [])} /> : q.kind === "multi" ? <CheckboxGroup aria-labelledby="exam-question-title" className="h5-answer-options" value={picked} disabled={timedOut || navigating || submitting} onChange={values => updateAnswer(values.map(String))}>{options.map(option => <Checkbox key={option.key} value={option.key}>{optionBody(option)}</Checkbox>)}</CheckboxGroup> : <RadioGroup aria-labelledby="exam-question-title" className="h5-answer-options" value={picked[0]} disabled={timedOut || navigating || submitting} onChange={e => choose(String(e.target.value))}>{options.map(option => <Radio key={option.key} value={option.key}>{optionBody(option)}</Radio>)}</RadioGroup>}
      <p className="h5-save"><IconTick />作答后自动保存，请保持网络连接</p>
    </div>
    <div className="h5-bottom"><div className="h5-actions"><Button style={{ flex: 1 }} size="large" className="h5-secondary" disabled={timedOut || index === 0 || navigating || submitting} onClick={() => moveTo(Math.max(0, index - 1))}>上一题</Button>{index < paper.questions.length - 1 && (practice || seconds > 0) ? <Button style={{ flex: 1 }} size="large" theme="solid" className="h5-primary" loading={navigating} disabled={submitting} onClick={goNext}>下一题 <IconArrowRight /></Button> : <Button style={{ flex: 1 }} size="large" theme="solid" className="h5-primary" loading={submitting} disabled={navigating} onClick={requestSubmit}>{timedOut ? (submitting ? "正在自动交卷…" : "重新提交") : "提交答卷"}</Button>}</div><Button theme="borderless" className="h5-link" onClick={() => setCardOpen(true)}>查看答题卡 · 检查并交卷</Button></div>
    </div>
    <Modal centered bodyStyle={{ maxHeight: "calc(100vh - 260px)", overflowY: "auto", paddingBottom: 8 }} title="答题卡" visible={cardOpen} className="h5-modal-root" modalContentClass="h5-modal" width={480} style={{ maxWidth: "calc(100vw - 32px)" }} footer={answerCardSubmit} onCancel={() => setCardOpen(false)}>{answerCard}</Modal>
    <Modal centered bodyStyle={{ maxHeight: "calc(100dvh - 240px)", overflowY: "auto" }} title="确认提交答卷？" visible={confirmOpen} className="h5-modal-root" modalContentClass="h5-modal" style={{ width: "min(440px, calc(100vw - 28px))" }} okText="确认提交" cancelText="继续检查" confirmLoading={submitting} cancelButtonProps={{ disabled: submitting }} closable={!submitting} maskClosable={!submitting} onCancel={() => { if (!submitting) setConfirmOpen(false); }} onOk={submit}><p className="h5-muted">已完成 {answeredCount} / {paper.questions.length} 道题目。提交后将结束本次考试，无法修改答案。</p>{seconds === 0 && <p className="h5-muted">考试时间已到，请提交当前答卷。</p>}</Modal>
  </Layout.Content>;
}
