"use client";

import { useEffect, useState } from "react";
import { Button, Checkbox, Input, Select, Spin, Toast } from "@douyinfe/semi-ui";
import { maintenanceApi, type FilterValues, type CleanupKind, type Operation, type Options, type Preview, type RecoveryChange } from "../api";

import { RetakePicker, RetakeDetails } from "./RetakePicker";
import { EmployeeRestore } from "./EmployeeRestore";
import { EffectiveDateBackfill } from "./EffectiveDateBackfill";
import { LearningRecovery } from "./LearningRecovery";
import { TrainingCorrections } from "./TrainingCorrections";
import { HrCallbackFailures } from "./HrCallbackFailures";
import { TrainingExamTransfer } from "./TrainingExamTransfer";
import { MaintenanceFilters, FilterSummary } from "./MaintenanceFilters";

const labels: Record<CleanupKind, string> = {
  AFTER_PASS: "清理首次通过后的重考成绩", TRAININGS: "清理指定培训", DEPARTMENT: "清理部门学员", EMPLOYEES: "清理指定学员", ENTERPRISE: "清空本企业业务",
};
const errorText = (e: unknown) => e instanceof Error ? e.message : "请求失败，请稍后重试";
const panel = "rounded-2xl border border-slate-200 bg-white p-5 sm:p-6";

