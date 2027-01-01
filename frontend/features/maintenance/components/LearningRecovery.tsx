"use client";

import { memo, useRef, useState } from "react";
import { Button, Checkbox, Input, Modal, Select, Table, Tag } from "@douyinfe/semi-ui";
import { formatBeijingTime } from "@/lib/dateTime";
import { formatDuration } from "@/lib/duration";
import {
  maintenanceApi, type Options, type RecoveryDuration, type RecoveryPreview,
  type RecoveryChange, type RecoveryRequest, type RecoveryResult, type RecoveryRow, type RecoveryTotals,
} from "../api";

type Props = { options: Options; now: number; disabled: boolean; onRestored: (change: RecoveryChange) => void };

const status = {
  READY: { label: "将恢复", color: "green" },
  SKIP: { label: "跳过", color: "grey" },
  REVIEW: { label: "待核实", color: "orange" },
} as const;
const time = (ms: number | null) => ms == null ? "—" : formatBeijingTime(new Date(ms).toJSON());
const message = (error: unknown) => error instanceof Error ? error.message : "请求失败，请稍后重试";

function checkPreview(data: RecoveryPreview, requested?: RecoveryDuration) {
  const { rows, totals, duration } = data;
  const ready = rows.filter(r => r.status === "READY");
  const historical = ready.filter(r => r.historicalSeconds != null);
  const estimated = ready.filter(r => (r.estimatedSeconds ?? 0) > 0);
  const sameSeconds = (a: number, b: number) => Math.abs(a - b) < 0.000001;
  if (!data.fingerprint || !Number.isFinite(data.expiresAt) || !totals ||
    !Number.isSafeInteger(data.oldVideoId) || data.oldVideoId <= 0 ||
    duration?.oldVideoId !== requested?.oldVideoId || duration?.seconds !== requested?.seconds ||
    duration?.source !== requested?.source || (duration && duration.oldVideoId !== data.oldVideoId) ||
    data.recoverable !== ready.length || data.review !== rows.filter(r => r.status === "REVIEW").length ||
    data.skipped !== rows.filter(r => r.status === "SKIP").length ||
    data.recoverable + data.skipped + data.review !== rows.length ||
    new Set(rows.map(r => r.employeeId)).size !== rows.length ||
    rows.some(r => r.estimatedSeconds != null && (r.estimatedSeconds < 0 || !Number.isFinite(r.estimatedSeconds) ||
      !duration || r.status !== "READY" || r.historicalSeconds != null)) ||
    totals.historicalCount !== historical.length || totals.estimatedCount !== estimated.length ||
    totals.statusOnlyCount !== ready.length - historical.length - estimated.length ||
    !sameSeconds(totals.historicalSeconds, historical.reduce((sum, r) => sum + (r.historicalSeconds ?? 0), 0)) ||
    !sameSeconds(totals.estimatedSeconds, estimated.reduce((sum, r) => sum + (r.estimatedSeconds ?? 0), 0))) {
    throw new Error("预览与学员明细不一致，请重新预览。");
  }
}

function Hours({ totals }: { totals: RecoveryTotals }) {
  return <div className="flex flex-wrap gap-x-5 gap-y-1 rounded-lg bg-slate-50 px-3 py-2" role="status">
    <span>有历史依据 {totals.historicalCount} 人 · {formatDuration(totals.historicalSeconds)}</span>
    <span className="text-amber-800">按片长折算 {totals.estimatedCount} 人 · {formatDuration(totals.estimatedSeconds)}</span>
    <span>仅恢复状态 {totals.statusOnlyCount} 人</span>
    <strong>合计补回 {formatDuration(totals.historicalSeconds + totals.estimatedSeconds)}</strong>
  </div>;
}

