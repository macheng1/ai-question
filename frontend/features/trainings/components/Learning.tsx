"use client";
import { useEffect, useState } from "react";
import { useRouter, useSearchParams } from "next/navigation";
import { Banner, Button, Card, Form, Image, Layout, Spin, Tag, Toast, Tooltip } from "@douyinfe/semi-ui";
import { IconArrowLeft, IconTickCircle, IconHelpCircleStroked, IconPlay, IconFile, IconImage } from "@douyinfe/semi-icons";
import { apiClient } from "@/lib/api/client";
import { CourseWorkspace } from "./CourseWorkspace";
import { loadExamLearning, type ExamLearning } from "./ExamTrainingVideos";
import { trainingCategories } from "../api";
import "./learning.css";
import { useLearnerStore } from "@/features/auth/store";
import { mayLeaveLearning } from "../progress-navigation";
import { TrainingReview } from "./TrainingReview";
type Course = { assessmentId?: number; name: string; description: string; category: string; requirementType: string; surveyEnabled: boolean };
export function Learning({ id }: { id: string }) {
  const router = useRouter();
  const search = useSearchParams();
  const mode = search.get("review") === "1" ? "review" : search.get("exam") === "1" ? "exam" : search.get("resume") === "1" ? "resume" : "entry";
  const fromLearner = search.get("fromLearner") !== "0" && mode !== "entry";
  const [course, setCourse] = useState<Course>();
  const [learning, setLearning] = useState<ExamLearning>();
  const [identity, setIdentity] = useState({ name: "", phone: "" });
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [reload,setReload] = useState(0);
  const [directoryVersion,setDirectoryVersion] = useState(0);
  const [preferredEntry,setPreferredEntry] = useState<string>();
  const showDirectory = (data: ExamLearning, selected?: string) => {
    setPreferredEntry(selected);
    setLearning(data);
    setDirectoryVersion(n => n + 1);
  };
  const [done, setDone] = useState(false);
  const [reviewOnly, setReviewOnly] = useState(false);
  useEffect(() => {
    const controller = new AbortController();
    setCourse(undefined);
    setLearning(undefined);
    setDone(false);
    setReviewOnly(false);
    setError("");
    apiClient.get<Course>(`/public/trainings/${id}/exam`, undefined, { signal: controller.signal }).then(data => {
      if (controller.signal.aborted) return;
      if (mode === "review") {
        setReviewOnly(true);
        setCourse(data);
      } else if (mode === "exam") {
        const person = useLearnerStore.getState().user;
        if (!data.assessmentId) { setError("本培训未安排考试"); return; }
        if (!person?.name || !person.phone) {
          router.replace(fromLearner ? "/learner-login" : `/kaoshi/${data.assessmentId}?trainingId=${id}&reauth=1`);
          return;
        }
        router.replace(`/kaoshi/${data.assessmentId}?trainingId=${id}&direct=1&fromLearner=${fromLearner ? 1 : 0}`);
      } else if (mode === "resume") {
        const person = useLearnerStore.getState().user;
        if (!person?.name || !person.phone) { router.replace("/learner-login"); return; }
        if (data.assessmentId) {
          const query = new URLSearchParams({ trainingId: id, fromLearner: "1" });
          router.replace(`/kaoshi/${data.assessmentId}/learning?${query}`);
        } else {
          setIdentity({ name: person.name, phone: person.phone });
          loadExamLearning(String(-Number(id)), person.name, person.phone)
            .then(result => { if (!controller.signal.aborted) { setLearning(result); setCourse(data); } })
            .catch(e => { if (!controller.signal.aborted) setError(e.message || "材料加载失败"); });
        }
      } else if (data.assessmentId) router.replace(`/kaoshi/${data.assessmentId}?trainingId=${id}`); else setCourse(data);
    }).catch(e => { if (!controller.signal.aborted) setError(e.message); });
    return () => controller.abort();
  }, [id, router, mode, reload, fromLearner]);
  const enter = async (person: typeof identity, loginEntry?: string) => {
    setBusy(true); setError("");
    try { showDirectory(await loadExamLearning(String(-Number(id)), person.name, person.phone, loginEntry)); setIdentity(person); setDone(false); }
    catch (e) { Toast.error(e instanceof Error ? e.message : "进入学习失败"); }
    finally { setBusy(false); }
  };
  const backToTraining = () => router.push(`/learner/trainings/${id}`);
  const leaveLearning = async () => { try { if(await mayLeaveLearning(undefined,undefined,m=>Toast.warning(m)))backToTraining(); } catch(e) { Toast.error(e instanceof Error?e.message:"进度保存失败，请重试"); } };
  return <Layout className="course-learning min-h-screen"><Layout.Header className="border-b border-slate-200 bg-white"><div className="mx-auto grid min-h-16 max-w-[1280px] grid-cols-[1fr_auto_1fr] items-center gap-3 px-4 sm:px-6"><span className="flex items-center gap-2 justify-self-start"><Image src="/casela-logo.png" alt="CASELA Technologies" width={113} height={30} preview={false} /><span className="hidden text-sm sm:inline">e-learning</span></span><span className="whitespace-nowrap font-semibold">培训学习</span>{(learning || done || reviewOnly || error || mode !== "entry") && <Button className="justify-self-end" theme="borderless" type="tertiary" icon={<IconArrowLeft />} onClick={leaveLearning}>返回</Button>}</div></Layout.Header>
    <Layout.Content className="mx-auto w-full max-w-[1280px] px-4 py-6 sm:px-6 sm:py-10">
      {error && <Banner className="!mb-5" type="danger" description={error}>{!course && <Button onClick={()=>setReload(n=>n+1)}>重试加载</Button>}</Banner>}
      {!course ? <div className="flex min-h-64 flex-col items-center justify-center gap-3">{!error && <><Spin size="large" /><p className="text-sm text-slate-500">正在加载培训…</p></>}</div> : reviewOnly ? <TrainingReview id={id} course={course} onBack={backToTraining} /> : done ? <Card className="!mx-auto max-w-xl"><div className="flex flex-col items-center gap-6 px-2 py-8 text-center sm:px-8"><IconTickCircle className="text-emerald-700" size="extra-large" /><div><h1 className="text-2xl font-semibold">培训学习已完成</h1><p className="mt-3 text-slate-500">你已完成本次培训的必学材料</p></div><div className="w-full rounded-lg bg-slate-50 p-5"><strong>{course.name}</strong><p className="mt-3 text-sm text-slate-500">必学材料已完成 · 进度已保存</p></div>{course.surveyEnabled && <Button block size="large" theme="solid" onClick={() => router.push(`/training/${id}/survey`)}>填写满意度评估</Button>}<Button block size="large" loading={busy} onClick={() => router.push(`/training/${id}?review=1&fromLearner=${fromLearner ? 1 : 0}`)}>回看培训材料</Button><Button block size="large" onClick={() => router.push("/learner")}>返回个人中心</Button></div></Card> : learning ? <CourseWorkspace key={directoryVersion} preferredEntry={preferredEntry} onDirectoryChange={showDirectory} id={id} data={learning} busy={busy} onBack={backToTraining} onComplete={async () => { setBusy(true); setError(""); try { await apiClient.post(`/public/courses/${id}/complete`, { token: learning.token }); setDone(true); } catch (e) { Toast.error(e instanceof Error ? e.message : "完成校验失败");
          if (e instanceof Error && e.message.includes("请先完成全部培训材料学习")) await enter(identity); } finally { setBusy(false); } }} /> : <div className="grid items-start gap-6 lg:grid-cols-[minmax(0,1fr)_360px]"><Card className="course-overview"><div className="flex flex-col gap-6 p-1 sm:p-4"><div className="flex flex-wrap gap-2"><Tag color="green">{trainingCategories.find(c => c.value === course.category)?.label || "未分类"}</Tag><Tag>{course.requirementType === "ELECTIVE" ? "选修" : "必修"}</Tag><Tag>独立培训</Tag></div><h1 className="break-words text-2xl font-semibold leading-relaxed sm:text-3xl">{course.name}</h1><p className="whitespace-pre-wrap break-words leading-7 text-slate-500">{course.description || "请按照学习目录完成本次培训材料。"}</p><div className="grid grid-cols-3 gap-3 rounded-lg bg-slate-50 p-4 text-center text-sm"><span><IconPlay /><span className="mt-2 block">视频学习</span></span><span><IconFile /><span className="mt-2 block">文档阅读</span></span><span><IconImage /><span className="mt-2 block">图片学习</span></span></div><div className="border-t border-slate-100 pt-5"><h2 className="font-semibold">学习流程</h2><ol className="mt-4 flex flex-col gap-3 text-sm text-slate-500"><li>1. 填写姓名和手机号，确认学习资格</li><li>2. 查看学习目录，完成本次培训材料</li><li>3. 提交培训完成{course.surveyEnabled ? "，填写满意度评估" : ""}</li></ol></div></div></Card><Card className="course-identity"><div className="flex items-center gap-2"><h2 className="text-lg font-semibold">开始学习</h2><Tooltip content="请填写当前员工档案中的姓名和手机号。改名或换号后，使用新信息仍可继续原来的学习进度。"><Button theme="borderless" type="tertiary" icon={<IconHelpCircleStroked />} aria-label="学习身份说明" /></Tooltip></div><Form initValues={identity} onSubmit={values => void enter({ name: String(values.name).trim(), phone: String(values.phone).trim() }, `/training/${id}`)}><Form.Input field="name" label="姓名" placeholder="请输入姓名" rules={[{ required: true, whitespace: true, message: "请输入姓名" }]} /><Form.Input field="phone" label="手机号" placeholder="请输入手机号" rules={[{ required: true, message: "请输入手机号" }, { pattern: /^1\d{10}$/, message: "请输入正确的手机号" }]} /><Button htmlType="submit" theme="solid" size="large" block loading={busy} className="!mt-4">开始 / 继续学习</Button></Form><p className="mt-4 text-center text-xs leading-6 text-slate-500">自动保存学习进度，退出后可继续</p></Card></div>}
    </Layout.Content></Layout>;
}
