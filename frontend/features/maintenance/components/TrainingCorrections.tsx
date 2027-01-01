"use client";

import { useEffect, useRef, useState } from "react";
import { Button, Checkbox, Modal, Select, Toast } from "@douyinfe/semi-ui";
import { apiClient } from "@/lib/api/client";
import { getTraining, type Training, type TrainingAudienceScope } from "@/features/trainings/api";
import { forgetExpiredUploads, prepareDraftVideo } from "@/features/trainings/video-upload";
import { formatDuration } from "@/lib/duration";
import type { Options, RecoveryChange, RecoveryResult } from "../api";

type Kind = "SCOPE" | "VIDEO" | "VIDEO_HOURS" | "TIME";
const labels: Record<Kind, string> = { SCOPE: "调整学习范围", VIDEO: "补传培训视频", VIDEO_HOURS: "补录视频学时", TIME: "调整培训时间" };
const scopeLabels = { ALL: "全部在用员工", DEPARTMENT: "指定部门", USERS: "指定学员" };
type Times = { startAt?: string; endAt?: string; examStartAt?: string; examEndAt?: string };
type Impact = {
  before?: Times & TrainingAudienceScope; after?: Times & TrainingAudienceScope;
  counts?: { added: number; removed: number; retained: number };
  title?: string; optionalCount?: number; requiredCount?: number;
  duration?: number;
  credits?: {employeeId: number; name: string; before: number; added: number; after: number}[];
  syncExam?: boolean; pastDeadline?: boolean; overdueBefore?: number; overdueAfter?: number;
  ongoingAttempts?: number; ongoingLearners?: number;
  affectedTrainings?: {id: number; name: string}[]; warnings?: string[];
};
type Preview = {id: string; expiresAt: number; impact: Impact};
type Entry = { id: string; reason: string; appliedAt: number; operatorId: number } & (
  | { kind: Kind; impact: Impact }
  | { kind: "RECOVERY"; impact: RecoveryResult }
);
const field = "w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm";
function message(e: unknown) { return e instanceof Error ? e.message : "请求失败，请稍后重试"; }
function formatTime(value?: string) { return value?.replace("T", " ") || "未设置"; }
function describeScope(scope: TrainingAudienceScope | undefined, options: Options) {
  if (!scope?.type) return "未设置";
  if (scope.type === "ALL") return scopeLabels.ALL;
  const targets = scope.type === "DEPARTMENT" ? options.departments : options.employees;
  const names = new Map(targets.map(t => [t.id, t.name]));
  return scopeLabels[scope.type] + " · " + scope.ids.map(id => names.get(id) || '#' + id).join("、");
}
function Summary({ kind, impact: p, options }: {kind: Kind; impact: Impact; options: Options}) {
  if (kind === "SCOPE") return <div>
    <p>{describeScope(p.before, options)} → {describeScope(p.after, options)}</p>
    <p>新增 {p.counts?.added} 人，移出 {p.counts?.removed} 人，范围外因已有记录保留 {p.counts?.retained} 人。</p>
  </div>;
  if (kind === "VIDEO") return <div><p>{p.title}</p><p>需要补看 {p.requiredCount} 人，自愿补看 {p.optionalCount} 人。</p></div>;
  if (kind === "VIDEO_HOURS") return <div>
    <p>{p.title} · 视频时长 {formatDuration(p.duration)}</p>
    <p>整体已完成 {p.credits?.length ?? 0} 人，本次需补录 {p.credits?.filter(c => c.added > 0).length ?? 0} 人。</p>
    {!!p.credits?.length && <div className="max-h-72 overflow-auto"><table className="w-full text-left text-sm">
      <thead><tr><th>学员</th><th>视频原学时</th><th>本次补录</th><th>补后学时</th></tr></thead>
      <tbody>{p.credits.map(c => <tr key={c.employeeId}><td>{c.name}（{c.employeeId}）</td>
        <td>{formatDuration(c.before)}</td><td>{formatDuration(c.added)}</td><td>{formatDuration(c.after)}</td></tr>)}</tbody>
    </table></div>}
  </div>;
  return <div className="space-y-1">
    <p>开始（北京时间）　{formatTime(p.before?.startAt)} → {formatTime(p.after?.startAt)}</p>
    <p>截止（北京时间）　{formatTime(p.before?.endAt)} → {formatTime(p.after?.endAt)}</p>
    <p>逾期未完成人数　{p.overdueBefore} → {p.overdueAfter}</p>
    {p.pastDeadline && <p className="font-semibold text-red-700">确认后培训将立即结束。</p>}
    {p.syncExam && <><p>考试开始　{formatTime(p.before?.examStartAt)} → {formatTime(p.after?.examStartAt)}</p>
      <p>考试截止　{formatTime(p.before?.examEndAt)} → {formatTime(p.after?.examEndAt)}</p>
      <p>关联培训　{p.affectedTrainings?.map(t => t.name).join("、")}</p></>}
    {p.warnings?.map(w => <p className="text-amber-800" key={w}>{w}</p>)}
  </div>;
}