const RecoveryRows = memo(function RecoveryRows({ preview }: { preview: RecoveryPreview }) {
  return <div className="space-y-3">
    <div className="flex flex-wrap gap-3">
      <span className="font-medium text-green-700">将恢复 {preview.recoverable} 人</span>
      <span className="text-amber-700">待核实 {preview.review} 人</span>
      <span className="text-slate-500">跳过 {preview.skipped} 人</span>
    </div>
    <Hours totals={preview.totals} />
    <p>旧视频 ID {preview.oldVideoId} · 当前视频 ID {preview.currentVideoId} · 删除于 {time(preview.deletedAt)}（北京时间）</p>
    <p className="break-words text-slate-600">核查依据　{preview.source}</p>
    <Table<RecoveryRow> rowKey="employeeId" dataSource={preview.rows} size="small"
      pagination={preview.rows.length > 20 ? { pageSize: 20 } : false}
      empty="暂无学员记录" scroll={{ x: 1220, y: 320 }} columns={[
        { title: "学员", fixed: "left", width: 128, render: (_, row) => <><p>{row.name || "—"}</p><p className="text-xs text-slate-500">ID {row.employeeId}</p></> },
        { title: "原学习完成时间", width: 148, render: (_, row) => time(row.confirmedAt) },
        { title: "交卷时间", width: 148, render: (_, row) => time(row.submittedAt) },
        { title: "当前视频学时", width: 134, render: (_, row) => formatDuration(row.currentSeconds) },
        { title: "历史学时", width: 134, render: (_, row) => row.historicalSeconds == null ? "未知" : formatDuration(row.historicalSeconds) },
        { title: "本次折算", width: 120, render: (_, row) => formatDuration(row.estimatedSeconds) },
        { title: "说明", dataIndex: "detail", width: 308 },
        { title: "处理方式", fixed: "right", width: 100, render: (_, row) =>
          <Tag color={status[row.status].color}>{status[row.status].label}</Tag> },
      ]} />
  </div>;
});

