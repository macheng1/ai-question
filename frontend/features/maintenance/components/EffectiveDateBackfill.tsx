"use client";

import { useRef, useState } from "react";
import { Button, DatePicker, Modal, RadioGroup, Select, Table, TextArea, Toast } from "@douyinfe/semi-ui";
import { getEmployees, type Employee } from "@/features/organization/api";
import { dateText } from "@/lib/dateTime";
import { maintenanceApi, type EffectiveDatePreview, type EffectiveDateRow } from "../api";
import { checkEffectiveDatePreview, effectiveDateLabels, entryLimit, parseEffectiveDateList } from "../effectiveDateInput";

type Props = { now: number; disabled: boolean; onSaved: () => void };
const message = (e: unknown) => e instanceof Error ? e.message : "请求失败，请稍后重试";

export function EffectiveDateBackfill({ now, disabled, onSaved }: Props) {
  const [open, setOpen] = useState(false);
  const [manual, setManual] = useState(false);
  const [text, setText] = useState("");
  const [people, setPeople] = useState<Employee[]>([]);
  const [ids, setIds] = useState<number[]>([]);
  const [date, setDate] = useState<Date>();
  const [preview, setPreview] = useState<EffectiveDatePreview>();
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const running = useRef(false);
  const fileInput = useRef<HTMLInputElement>(null);
  const locked = busy || disabled;
  const expired = !!preview?.id && preview.expiresAt <= now;
  const canPreview = !locked && (manual ? !!date && ids.length > 0 : !!text.trim());

  async function run(work: () => Promise<void>) {
    if (running.current || disabled) return;
    running.current = true;
    setBusy(true);
    setError("");
    try { await work(); }
    catch (e) { setPreview(undefined); setError(message(e)); }
    finally { running.current = false; setBusy(false); }
  }

  function close() {
    setOpen(false);
    setPreview(undefined);
    setManual(false);
    setText("");
    setPeople([]);
    setIds([]);
    setDate(undefined);
    setError("");
  }

  async function read(file: File) {
    setText("");
    if (file.size > 128 * 1024) throw new Error(`文件超过 128 KB，请按每次最多 ${entryLimit} 人分批导入。`);
    try { setText(new TextDecoder("utf-8", { fatal: true }).decode(await file.arrayBuffer())); }
    catch { throw new Error("文件读取失败，请保存为 UTF-8 编码的 CSV 文件再导入。"); }
  }

  async function changeMode(select: boolean) {
    setManual(select);
    setIds([]);
    setDate(undefined);
    setPeople([]);
    if (select) setPeople(await getEmployees({ includeEffectiveDate: true }));
  }

  async function inspect() {
    if (!canPreview) return;
    const entries = manual
      ? people.filter(p => ids.includes(p.id) && !p.effectiveDate).map(p => ({
          name: p.name, phone: p.phone, effectiveDate: dateText(date!),
        }))
      : parseEffectiveDateList(text);
    if (manual && entries.length !== ids.length) throw new Error("学员信息已变化，请重新选择。");
    const data = await maintenanceApi.previewEffectiveDates(entries);
    checkEffectiveDatePreview(entries, data);
    if (manual && data.rows.some(row => row.status === "READY" && !ids.includes(row.employeeId!)))
      throw new Error("学员身份已变化，请刷新名单后重新选择。");
    setPreview(data);
  }

  async function save() {
    if (!preview?.id || !preview.ready || preview.expiresAt <= Date.now()) return;
    const result = await maintenanceApi.executeEffectiveDates(preview.id);
    Toast.success(`已补录 ${result.updated} 人的预计入职时间，跳过 ${result.skipped} 人`);
    close();
    onSaved();
  }

  return <>
    <Button disabled={locked} onClick={() => setOpen(true)}>补录预计入职时间</Button>
    {open && <Modal visible centered title={preview ? "核对预计入职时间" : "补录预计入职时间"}
      width={preview ? "min(920px, 95vw)" : "min(630px, 95vw)"}
      bodyStyle={{ maxHeight: "68vh", overflowY: "auto" }} maskClosable={false}
      closable={!busy} closeOnEsc={!busy} onCancel={() => { if (!running.current) close(); }}
      footer={<div className="flex flex-wrap justify-end gap-2">
        <Button disabled={busy} onClick={close}>取消</Button>
        {preview ? <>
          <Button disabled={busy} onClick={() => setPreview(undefined)}>返回修改</Button>
          <Button theme="solid" loading={busy} disabled={locked || expired || !preview.ready || !preview.id}
            onClick={() => void run(save)}>确认补录 {preview.ready} 人</Button>
        </> : <Button theme="solid" disabled={!canPreview} onClick={() => void run(inspect)}>预览补录结果</Button>}
      </div>}>
      <div className="space-y-4 text-sm">
        {preview ? <>
          <p>共 {preview.rows.length} 行，<strong className="text-green-700">将补录 {preview.ready} 人</strong>，跳过 {preview.skipped} 行。已有日期不会被覆盖。</p>
          <Table<EffectiveDateRow & { line: number }> size="small" rowKey="line"
            dataSource={preview.rows.map((row, i) => ({ ...row, line: i + 1 }))}
            pagination={false} scroll={{ x: 810, y: 340 }} columns={[
              { title: "学员", width: 130, render: (_, row) => <>{row.name}
                {row.employeeId && <p className="text-xs text-slate-500">ID {row.employeeId}</p>}</> },
              { title: "手机尾号", dataIndex: "phoneTail", width: 90 },
              { title: "部门", width: 146, render: (_, row) => row.departmentName || "—" },
              { title: "已有日期", width: 128, render: (_, row) => row.currentDate || "—" },
              { title: "拟补录日期", dataIndex: "effectiveDate", width: 128 },
              { title: "处理方式", fixed: "right", width: 156, render: (_, row) =>
                <span className={row.status === "READY" ? "text-green-700" : "text-amber-800"}>
                  {effectiveDateLabels[row.status]}</span> },
            ]} />
          {expired && <p role="alert" className="text-red-600">预览已过期，请返回重新预览。</p>}
        </> : <>
          <RadioGroup type="button" aria-label="补录方式" disabled={locked} value={manual ? "manual" : "list"}
            options={[{ label: "导入名单", value: "list" }, { label: "手动选择", value: "manual" }]}
            onChange={e => void run(() => changeMode(e.target.value === "manual"))} />
          <p className="text-slate-600">每次最多 {entryLimit} 人。请按 HR 确认的日期填写，已有预计入职时间的学员会自动跳过。</p>
          {manual ? <>
            <div>
              <p className="mb-2 font-medium">学员（已选 {ids.length} 人）</p>
              <Select multiple filter showClear maxTagCount={3} style={{ width: "100%" }} disabled={locked}
                aria-label="待补录学员" placeholder="搜索姓名、手机号、ID 或部门" value={ids}
                optionList={people.map(p => ({
                  label: `${p.name} · ${p.phone} · ID ${p.id} · ${p.departmentName}${p.effectiveDate ? ` · 已有 ${p.effectiveDate}` : ""}`,
                  value: p.id, disabled: !!p.effectiveDate,
                }))}
                onChange={value => {
                  const next = Array.isArray(value) ? value.map(Number) : [];
                  if (next.length > entryLimit) { Toast.warning(`每次最多选择 ${entryLimit} 人`); return; }
                  setIds(next); setError("");
                }} />
            </div>
            <div>
              <p className="mb-2 font-medium">所选学员的预计入职时间</p>
              <DatePicker aria-label="补录日期" type="date" format="yyyy-MM-dd" placeholder="请选择日期"
                value={date} disabled={locked} onChange={value => {
                  setDate(value instanceof Date ? value : undefined); setError("");
                }} />
            </div>
          </> : <>
            <div className="flex flex-wrap items-center justify-between gap-2">
              <label htmlFor="effective-date-list" className="font-medium">姓名、手机号、预计入职时间</label>
              <input hidden type="file" ref={fileInput} accept=".csv,text/csv" onChange={e => {
                const file = e.target.files?.[0];
                e.target.value = "";
                if (file) void run(() => read(file));
              }} />
              <Button disabled={locked} onClick={() => fileInput.current?.click()}>导入 CSV</Button>
            </div>
            <TextArea id="effective-date-list" aria-label="补录名单" rows={7} disabled={locked} value={text}
              onChange={value => { setText(value); setError(""); }}
              placeholder="从 Excel 复制这三列并粘贴到这里，或导入 UTF-8 编码的 CSV 文件。" />
            <p className="text-xs leading-5 text-slate-500">每行一名学员，列之间用逗号或制表符分隔。可含表头，日期格式为 yyyy-MM-dd。</p>
          </>}
        </>}
        {busy && <p role="status" className="text-slate-500">正在处理，请稍候…</p>}
        {error && <p role="alert" className="text-red-600">{error}</p>}
      </div>
    </Modal>}
  </>;
}
