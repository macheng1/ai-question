"use client";

import { useEffect, useState } from "react";
import { Button, Checkbox } from "@douyinfe/semi-ui";
import { maintenanceApi, type Retake } from "../api";

export function RetakeDetails({row}: {row: Retake}) {
  return <div className="text-sm leading-6">
    <strong>{row.candidateName}（学员 {row.employeeId}） · {row.examName}（场次 {row.taskId}）</strong>
    <p>首次通过 · {row.passAt} · {row.passScore} 分（答卷 {row.passId}）</p>
    <p>重考 · {row.startedAt} · {row.status === "SUBMITTED" ? `${row.score} 分，${row.passed ? "通过" : "未通过"}` : row.status === "PENDING_REVIEW" ? "待阅卷" : "考试中"}（答卷 {row.id}）</p>
  </div>;
}

export function RetakePicker({selected, disabled, onChange}: {
  selected: number[]; disabled: boolean; onChange: (ids: number[]) => void;
}) {
  const [cursors, setCursors] = useState([0]);
  const [retry, setRetry] = useState(0);
  const [rows, setRows] = useState<Retake[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const cursor = cursors[cursors.length - 1];
  useEffect(() => {
    let current = true;
    setLoading(true); setRows([]); setError("");
    maintenanceApi.retakes(cursor).then(data => { if (current) setRows(data); })
      .catch(e => { if (current) setError(e instanceof Error ? e.message : "查询失败"); })
      .finally(() => { if (current) setLoading(false); });
    return () => { current = false; };
  }, [cursor, retry]);
  return <div className="space-y-3">
    {loading && <p>正在查询重考成绩…</p>}
    {error && <p role="alert">{error} <Button onClick={() => setRetry(n => n + 1)}>重试</Button></p>}
    {!loading && !error && !rows.length && <p>没有首次通过后再次开考的记录。</p>}
    <div className="max-h-96 space-y-3 overflow-auto">{rows.slice(0, 50).map(row =>
      <Checkbox key={row.id} checked={selected.includes(row.id)}
        disabled={disabled || row.status !== "SUBMITTED" || (!selected.includes(row.id) && selected.length >= 100)}
        onChange={e => onChange(e.target.checked ? [...selected, row.id] : selected.filter(id => id !== row.id))}>
        <RetakeDetails row={row} />
      </Checkbox>)}</div>
    <p className="text-sm text-slate-600">已选 {selected.length} 份，每次最多 100 份。</p>
    {cursors.length > 1 && <Button disabled={disabled || loading} onClick={() => setCursors(c => c.slice(0, -1))}>上一页</Button>}
    {rows.length > 50 && <Button disabled={disabled || loading} onClick={() => setCursors(c => [...c, rows[49].id])}>下一页</Button>}
  </div>;
}