export function LearningRecovery({ options, now, disabled, onRestored }: Props) {
  const [open, setOpen] = useState(false);
  const [trainingId, setTrainingId] = useState<number>();
  const [reason, setReason] = useState("");
  const [base, setBase] = useState<RecoveryPreview>();
  const [byDuration, setByDuration] = useState(false);
  const [seconds, setSeconds] = useState("");
  const [source, setSource] = useState("");
  const [preview, setPreview] = useState<RecoveryPreview>();
  const [confirm, setConfirm] = useState(false);
  const [result, setResult] = useState<RecoveryResult>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const running = useRef(false);
  const expired = !!preview && preview.expiresAt <= now;
  const training = options.trainings.find(t => t.id === trainingId);
  const validSeconds = /^\d+(\.\d{1,3})?$/.test(seconds.trim()) && Number(seconds) > 0 && Number(seconds) <= 86400;
  const hasAudit = base?.suggestedDurationSeconds != null;
  const canPreview = !!training && !!reason.trim() && !busy && !disabled &&
    (!byDuration || (!!base && validSeconds && !!source.trim() && source.trim().length <= 200));
  const canRestore = canPreview && !!preview?.recoverable && !expired;
  const input: RecoveryRequest = { reason: reason.trim() };
  if (base && byDuration) input.duration = { oldVideoId: base.oldVideoId, seconds: Number(seconds), source: source.trim() };

  function invalidate() {
    setPreview(undefined);
    setConfirm(false);
    setError("");
    setResult(undefined);
  }
  function resetScope() {
    invalidate();
    setBase(undefined);
    setByDuration(false);
    setSeconds("");
    setSource("");
  }
  function close() {
    if (running.current) return;
    resetScope();
    setTrainingId(undefined);
    setReason("");
    setOpen(false);
  }
  async function inspect() {
    if (!training || !canPreview || running.current) return;
    running.current = true;
    setBusy(true);
    invalidate();
    try {
      const data = await maintenanceApi.estimateRecovery(training.id, input);
      checkPreview(data, input.duration);
      if (!byDuration) {
        setBase(data);
        setSeconds(data.suggestedDurationSeconds == null ? "" : String(data.suggestedDurationSeconds));
        setSource("");
      }
      setPreview(data);
    } catch (e) { setError(message(e)); }
    finally { running.current = false; setBusy(false); }
  }
  async function execute() {
    if (!training || !preview || !confirm || !canRestore || running.current || preview.expiresAt <= Date.now()) return;
    running.current = true;
    setBusy(true);
    let operationId: string | undefined;
    try {
      const locked = await maintenanceApi.previewRecovery(training.id, input, preview.fingerprint);
      checkPreview(locked, input.duration);
      if (!locked.id || locked.fingerprint !== preview.fingerprint || locked.expiresAt <= Date.now() ||
          preview.expiresAt <= Date.now() || locked.oldVideoId !== preview.oldVideoId || locked.currentVideoId !== preview.currentVideoId) {
        throw new Error("预览已过期或培训记录已变化，请重新预览。");
      }
      operationId = locked.id;
      const response = await maintenanceApi.executeRecovery(training.id, operationId);
      setResult(response);
      onRestored({ trainingId: training.id, previousVersion: response.previousVersion });
    } catch (e) {
      setError(operationId ? `${message(e)}。请重新预览，核对是否已恢复。操作编号 ${operationId}` : message(e));
    } finally {
      setConfirm(false);
      setPreview(undefined);
      running.current = false;
      setBusy(false);
    }
  }

  return <>
    <Button disabled={disabled} onClick={() => setOpen(true)}>恢复历史学习记录</Button>
    {open && <Modal visible title={result ? "历史学习记录恢复结果" : confirm ? "确认恢复历史学习记录" : "恢复历史学习记录"}
      width={base && !confirm && !result ? "min(1280px, 95vw)" : "min(560px, 95vw)"}
      bodyStyle={{ maxHeight: "68vh", overflowY: "auto" }} maskClosable={false}
      closable={!busy} closeOnEsc={!busy} onCancel={close}
      footer={<div className="flex flex-wrap justify-end gap-2">
        {confirm && <Button disabled={busy} onClick={() => setConfirm(false)}>返回预览</Button>}
        {!confirm && <Button disabled={busy} onClick={close}>{result ? "关闭" : "取消"}</Button>}
        {!result && !confirm && <Button theme={preview ? "light" : "solid"} loading={busy} disabled={!canPreview}
          onClick={() => void inspect()}>{preview ? "重新预览" : byDuration ? "预览补录结果" : "预览恢复范围"}</Button>}
        {preview && !confirm && <Button theme="solid" disabled={!canRestore} onClick={() => setConfirm(true)}>恢复 {preview.recoverable} 人</Button>}
        {confirm && <Button theme="solid" loading={busy} disabled={!canRestore} onClick={() => void execute()}>确认恢复</Button>}
      </div>}>
      <div className="space-y-4 text-sm leading-6 text-slate-700">
        {result ? <div role="status" className="space-y-2">
          <p>{training?.name}</p>
          <p className="font-semibold text-green-700">已处理 {result.restored} 人，其中 {result.withHours} 人补回了学时。</p>
          {result.totals && <Hours totals={result.totals} />}
          <p>保留当前视频的学习记录和考试成绩。</p>
        </div> : confirm && preview ? <>
          <p className="font-semibold">{preview.trainingName}（ID {trainingId}）</p>
          <p className="break-words">恢复原因　{reason.trim()}</p>
          <p>仅处理标记为“将恢复”的 {preview.recoverable} 名学员。待核实和跳过的记录不变。</p>
          <Hours totals={preview.totals} />
          {preview.duration && <p className="break-words">
            原视频 ID {preview.duration.oldVideoId} · {preview.duration.seconds} 秒<br />
            片长来源　{preview.duration.source}<br />
            折算学时将单独标记，不作为实际观看记录。
          </p>}
          <p className="rounded-lg bg-amber-50 p-3 text-amber-900">
            恢复后，这些学员免修当前视频（ID {preview.currentVideoId}）。保留实际观看进度和考试记录。
            {!preview.duration && preview.totals.statusOnlyCount > 0 &&
              `其中 ${preview.totals.statusOnlyCount} 人缺少历史学时，本次仅恢复完成状态。`}
          </p>
        </> : <>
          <p>适用于更换过视频的单视频培训。先只读预览，再选择是否按原视频时长补录。</p>
          <div className={base ? "grid gap-3 md:grid-cols-2" : "space-y-3"}>
            <div>
              <label htmlFor="recovery-training">培训</label>
              <Select id="recovery-training" aria-label="待恢复培训" style={{ width: "100%" }} filter disabled={busy}
                value={trainingId} placeholder="选择一场培训"
                optionList={options.trainings.map(t => ({ label: `${t.name}（ID ${t.id}）`, value: t.id }))}
                onChange={value => { setTrainingId(Number(value)); setReason(""); resetScope(); }} />
              {!options.trainings.length && <p>当前企业没有培训。</p>}
            </div>
            <div>
              <label htmlFor="recovery-reason">恢复原因</label>
              <Input id="recovery-reason" aria-label="恢复原因" value={reason} maxLength={300} disabled={busy}
                placeholder="填写本次恢复原因" onChange={value => { setReason(value); resetScope(); }} />
            </div>
          </div>
          {base && <div className="space-y-2 rounded-lg border border-slate-200 p-3">
            <div className="flex flex-wrap items-center gap-x-4 gap-y-1">
              <Checkbox checked={byDuration} disabled={busy || !base.durationCandidateCount}
                onChange={event => { setByDuration(!!event.target.checked); invalidate(); }}>
                按原视频时长补录
              </Checkbox>
              <span className="text-slate-600">原视频 ID {base.oldVideoId} · 可核对 {base.durationCandidateCount} 人</span>
            </div>
            {byDuration ? <>
              <p>只补缺失学时，优先使用历史记录。折算学时为原片时长减去当前视频已计学时，已足额的不再补录。</p>
              <div className="grid gap-3 md:grid-cols-2">
                <div>
                  <label htmlFor="recovery-seconds">原视频时长（秒）{hasAudit && " · 来自历史补录记录"}</label>
                  <Input id="recovery-seconds" aria-label="原视频时长（秒）" value={seconds}
                    disabled={busy || hasAudit} placeholder="大于 0，最多 86400 秒，支持 3 位小数"
                    onChange={value => { setSeconds(value); invalidate(); }} />
                  {seconds && !validSeconds && <p role="alert" className="text-red-700">请填写大于 0 且不超过 86400 的秒数，最多 3 位小数。</p>}
                </div>
                <div>
                  <label htmlFor="recovery-source">片长来源</label>
                  <Input id="recovery-source" aria-label="片长来源" value={source} maxLength={200} disabled={busy}
                    placeholder={hasAudit ? "请确认历史补录记录的来源" : "填写原文件名、备份日期或核实依据"}
                    onChange={value => { setSource(value); invalidate(); }} />
                </div>
              </div>
              {!hasAudit && <p className="text-amber-800">请核对原视频文件或备份。请勿用新视频时长或其他学员的学时代替。</p>}
            </> : <p className="text-slate-600">默认只补有依据的历史学时。勾选后还可为原先仅恢复状态的学员补录学时。</p>}
          </div>}
          {busy && <p role="status">正在核对历史日志和学习记录…</p>}
          {preview && <>
            <RecoveryRows preview={preview} />
            {preview.recoverable > 0
              ? <p>保留当前视频的实际观看进度，不新增观看记录，不修改考试成绩。</p>
              : <p>当前方式下没有可直接恢复的记录。</p>}
          </>}
        </>}
        {preview && !busy && (expired
          ? <p role="alert" className="text-red-700">预览已过期，请重新预览。</p>
          : <p className="text-xs text-slate-500">预览有效至 {time(preview.expiresAt)}（北京时间）</p>)}
        {error && <p role="alert" className="break-words text-red-700">{error}</p>}
      </div>
    </Modal>}
  </>;
}
