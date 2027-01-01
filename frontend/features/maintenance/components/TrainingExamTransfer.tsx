"use client";

import { useEffect, useRef, useState } from "react";
import { Button, Input, Modal, Select, Toast } from "@douyinfe/semi-ui";
import { maintenanceApi, type ExamTransferPreview, type ExamTransferResult, type Options } from "../api";

const errorText = (error: unknown) => error instanceof Error ? error.message : "操作失败，请稍后重试";
const displayTime = (value: string | null) => value?.replace("T", " ") ?? "未设置";
const beijingTime = (value: number) => new Date(value).toLocaleString("zh-CN", { timeZone: "Asia/Shanghai" });

export function TrainingExamTransfer({ trainings, employees, now, disabled, onTransferred }: {
  trainings: Options["trainings"];
  employees: Options["employees"];
  now: number;
  disabled: boolean;
  onTransferred: () => void;
}) {
  const [source, setSource] = useState<number>();
  const [target, setTarget] = useState<number>();
  const [preview, setPreview] = useState<ExamTransferPreview>();
  const [confirmation, setConfirmation] = useState("");
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState<"preview" | "execute" | "settle">();
  const [error, setError] = useState("");
  const [history, setHistory] = useState<ExamTransferResult[]>([]);
  const [historyError, setHistoryError] = useState("");
  const running = useRef(false);

  async function loadHistory() {
    setHistoryError("");
    try { setHistory(await maintenanceApi.examTransferHistory()); }
    catch (failure) { setHistoryError(errorText(failure)); }
  }
  useEffect(() => { void loadHistory(); }, []);

  function resetPreview() {
    setPreview(undefined);
    setConfirmation("");
    setError("");
  }

  async function makePreview() {
    if (!source || !target || source === target || disabled || running.current) return;
    running.current = true;
    resetPreview();
    setBusy("preview");
    try { setPreview(await maintenanceApi.previewExamTransfer(source, target)); }
    catch (failure) { setError(errorText(failure)); }
    finally { running.current = false; setBusy(undefined); }
  }

  async function execute() {
    if (disabled || running.current || !preview?.id || confirmation !== preview.confirmation || preview.expiresAt <= Date.now()) return;
    running.current = true;
    setBusy("execute");
    setError("");
    try {
      const result = await maintenanceApi.executeExamTransfer(preview.id, confirmation);
      setHistory(previous => [result, ...previous.filter(row => row.id !== result.id)].slice(0, 20));
      setConfirming(false);
      resetPreview();
      setSource(undefined);
      setTarget(undefined);
      Toast.success("考试已迁移");
      onTransferred();
    } catch (failure) {
      setConfirming(false);
      setError(errorText(failure));
      void loadHistory();
    } finally { running.current = false; setBusy(undefined); }
  }

  function confirmSettlement() {
    const details = preview?.impact;
    if (!details?.expiredAttempts || disabled || running.current) return;
    Modal.confirm({
      title: "结算源考试的超时答卷",
      content: "系统会重新检查答卷，只结算已超时且尚未交卷的记录，按已保存的答案判分或进入待阅卷。正常在考的答卷继续保留。结算可能按现有规则生成 HR 回传任务。",
      okText: "确认结算",
      cancelText: "取消",
      onOk: async () => {
        if (disabled || running.current) return;
        running.current = true;
        setBusy("settle");
        setConfirmation("");
        setError("");
        try {
          const count = await maintenanceApi.settleExpiredTransferAttempts(details.sourceId, details.examId);
          Toast.success(`已结算 ${count} 份超时答卷`);
          setPreview(undefined);
          setPreview(await maintenanceApi.previewExamTransfer(details.sourceId, details.targetId));
        } catch (failure) { setError(errorText(failure)); }
        finally { running.current = false; setBusy(undefined); }
      },
    });
  }

  const impact = preview?.impact;
  const expired = !!preview?.id && preview.expiresAt <= now;
  const canConfirm = !!preview?.id && !expired && confirmation === preview.confirmation;
  const locked = disabled || !!busy || confirming;
  const option = (training: Options["trainings"][number]) => ({ label: training.name + "（ID " + training.id + "）", value: training.id });
  const employeeNames = new Map(employees.map(employee => [employee.id, employee.name]));

  return <section className="space-y-4 rounded-2xl border border-slate-200 bg-white p-5 sm:p-6" aria-label="迁移培训考试">
    <h2 className="text-lg font-semibold">迁移培训考试</h2>
    <p className="text-sm text-slate-600">将原考试和历史答卷一起迁到未关联考试的培训。迁移后，源培训将关闭考试入口。</p>
    <div className="grid gap-3 sm:grid-cols-2">
      <label className="space-y-1 text-sm"><span>源培训</span><Select aria-label="源培训" style={{ width: "100%" }} filter showClear
        disabled={locked} value={source} placeholder="选择已有考试的培训"
        optionList={trainings.filter(training => training.assessment_id != null).map(option)}
        onChange={value => { setSource(typeof value === "number" ? value : undefined); resetPreview(); }} /></label>
      <label className="space-y-1 text-sm"><span>目标培训</span><Select aria-label="目标培训" style={{ width: "100%" }} filter showClear
        disabled={locked} value={target} placeholder="选择尚未关联考试的培训"
        optionList={trainings.filter(training => training.assessment_id == null).map(option)}
        onChange={value => { setTarget(typeof value === "number" ? value : undefined); resetPreview(); }} /></label>
    </div>
    <Button theme="solid" loading={busy === "preview"} disabled={locked || !source || !target} onClick={() => void makePreview()}>预览迁移影响</Button>
    {error && <p role="alert" className="text-sm text-red-700">{error}</p>}
    {preview && impact && <div className="space-y-3 rounded-xl border border-slate-200 p-4 text-sm">
      <h3 className="font-semibold">迁移预览</h3>
      <p>{impact.sourceName}（ID {impact.sourceId}）→ {impact.targetName}（ID {impact.targetId}）</p>
      <p>考试 {impact.examName}（ID {impact.examId}）</p>
      <p>开放时间（北京时间） {displayTime(impact.startAt)} 至 {displayTime(impact.endAt)}</p>
      <ul className="list-inside list-disc space-y-1">
        <li>保留 {impact.attempts} 份答卷，其中未交卷 {impact.activeAttempts} 份（超时 {impact.expiredAttempts ?? 0} 份）、待阅 {impact.pendingReview} 份。</li>
        <li>历史学员 {impact.historicalEmployees} 人，补入 {impact.addedEmployees} 人，目标现有名单 {impact.existingTargetEmployees} 人全部保留。</li>
        {impact.unlinkedAttempts > 0 && <li>{impact.unlinkedAttempts} 份答卷暂无现有学员可关联，仍保留在考试管理记录中。</li>}
        <li>源培训 {impact.sourceSessions} 条考试关联学习会话留在源培训，目标培训 {impact.targetSessions} 条已有会话保留进度。</li>
        <li>涉及 HR 回传任务 {impact.queuedCallbacks} 条排队或发送中、{impact.sentCallbacks} 条已发送、{impact.failedCallbacks} 条失败。</li>
      </ul>
      {[
        { label: "将补入的历史学员", ids: impact.addedEmployeeIds, count: impact.addedEmployees },
        { label: "目标培训现有学员", ids: impact.targetEmployeeIds, count: impact.existingTargetEmployees },
      ].filter(group => group.count > 0).map(group => <details key={group.label} className="rounded-lg bg-slate-50 p-2">
        <summary className="cursor-pointer">{group.label}（{group.count} 人）</summary>
        <ul className="mt-2 max-h-40 space-y-1 overflow-auto pl-4">
          {group.ids.map(id => <li key={id}>{employeeNames.get(id) || "学员"}（ID {id}）</li>)}
        </ul>
        {group.ids.length < group.count && <p className="mt-2 text-slate-500">显示前 {group.ids.length} 人。</p>}
      </details>)}
      <p>源培训的资料和学时仍归原培训。按当前考试关联统计的成绩将归目标培训。迁移不会自动补推 HR。</p>
      {impact.blockers.length > 0 && <ul role="alert" className="list-inside list-disc space-y-1 text-red-700">
        {impact.blockers.map(reason => <li key={reason}>{reason}</li>)}
      </ul>}
      {!!impact.blockingAttempts?.length && <details open className="rounded-lg bg-slate-50 p-2">
        <summary className="cursor-pointer">阻塞迁移的答卷（{impact.activeAttempts} 份）</summary>
        <ul className="my-2 max-h-40 space-y-1 overflow-auto pl-4">
          {impact.blockingAttempts.map(row => <li key={row.attemptId}>
            答卷 #{row.attemptId} · {row.name || (row.employeeId ? employeeNames.get(row.employeeId) : null) || "未关联学员"} · {row.expired ? "超时未交卷" : "在考"}
            {row.startedAt > 0 && ` · 开始于 ${beijingTime(row.startedAt)}`}
          </li>)}
        </ul>
        {impact.blockingAttempts.length < impact.activeAttempts && <p>显示前 {impact.blockingAttempts.length} 份。</p>}
        {!!impact.expiredAttempts && <Button size="small" disabled={locked} loading={busy === "settle"} onClick={confirmSettlement}>结算超时答卷</Button>}
      </details>}
      {!!impact.blockingCallbacks?.length && <details open className="rounded-lg bg-slate-50 p-2">
        <summary className="cursor-pointer">阻塞迁移的 HR 回传任务（{impact.queuedCallbacks} 条）</summary>
        <ul className="my-2 max-h-40 space-y-1 overflow-auto pl-4">
          {impact.blockingCallbacks.map(row => <li key={row.taskId}>
            任务 #{row.taskId} · {employeeNames.get(row.employeeId) || "学员"}（ID {row.employeeId}） · {row.status === "PROCESSING" ? "发送中" : "排队中"}
          </li>)}
        </ul>
        {impact.blockingCallbacks.length < impact.queuedCallbacks && <p>显示前 {impact.blockingCallbacks.length} 条。</p>}
        <a href="#hr-callbacks" className="text-blue-700 underline">查看 HR 回传维护</a>
      </details>}
      {preview.id && <>
        {expired && <p role="alert" className="text-red-700">预览已过期，请重新预览。</p>}
        <label className="block" htmlFor="exam-transfer-confirmation">核对后输入“{preview.confirmation}”</label>
        <Input id="exam-transfer-confirmation" value={confirmation} disabled={locked || expired} onChange={setConfirmation} />
        <Button theme="solid" type="danger" disabled={locked || !canConfirm} onClick={() => setConfirming(true)}>继续确认</Button>
      </>}
    </div>}
    {impact && <Modal title="再次确认迁移考试" visible={confirming} okText="确认迁移" cancelText="取消"
      confirmLoading={busy === "execute"} okButtonProps={{ disabled: !canConfirm || disabled }}
      onOk={() => void execute()} onCancel={() => { if (!running.current) setConfirming(false); }}>
      <p>将关闭“{impact.sourceName}”的考试入口，并将“{impact.examName}”及 {impact.attempts} 份历史答卷挂到“{impact.targetName}”。</p>
    </Modal>}
    <div className="space-y-2 border-t border-slate-100 pt-3 text-sm">
      <div className="flex items-center justify-between gap-2">
        <h3 className="font-medium">考试迁移记录</h3>
        <Button size="small" disabled={!!busy} onClick={() => void loadHistory()}>刷新</Button>
      </div>
      {historyError ? <p role="alert" className="text-red-700">{historyError}</p> :
        history.length === 0 ? <p className="text-slate-500">暂无迁移记录。</p> : <ul className="max-h-48 space-y-2 overflow-auto">
          {history.map(row => <li key={row.id}>
            <p>{row.impact.sourceName} → {row.impact.targetName} · {row.impact.examName}（ID {row.impact.examId}）</p>
            <p className="text-xs text-slate-500">{beijingTime(row.appliedAt)} · {row.id}</p>
          </li>)}
        </ul>}
    </div>
  </section>;
}