function Editor({ id, options, onBusy, recovery }: {id: number; options: Options; onBusy: (v:boolean) => void; recovery?: RecoveryChange}) {
  const base = `/management/maintenance/trainings/${id}/corrections`;
  const [course, setCourse] = useState<Training>();
  const [history, setHistory] = useState<Entry[]>([]);
  const [historyError, setHistoryError] = useState("");
  const [revision, setRevision] = useState(0);
  const [kind, setKind] = useState<Kind>("SCOPE");
  const [scope, setScope] = useState<TrainingAudienceScope>({type:"ALL",ids:[]});
  const [start, setStart] = useState("");
  const [end, setEnd] = useState("");
  const [sync, setSync] = useState(false);
  const [reason, setReason] = useState("");
  const [videos, setVideos] = useState<{id:number; title:string}[]>([]);
  const [videoId, setVideoId] = useState<number>();
  const [file, setFile] = useState<File>();
  const [preview, setPreview] = useState<Preview>();
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [progress, setProgress] = useState("");
  const [fileKey, setFileKey] = useState(0);
  const upload = useRef<AbortController | null>(null);
  const running = useRef(false);
  useEffect(() => () => upload.current?.abort(), []);
  useEffect(() => {
    let active = true;
    setCourse(undefined); setError("");
    getTraining(id).then(t => {
      if (!active) return;
      setCourse(t); setScope(t.audience ?? {type:"ALL", ids:[]});
      setStart(t.startAt ?? ""); setEnd(t.endAt ?? "");
    }).catch(e => { if (active) setError(message(e)); });
    return () => { active = false; };
  }, [id, revision]);
  // 恢复只递增一次培训版本。跨版本时保留原表单的并发校验，不接管其他管理员的变更。
  useEffect(() => {
    if (recovery?.trainingId !== id) return;
    setPreview(undefined);
    setCourse(current => current && current.version === recovery.previousVersion
      ? { ...current, version: current.version + 1 } : current);
  }, [id, recovery]);
  // Refresh the audit trail independently so recovery cannot reset a correction draft.
  useEffect(() => {
    let active = true;
    setHistoryError("");
    apiClient.get<Entry[]>(base).then(entries => {
      if (active) setHistory(entries);
    }).catch(e => { if (active) setHistoryError(message(e)); });
    return () => { active = false; };
  }, [base, revision, recovery]);
  useEffect(() => {
    if (kind !== "VIDEO_HOURS") return;
    let active = true;
    apiClient.get<{id:number; title:string}[]>(base + "/supplemental-videos").then(rows => {
      if (active) setVideos(rows);
    }).catch(e => { if (active) setError(message(e)); });
    return () => { active = false; };
  }, [base, kind, revision]);
  function working(value: boolean) { running.current = value; setBusy(value); onBusy(value); }
  async function inspect() {
    if (running.current || !course) return;
    working(true); setError(""); setPreview(undefined);
    try {
      let uploadId: string | undefined;
      if (kind === "VIDEO") {
        if (!file?.size || !/\.(mp4|webm)$/i.test(file.name)) throw new Error("请选择有效的 MP4 或 WebM 文件");
        upload.current = new AbortController();
        const ticket = await prepareDraftVideo(file, p => {
          setProgress(p.phase === "uploading" ? `上传中 ${Math.floor((p.confirmedBytes ?? p.uploadedBytes) / p.totalBytes * 100)}%` : "正在核对暂存视频");
        }, upload.current.signal);
        uploadId = await ticket.text();
      }
      const data = await apiClient.post<Preview>(base + "/preview", { kind, reason: reason.trim(), version: course.version,
        ...(kind === "SCOPE" ? { scope } : kind === "TIME" ? {startAt: start || null, endAt: end || null, syncExam: sync} : kind === "VIDEO_HOURS" ? {videoId} : {uploadId}) });
      setPreview(data);
    } catch(e) { if (file) forgetExpiredUploads(e, [file]); setError(message(e)); Toast.error(message(e)); }
    finally { working(false); setProgress(""); upload.current = null; }
  }
  async function execute() {
    if (running.current || !preview) return;
    working(true); setError("");
    try {
      const result = await apiClient.post<{videoId?:number}>(base + "/" + preview.id + "/execute", {}, {timeout: 90000});
      Toast.success("培训纠错已生效"); setPreview(undefined); setReason(""); setFile(undefined);
      if (kind === "VIDEO" && result.videoId) {
        setVideoId(result.videoId); setKind("VIDEO_HOURS");
      }
      setFileKey(k => k+1); setSync(false); setRevision(v => v+1);
    } catch(e) {
      if (file) forgetExpiredUploads(e, [file]);
      setError(message(e)); Toast.error(message(e));
    } finally { working(false); }
  }
  const choices = scope.type === "DEPARTMENT" ? options.departments : options.employees;
  return <div className="space-y-3">
    {course && <><Select aria-label="纠错项目" value={kind} disabled={busy} onChange={v => { setKind(v as Kind); setError(""); }}
      optionList={Object.entries(labels).map(([value,label]) => ({value,label}))} />
      {kind === "SCOPE" && <div className="space-y-2">
        <p>当前范围　{describeScope(course.audience, options)}</p>
        <Select aria-label="新的学习范围" disabled={busy} value={scope.type}
          optionList={Object.entries(scopeLabels).map(([value,label]) => ({value,label}))}
          onChange={v => setScope({type:v as TrainingAudienceScope["type"],ids:[]})}/>
        {scope.type !== "ALL" && <Select multiple filter disabled={busy} style={{width:"100%"}} aria-label="选择新的范围成员"
          value={scope.ids} onChange={v => setScope({...scope, ids:v as number[]})}
          optionList={choices.map(t => ({label:`${t.name}（${t.id}）`,value:t.id}))}/>}
      </div>}
      {kind === "VIDEO" && <div><input key={fileKey} type="file" accept=".mp4,.webm" aria-label="选择补传视频" disabled={busy} onChange={e => setFile(e.target.files?.[0])}/>
        <p className="mt-2 text-sm">已完成培训或已进入考试的学员可自愿补看，其他学员需看完才能考试。</p></div>}
      {kind === "VIDEO_HOURS" && <div className="space-y-2">
        <Select aria-label="选择补录学时的视频" placeholder="选择已补传的视频" value={videoId} disabled={busy}
          optionList={videos.map(v => ({value:v.id,label:v.title}))} onChange={v=>setVideoId(Number(v))}/>
        <p className="text-sm">按所选视频的完整时长，为整体已完成的学员补足该视频的有效学时。</p>
      </div>}
      {kind === "TIME" && <div className="space-y-3"><div className="grid gap-3 sm:grid-cols-2">
        <label>培训开始（北京时间）<input type="datetime-local" step="any" className={field} value={start} disabled={busy} onChange={e=>setStart(e.target.value)} /></label>
        <label>培训截止（北京时间）<input type="datetime-local" step="any" className={field} value={end} disabled={busy} onChange={e=>setEnd(e.target.value)} /></label>
      </div>{course.assessmentId && <Checkbox checked={sync} disabled={busy} onChange={e=>setSync(!!e.target.checked)}>同步关联考试的开始和截止时间</Checkbox>}</div>}
      <label className="block">修改原因<input className={field} value={reason} maxLength={300} disabled={busy} onChange={e=>setReason(e.target.value)}/></label>
      <Button theme="solid" disabled={busy || !reason.trim() || (kind === "VIDEO" && !file) || (kind === "VIDEO_HOURS" && !videoId) || (kind === "SCOPE" && scope.type !== "ALL" && !scope.ids.length)}
        loading={busy} onClick={()=>void inspect()}>{progress || "预览本次修改"}</Button></>}
    {error && <p role="alert" className="text-red-700">{error} <Button disabled={busy} onClick={()=>{setPreview(undefined);setRevision(v=>v+1);}}>刷新培训</Button></p>}
    {!course && !error && <p>正在读取培训…</p>}
    {preview && <Modal title={`确认${labels[kind]} · ${course?.name ?? ""}`} visible okButtonProps={{disabled: kind === "VIDEO_HOURS" && !preview.impact.credits?.some(c => c.added > 0)}} confirmLoading={busy} okText="确认修改"
      onOk={()=>void execute()} onCancel={()=>{if(!busy)setPreview(undefined);}}>
      <Summary kind={kind} impact={preview.impact} options={options}/><p className="mt-2">原因　{reason}</p>
      {error && <p role="alert" className="mt-2 text-red-700">{error}</p>}
    </Modal>}
    {historyError && <p role="alert" className="text-amber-800">纠错记录未能刷新，{historyError}</p>}
    {history.length>0 && <details><summary>最近纠错记录（{history.length}）</summary>{history.map(h=><article key={h.id} className="border-b py-2 text-sm">
      <p>{new Date(h.appliedAt).toLocaleString("zh-CN",{timeZone:"Asia/Shanghai"})}（北京时间） · {h.kind === "RECOVERY" ? "恢复历史学习记录" : labels[h.kind]} · 操作人 ID {h.operatorId}</p>
      {h.kind === "RECOVERY" ? <>
        {h.impact.totals ? <>
          <p>已处理 {h.impact.restored} 人，历史学时 {h.impact.totals.historicalCount} 人（{formatDuration(h.impact.totals.historicalSeconds)}），
            按片长折算 {h.impact.totals.estimatedCount} 人（{formatDuration(h.impact.totals.estimatedSeconds)}），
            仅恢复状态 {h.impact.totals.statusOnlyCount} 人。</p>
          {h.impact.duration && <p className="break-words">原视频时长 {h.impact.duration.seconds} 秒 · 片长来源　{h.impact.duration.source}</p>}
        </> : <p>已恢复 {h.impact.restored} 人，其中 {h.impact.withHours} 人补回了历史学时。</p>}
        <p>旧视频 ID {h.impact.oldVideoId} · 当前视频 ID {h.impact.currentVideoId}</p>
      </> : <Summary kind={h.kind} impact={h.impact} options={options}/>}
      <p>原因　{h.reason}</p></article>)}</details>}
  </div>;
}
export function TrainingCorrections({options, recovery}: {options: Options; recovery?: RecoveryChange}) {
  const [id,setId] = useState<number>();
  const [busy,setBusy] = useState(false);
  return <section className="space-y-4 rounded-2xl border border-slate-200 bg-white p-5 sm:p-6" aria-label="进行中培训纠错">
    <h2 className="text-lg font-semibold">进行中培训纠错</h2>
    <Select aria-label="选择待纠错培训" disabled={busy} filter style={{width:"100%"}} value={id}
      placeholder="选择培训" optionList={options.trainings.map(t=>({label:t.name,value:t.id}))} onChange={v=>setId(Number(v))}/>
    {id && <Editor key={id} id={id} options={options} onBusy={setBusy} recovery={recovery?.trainingId === id ? recovery : undefined}/>}
  </section>;
}
