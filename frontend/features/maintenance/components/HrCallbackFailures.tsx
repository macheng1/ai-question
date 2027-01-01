"use client";

import { useCallback, useEffect, useState } from "react";
import { Button, Input, Modal, Pagination, Spin, Table, Toast } from "@douyinfe/semi-ui";
import { maintenanceApi, type HrCallbackFailure, type HrCallbackFailurePage, type Options } from "../api";
import { HrCallbackBatch } from "./HrCallbackBatch";

const pageSize = 20;
const message = (error: unknown) => error instanceof Error ? error.message : "请求失败，请稍后重试";
const time = (value: string | null) => value ? `${value.replace("T", " ").slice(0, 19)}（北京时间）` : "—";

export function HrCallbackFailures({ employees, disabled }: { employees: Options["employees"]; disabled: boolean }) {
  const [data, setData] = useState<HrCallbackFailurePage>();
  const [page, setPage] = useState(1);
  const [input, setInput] = useState("");
  const [keyword, setKeyword] = useState("");
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [retrying, setRetrying] = useState<number>();

  const load = useCallback(async () => {
    setLoading(true); setError("");
    try { setData(await maintenanceApi.failedHrCallbacks(page, pageSize, keyword)); }
    catch (e) { setError(message(e)); }
    finally { setLoading(false); }
  }, [page, keyword]);
  useEffect(() => { void load(); }, [load]);

  function search() {
    const clean = input.trim();
    if (clean.length > 100) { Toast.error("搜索内容不能超过100个字符"); return; }
    setPage(1); setKeyword(clean);
  }
  function confirmRetry(row: HrCallbackFailure) {
    Modal.confirm({
      title: "确认恢复回传任务",
      content: <div className="space-y-2 text-sm">
        <p>员工：{row.name || "未知员工"}{row.phone ? ` · ${row.phone}` : ""}</p>
        <p>任务 {row.id} · 批次 {row.batchCode || "—"} · 回传结果 {row.result}</p>
        <p>恢复后，系统会在下一次定时扫描时重新向第三方发送。</p>
      </div>,
      okText: "确认恢复",
      cancelText: "取消",
      onOk: async () => {
        setRetrying(row.id);
        try {
          const result = await maintenanceApi.retryHrCallback(row.id);
          Toast.success(result.message);
          await load();
        } catch (e) {
          Toast.error(message(e));
          await load().catch(() => undefined);
          throw e;
        } finally { setRetrying(undefined); }
      },
    });
  }

  return <section id="hr-callbacks" className="rounded-2xl border border-slate-200 bg-white p-5 sm:p-6" aria-label="HR培训结果回传">
    <div className="flex flex-wrap items-start justify-between gap-3">
      <div><h2 className="text-lg font-semibold">HR 培训结果回传</h2></div>
      <Button loading={loading} disabled={retrying !== undefined} onClick={() => void load()}>刷新</Button>
    </div>
    <HrCallbackBatch employees={employees} disabled={disabled} onQueued={() => void load()} />
    <h3 className="mt-6 text-base font-semibold">回传失败任务</h3>
    <div className="mt-4 flex flex-col gap-2 sm:flex-row">
      <Input aria-label="搜索HR回传失败任务" value={input} disabled={retrying !== undefined}
        placeholder="搜索姓名、手机号或批次号" onChange={setInput} onEnterPress={search} />
      <Button disabled={retrying !== undefined} onClick={search}>搜索</Button>
      {(keyword || input) && <Button disabled={retrying !== undefined} onClick={() => { setInput(""); setKeyword(""); setPage(1); }}>清空</Button>}
    </div>
    {error && <div role="alert" className="mt-4 rounded-lg bg-red-50 p-3 text-sm text-red-700">{error} <Button theme="borderless" onClick={() => void load()}>重试</Button></div>}
    {loading && !data && <div className="py-8 text-center"><Spin /> 正在查询失败任务…</div>}
    {data && <>
      <div className="mt-4 overflow-x-auto">
        <Table<HrCallbackFailure> rowKey="id" dataSource={data.records} pagination={false} empty="当前没有回传失败任务" scroll={{ x: 1120 }} columns={[
          { title: "任务", width: 90, render: (_, row) => `#${row.id}` },
          { title: "员工", width: 180, render: (_, row) => <div><p>{row.name || "未知员工"}</p><p className="text-xs text-slate-500">{row.phone || "—"}</p></div> },
          { title: "批次", dataIndex: "batchCode", width: 150 },
          { title: "结果", dataIndex: "result", width: 80 },
          { title: "失败次数", dataIndex: "retryCount", width: 100 },
          { title: "HTTP", width: 80, render: (_, row) => row.lastHttpStatus ?? "—" },
          { title: "失败原因", width: 260, render: (_, row) => <span className="break-words">{row.lastError || "—"}</span> },
          { title: "失败时间", width: 180, render: (_, row) => time(row.failedAt) },
          { title: "操作", fixed: "right", width: 120, render: (_, row) => <Button size="small" theme="solid" loading={retrying === row.id} disabled={retrying !== undefined && retrying !== row.id} onClick={() => confirmRetry(row)}>恢复重推</Button> },
        ]} />
      </div>
      <div className="mt-4 flex flex-wrap items-center justify-between gap-3 text-sm text-slate-500">
        <span>共 {data.total} 条失败任务</span>
        {data.total > pageSize && <Pagination total={data.total} currentPage={page} pageSize={pageSize} onPageChange={setPage} />}
      </div>
    </>}
  </section>;
}
