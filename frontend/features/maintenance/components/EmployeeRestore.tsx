"use client";

import { useState } from "react";
import { Button, Modal, Select, Toast } from "@douyinfe/semi-ui";
import { maintenanceApi, type RestoreBatch } from "../api";

export function EmployeeRestore({ disabled, onRestored }: { disabled: boolean; onRestored: () => void }) {
  const [page, setPage] = useState(0);
  const [batches, setBatches] = useState<RestoreBatch[]>([]);
  const [more, setMore] = useState(false);
  const [id, setId] = useState("");
  const [selected, setSelected] = useState<number[]>([]);
  const [busy, setBusy] = useState(false);
  const [confirm, setConfirm] = useState(false);
  const batch = batches.find(row => row.id === id);

  async function browse(next: number) {
    setBusy(true);
    try {
      const result = await maintenanceApi.employeeArchives(next);
      setBatches(result.batches);
      setMore(result.hasMore);
      setPage(next);
      setId(result.batches[0]?.id ?? "");
      setSelected([]);
    } catch (e) { Toast.error(e instanceof Error ? e.message : "读取删除记录失败"); }
    finally { setBusy(false); }
  }

  async function restore() {
    if (!batch || !selected.length || busy || disabled) return;
    setBusy(true);
    try {
      await maintenanceApi.restoreEmployees(batch.id, selected);
      setConfirm(false);
      Toast.success("已恢复所选学员及其归档记录");
      onRestored();
    } catch (e) { Toast.error(e instanceof Error ? e.message : "恢复失败，请重新查询删除记录"); }
    finally { setBusy(false); }
  }

  return <section className="space-y-3 rounded-2xl border border-slate-200 bg-white p-5 sm:p-6">
    <h2 className="text-lg font-semibold">恢复学员</h2>
    <p className="text-sm text-slate-500">选择删除批次，可单独恢复其中的学员及其培训、考试记录。</p>
    <Button disabled={disabled || busy} onClick={() => void browse(1)}>查询删除记录</Button>
    {page > 0 && (batches.length ? <>
      <Select aria-label="删除批次" className="w-full" disabled={busy || disabled} value={id}
        optionList={batches.map(row => ({ value: row.id, label: new Date(row.deletedAt).toLocaleString() + " · " + row.employees.length + " 人 · " + row.id }))}
        onChange={value => { setId(String(value)); setSelected([]); }} />
      {batch && <Select multiple filter aria-label="待恢复学员" placeholder="选择待恢复学员" className="w-full"
        disabled={disabled || busy} value={selected} onChange={value => setSelected(value as number[])}
        optionList={batch.employees.map(person => ({
          value: person.id, disabled: batch.restored.includes(person.id),
          label: person.name + "（ID " + person.id + "）" + (batch.restored.includes(person.id) ? " · 已恢复" : "")
        }))} />}
      <Button disabled={!selected.length || selected.length > 100 || busy || disabled} onClick={() => setConfirm(true)}>恢复所选学员</Button>
    </> : <p>暂无已归档的删除记录。</p>)}
    {page > 0 && (page > 1 || more) && <div className="flex items-center gap-2">
      <Button disabled={busy || disabled || page === 1} onClick={() => void browse(page - 1)}>上一页</Button>
      第 {page} 页
      <Button disabled={busy || disabled || !more} onClick={() => void browse(page + 1)}>下一页</Button>
    </div>}
    <Modal visible={confirm} title="确认恢复学员" okText="确认恢复" confirmLoading={busy}
      onOk={() => void restore()} onCancel={() => { if (!busy) setConfirm(false); }}>
      将恢复 {selected.length} 名学员及其归档记录：{batch?.employees.filter(person => selected.includes(person.id)).map(person => person.name).join("、")}。
    </Modal>
  </section>;
}