export function MaintenancePage() {
  const [options, setOptions] = useState<Options>();
  const [history, setHistory] = useState<Operation[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState("");
  const [kind, setKind] = useState<CleanupKind>("TRAININGS");
  const [attemptIds, setAttemptIds] = useState<number[]>([]);
  const [retakeRevision, setRetakeRevision] = useState(0);
  const [recovery, setRecovery] = useState<RecoveryChange>();
  const [trainingIds, setTrainingIds] = useState<number[]>([]);
  const [departmentId, setDepartmentId] = useState<number | null>(null);
  const [employeeIds, setEmployeeIds] = useState<number[]>([]);
  const [employeeMode, setEmployeeMode] = useState<"RECORDS_ONLY" | "WITH_EMPLOYEES">("RECORDS_ONLY");
  const [filters, setFilters] = useState<FilterValues>({});
  const hasFilters = Object.values(filters).some(value => !!value?.trim());
  const [idText, setIdText] = useState("");
  const people = kind === "DEPARTMENT" || kind === "EMPLOYEES";
  function applyIds() {
    const parts = idText.trim().split(/[\s,，]+/).filter(Boolean);
    if (!parts.length || parts.length > 100 || parts.some(p => !/^[1-9]\d*$/.test(p) || !Number.isSafeInteger(Number(p)))) {
      Toast.error("请输入正整数编号，以逗号或空格分隔，每次最多 100 个"); return;
    }
    const ids = [...new Set(parts.map(Number))];
    if (kind === "TRAININGS") setTrainingIds(ids); else setEmployeeIds(ids);
    invalidate(); setIdText("");
  }
  const [preview, setPreview] = useState<Preview>();
  const [busy, setBusy] = useState<"preview" | "execute" | null>(null);
  const [confirmation, setConfirmation] = useState("");
  const [acknowledged, setAcknowledged] = useState(false);
  const [result, setResult] = useState<Operation>();
  const [now, setNow] = useState(Date.now());

  async function load() {
    setLoading(true); setLoadError("");
    try {
      const [data, operations] = await Promise.all([maintenanceApi.options(), maintenanceApi.history()]);
      setOptions(data); setHistory(operations);
    } catch (e) { setLoadError(errorText(e)); }
    finally { setLoading(false); }
  }
  useEffect(() => { void load(); }, []);
  useEffect(() => { const timer = setInterval(() => setNow(Date.now()), 1000); return () => clearInterval(timer); }, []);
  function invalidate() { setPreview(undefined); setConfirmation(""); setAcknowledged(false); setResult(undefined); }
  async function makePreview() {
    invalidate(); setBusy("preview");
    try { setPreview(await maintenanceApi.preview({ kind, attemptIds: kind === "AFTER_PASS" ? attemptIds : undefined, trainingIds: kind === "TRAININGS" ? trainingIds : [], departmentId: people ? departmentId : null, employeeIds: kind === "EMPLOYEES" ? employeeIds : [], employeeMode: people ? employeeMode : undefined, filters: kind !== "ENTERPRISE" && hasFilters ? filters : undefined })); }
    catch (e) { Toast.error(errorText(e)); }
    finally { setBusy(null); }
  }
  async function execute() {
    if (!preview || busy || confirmation !== preview.confirmation || !acknowledged || preview.expiresAt <= Date.now()) return;
    setBusy("execute");
    try {
      const operation = await maintenanceApi.execute(preview.id, confirmation);
      setResult(operation); setPreview(undefined); setConfirmation(""); setAcknowledged(false);
      Toast.success("清理完成，管理员账号和密码已保留");
      await load(); setAttemptIds([]); setRetakeRevision(n => n + 1); setTrainingIds([]); setEmployeeIds([]); setDepartmentId(null);
    } catch (e) {
      Toast.error(`${errorText(e)}。请刷新操作记录核对结果，不要重复创建清理任务。`);
      // A lost HTTP response does not mean the transaction failed; consult its durable result.
      try {
        const operations = await maintenanceApi.history(); setHistory(operations);
        const completed = operations.find(o => o.id === preview.id && o.status === "SUCCEEDED");
        if (completed) { setResult(completed); setPreview(undefined); setAttemptIds([]); setRetakeRevision(n => n + 1); await load(); }
      } catch { /* The manual refresh action remains available. */ }
    } finally { setBusy(null); }
  }
  const expired = !!preview && preview.expiresAt <= now;
  const selectedEmployees = options?.employees.filter(e => e.department_id === departmentId) ?? [];
  const canPreview = (kind === "AFTER_PASS" && attemptIds.length > 0) || kind === "ENTERPRISE" || (kind === "TRAININGS" ? trainingIds.length > 0 || hasFilters : kind === "EMPLOYEES" ? employeeIds.length > 0 || hasFilters : departmentId !== null);
  const recordCount = preview?.items.reduce((sum, item) => sum + item.count, 0) ?? 0;

  return <main className="min-h-screen bg-slate-50 px-4 py-8 text-slate-800 sm:px-8">
    <div className="mx-auto max-w-6xl space-y-6">
      <header className="flex flex-wrap items-start justify-between gap-4">
        <div><p className="mb-2 text-sm font-medium text-slate-500">企业维护 / 数据清理</p><h1 className="text-3xl font-semibold">数据维护</h1><p className="mt-2 text-sm text-slate-500">核对范围后再执行，所有操作仅作用于当前登录企业。</p></div>
        <div className="flex flex-wrap gap-2">
          {options && <LearningRecovery key={options.account.id} options={options} now={now}
            disabled={!!busy || loading || !!loadError} onRestored={change => { invalidate(); setRecovery(change); }} />}
          {options && <EffectiveDateBackfill key={`dates-${options.account.id}`} now={now}
            disabled={!!busy || loading || !!loadError} onSaved={() => { invalidate(); void load(); }} />}
          <Button disabled={!!busy} onClick={() => window.location.assign("/profile/maintenance/logs")}>查看后端日志</Button>
          <Button disabled={!!busy} onClick={() => window.location.assign("/profile/dashboard")}>返回概览</Button>
        </div>
      </header>
      {loadError && <div className={panel} role="alert"><p className="mb-3 text-red-600">{loadError}</p><Button onClick={() => void load()}>重新加载</Button></div>}
      {loading && !options && <div className={panel}><Spin /> 正在读取企业数据…</div>}
      {options && <>
        <section className={panel} aria-label="当前企业">
          <div className="flex flex-wrap items-center justify-between gap-3"><div><p className="text-sm text-slate-500">当前企业</p><h2 className="mt-1 text-xl font-semibold">{options.account.unit_name || options.account.name}</h2></div><div className="text-sm leading-6 text-slate-600"><p>保留管理员：{options.account.name} · {options.account.phone}</p><p>账号及现有密码保持不变</p></div></div>
        </section>
        <TrainingCorrections options={options} recovery={recovery} />
        <TrainingExamTransfer trainings={options.trainings} employees={options.employees} now={now} disabled={!!busy || loading || !!loadError}
          onTransferred={() => { invalidate(); void load(); }} />
        <EmployeeRestore disabled={!!busy} onRestored={() => { invalidate(); void load(); }} />
        <HrCallbackFailures employees={options.employees} disabled={!!busy || loading || !!loadError} />
        <div className="grid gap-6 lg:grid-cols-[1fr_1.25fr]">
          <section className={`${panel} space-y-5`}>
            <h2 className="text-lg font-semibold">1. 选择清理范围</h2>
            <div className="space-y-2">{(Object.keys(labels) as CleanupKind[]).map(value => <button key={value} type="button" disabled={!!busy} aria-pressed={kind === value} onClick={() => { setKind(value); setAttemptIds([]); setFilters({}); setIdText(""); setDepartmentId(null); invalidate(); }} className={`w-full rounded-xl border p-4 text-left transition ${kind === value ? "border-blue-500 bg-blue-50 text-blue-700" : "border-slate-200 hover:bg-slate-50"} disabled:opacity-50`}><span className="font-medium">{labels[value]}</span><span className="mt-1 block text-sm text-slate-500">{value === "AFTER_PASS" ? "按学员和考试场次核对，可选择考试中、待阅卷或已出分的重考答卷" : value === "TRAININGS" ? "删除所选培训及相关学习、考试、反馈记录" : value === "DEPARTMENT" ? "按部门选择当前学员，再指定清理模式" : value === "EMPLOYEES" ? "按姓名选择或输入学员 ID，支持部门归属校验" : "删除本企业培训、考试、人员、部门、试卷及题库等业务记录"}</span></button>)}</div>
            {kind === "TRAININGS" && <div><label className="mb-2 block text-sm" htmlFor="maintenance-training">培训（可多选）</label><Select id="maintenance-training" aria-label="选择培训" style={{ width: "100%" }} multiple filter disabled={!!busy} value={trainingIds} placeholder="搜索并选择培训" optionList={options.trainings.map(t => ({ label: `${t.name}（ID ${t.id}）`, value: t.id }))} onChange={value => { setTrainingIds(value as number[]); invalidate(); }} />{options.trainings.length === 0 && <p className="mt-2 text-sm text-slate-500">当前企业没有培训。</p>}</div>}
            {kind === "AFTER_PASS" && <RetakePicker key={retakeRevision} selected={attemptIds} disabled={!!busy} onChange={ids => { setAttemptIds(ids); invalidate(); }} />}
            {people && <div><label className="mb-2 block text-sm" htmlFor="maintenance-department">部门</label><Select id="maintenance-department" aria-label="选择部门" style={{ width: "100%" }} filter disabled={!!busy} showClear value={departmentId ?? undefined} placeholder={kind === "EMPLOYEES" ? "可选：校验学员所属部门" : "选择部门"} optionList={options.departments.map(d => ({ label: d.name, value: d.id }))} onChange={value => { setDepartmentId(value === undefined || value === null ? null : Number(value)); invalidate(); }} />{kind === "DEPARTMENT" && departmentId !== null && <p className="mt-2 text-sm text-slate-500">部门共 {selectedEmployees.length} 名学员（含停用人员），最终命中名单以组合筛选后的预览为准。</p>}</div>}
            {kind === "EMPLOYEES" && <div><label className="mb-2 block text-sm">学员（可多选）</label><Select aria-label="选择学员" style={{ width: "100%" }} multiple filter disabled={!!busy} value={employeeIds} placeholder="搜索姓名、手机号或 ID" optionList={options.employees.map(e => ({ label: `${e.name} · ${e.phone}（ID ${e.id}）`, value: e.id }))} onChange={value => { setEmployeeIds(value as number[]); invalidate(); }} /><p className="mt-2 text-sm text-slate-500">指定部门时，所有学员必须属于该部门，否则拒绝预览。</p></div>}
            {(kind === "TRAININGS" || kind === "EMPLOYEES") && <div><label htmlFor="maintenance-ids" className="mb-2 block text-sm">直接填写{kind === "TRAININGS" ? "培训" : "学员"} ID</label><div className="flex gap-2"><Input id="maintenance-ids" disabled={!!busy} value={idText} placeholder="例如：4, 5, 11" onChange={value => { setIdText(value); invalidate(); }} /><Button disabled={!!busy || !idText.trim()} onClick={applyIds}>应用编号</Button></div><p className="mt-2 text-xs text-slate-500">应用后替换上方选择；最多 100 个。不存在或不属于本企业的编号会被拒绝。</p></div>}
            {people && <div><label className="mb-2 block text-sm">清理模式</label><Select aria-label="清理模式" style={{ width: "100%" }} disabled={!!busy} value={employeeMode} optionList={[{label:"只清学习考试记录，保留人员及分配关系",value:"RECORDS_ONLY"},{label:"删除人员及其关联业务记录",value:"WITH_EMPLOYEES"}]} onChange={value => { setEmployeeMode(value as typeof employeeMode); invalidate(); }} /></div>}
            {kind !== "ENTERPRISE" && kind !== "AFTER_PASS" && <MaintenanceFilters kind={kind} value={filters} disabled={!!busy} onChange={value => {setFilters(value);invalidate();}} />}
            <Button disabled={!!busy} onClick={() => {setAttemptIds([]);setFilters({});setTrainingIds([]);setEmployeeIds([]);setDepartmentId(null);setIdText("");invalidate();}}>重置全部条件</Button>
            <div className="rounded-xl bg-amber-50 p-4 text-sm leading-6 text-amber-900">清理不可撤销。请先备份，并安排在暂停学习、考试和人员同步的维护时段执行。物理文件暂不删除。</div>
            <Button block theme="solid" disabled={!canPreview || !!busy || !!idText.trim()} loading={busy === "preview"} onClick={() => void makePreview()}>预览影响范围</Button>
          </section>
          <section className={`${panel} space-y-4`} aria-label="清理预览">
            <h2 className="text-lg font-semibold">2. 核对并确认</h2>
            {!preview && !result && <div className="flex min-h-72 flex-col items-center justify-center rounded-xl border border-dashed border-slate-200 px-6 text-center"><p className="font-medium">还没有清理预览</p><p className="mt-2 text-sm leading-6 text-slate-500">选择范围后，先查看具体名单和关联记录。<br />预览不会删除业务数据。</p></div>}
            {result && <div role="status" className="rounded-xl border border-green-200 bg-green-50 p-5"><h3 className="font-semibold text-green-800">清理已完成</h3><p className="mt-2 text-sm text-green-800">{labels[result.preview.kind]}，管理员账号和现有密码保留。</p><p className="mt-3 break-all text-xs text-slate-500">操作编号：{result.id}</p></div>}
            {preview && <>
              {preview.retakes?.map(row => <RetakeDetails key={row.id} row={row} />)}
              <FilterSummary value={preview.selection?.filters} />
              {preview.selection?.employeeMode && <p className="rounded-lg bg-blue-50 p-3 text-sm text-blue-800">{preview.selection.employeeMode === "RECORDS_ONLY" ? "仅清记录：人员、部门及名单分配保留，学习和考试记录将重置。" : "连人员一起删除：所选学员及关联业务记录将删除。"}</p>}
              <p className={`text-sm ${expired ? "text-red-600" : "text-slate-500"}`}>{expired ? "预览已过期，请重新预览。" : `预览有效至 ${new Date(preview.expiresAt).toLocaleTimeString()}，数据变化后需重新预览。`}</p>
              {(preview.trainings.length > 0 || preview.employees.length > 0) && <div className="max-h-48 overflow-auto rounded-xl border border-slate-200 p-3 text-sm"><ul className="space-y-2">{preview.trainings.map(t => <li key={`t${t.id}`}>培训：{t.name}（ID {t.id}）</li>)}{preview.employees.map(e => <li key={`e${e.id}`}>学员：{e.name} · {e.phone}（ID {e.id}）</li>)}</ul></div>}
              <div className="max-h-64 overflow-auto"><table className="w-full text-sm"><thead><tr className="border-b text-left text-slate-500"><th className="py-2 font-normal">涉及数据</th><th className="py-2 text-right font-normal">记录数</th></tr></thead><tbody>{preview.items.map(item => <tr key={item.label} className="border-b border-slate-100"><td className="py-2">{item.label}</td><td className="text-right tabular-nums">{item.count}</td></tr>)}</tbody></table>{!recordCount && <p className="py-4 text-slate-500">没有需要清理的记录。</p>}</div>
              <div className="rounded-xl bg-slate-50 p-3 text-sm"><p className="font-medium">以下内容保留</p><ul className="mt-2 list-inside list-disc space-y-1 text-slate-600">{preview.retained.map(text => <li key={text}>{text}</li>)}</ul></div>
              <Checkbox disabled={!!busy || expired} checked={acknowledged} onChange={e => setAcknowledged(e.target.checked === true)}>已核对名单、备份数据，并暂停相关业务操作</Checkbox>
              <label className="block text-sm" htmlFor="maintenance-confirm">输入“{preview.confirmation}”后执行</label><Input id="maintenance-confirm" aria-label="确认文字" disabled={!!busy || expired} value={confirmation} onChange={setConfirmation} placeholder={preview.confirmation} />
              <Button block theme="solid" type="danger" loading={busy === "execute"} disabled={!!busy || expired || !acknowledged || confirmation !== preview.confirmation || !recordCount} onClick={() => void execute()}>确认执行清理</Button>
            </>}
          </section>
        </div>
        <section className={panel}><div className="mb-4 flex items-center justify-between"><h2 className="text-lg font-semibold">最近操作</h2><Button disabled={!!busy} loading={loading} onClick={() => void load()}>刷新结果</Button></div><p className="mb-3 text-sm text-slate-500">请求超时后，可在这里核对是否完成。重复提交同一操作不会重复删除。</p>{history.length === 0 ? <p className="py-4 text-sm text-slate-500">暂无维护记录。</p> : <ul className="divide-y divide-slate-100">{history.map(op => <li key={op.id} className="flex flex-wrap items-center justify-between gap-2 py-3"><div><p className="text-sm font-medium">{labels[op.preview.kind]}{op.preview.selection?.employeeMode === "RECORDS_ONLY" ? " · 仅清记录" : op.preview.selection?.employeeMode === "WITH_EMPLOYEES" ? " · 连人员删除" : ""}</p><p className="mt-1 break-all text-xs text-slate-500">{op.id}</p><FilterSummary value={op.preview.selection?.filters} /></div><span className={`rounded-lg px-3 py-1 text-sm ${op.status === "SUCCEEDED" ? "bg-green-50 text-green-700" : "bg-slate-100 text-slate-600"}`}>{op.status === "SUCCEEDED" ? "已完成" : op.preview.expiresAt <= now ? "预览已过期" : "仅预览，未完成清理"}</span></li>)}</ul>}</section>
      </>}
    </div>
  </main>;
}
