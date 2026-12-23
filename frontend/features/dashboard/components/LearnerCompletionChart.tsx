import { useState } from "react";
import { Card, Empty, Modal, Pagination, Popover } from "@douyinfe/semi-ui";
import type { CompletionPage, CompletionTraining } from "../types";
import { StatHint } from "./StatHint";

const segments = [
  { key: "completed", label: "已完成", bar: "bg-[#28856c]", text: "text-emerald-800" },
  { key: "pending", label: "待完成", bar: "bg-[#f59b32]", text: "text-amber-700" },
] as const;

function TrainingList({ items }: { items: CompletionTraining[] }) {
  return (
    <ol className="m-0 list-decimal space-y-2 break-words pl-5 text-sm leading-6">
      {items.map(item => <li key={item.id}>{item.name}</li>)}
    </ol>
  );
}

export function LearnerCompletionChart({ data, onPageChange }: {
  data: CompletionPage;
  onPageChange: (page: number) => void;
}) {
  const [detail, setDetail] = useState<{ name: string; segment: typeof segments[number]; items: CompletionTraining[] }>();
  function openDetail(row: CompletionPage["rows"][number], segment: typeof segments[number]) {
    setDetail({ name: row.name, segment, items: row[segment.key] });
  }
  const columns = "grid grid-cols-[minmax(0,1fr)_52px_52px] items-center gap-x-2 sm:grid-cols-[minmax(110px,18%)_1fr_80px_80px]";
  return (
    <Card title={<span className="inline-flex items-center gap-1">学员培训完成情况
      <StatHint label="学员培训完成情况" text="按待完成场次从多到少排列。待完成包含未开始和进行中，不限是否逾期。条形长度表示培训场次。" />
    </span>}>
      <div className="mb-4 flex flex-wrap items-center justify-between gap-2 text-sm text-slate-600">
        <span>仅展示有待完成培训的学员，点击色块或数字查看培训清单。</span>
        <div className="flex gap-4">
          {segments.map(s => <span key={s.key} className="inline-flex items-center gap-2">
            <span className={`h-3 w-3 rounded-sm ${s.bar}`} />{s.label}
          </span>)}
        </div>
      </div>
      {!data.total ? <Empty description="当前筛选范围内暂无待完成培训的学员" /> : (
        <>
          <div className={`${columns} px-2 text-center text-xs text-slate-500`}>
            <span className="text-left">学员（{data.total} 人）</span>
            <span className="hidden sm:block" />
            {segments.map(s => <span key={s.key}>{s.label}</span>)}
          </div>
          <ul className="m-0 mt-2 list-none p-0">
            {data.rows.map(row => (
              <li key={row.employeeId} className={`${columns} gap-y-2 rounded-md px-2 py-2 hover:bg-teal-50/60`}>
                <div className="break-words text-sm">
                  {row.name}
                  {row.departmentName && <span className="block text-xs text-slate-500">{row.departmentName}</span>}
                </div>
                <div className="col-span-3 row-start-2 flex h-5 overflow-hidden rounded-sm bg-slate-50 sm:col-span-1 sm:col-start-2 sm:row-start-1">
                  {segments.map(s => {
                    const items = row[s.key];
                    if (!items.length) return null;
                    const title = `${row.name} · ${s.label} ${items.length} 场`;
                    return (
                      <Popover key={s.key} position="top" trigger="hover" mouseLeaveDelay={150} clickToHide content={
                        <div className="max-w-[min(320px,80vw)] p-4">
                          <div className="mb-2 font-semibold">{title}</div>
                          <TrainingList items={items.slice(0, 5)} />
                          {items.length > 5 && (
                            <button type="button" onClick={() => openDetail(row, s)}
                              className="mt-2 block w-full cursor-pointer rounded py-1 text-left text-sm font-medium text-teal-800 hover:underline">
                              点击查看全部 {items.length} 场
                            </button>
                          )}
                        </div>
                      }>
                        <button type="button" aria-label={title} onClick={() => openDetail(row, s)}
                          className={`h-full cursor-pointer border-0 p-0 hover:brightness-95 ${s.bar}`}
                          style={{ width: `${100 * items.length / data.maxAssigned}%` }} />
                      </Popover>
                    );
                  })}
                </div>
                {segments.map(s => {
                  const items = row[s.key];
                  const title = `${row.name} · ${s.label} ${items.length} 场`;
                  return <button key={s.key} type="button" disabled={!items.length} aria-label={`查看${title}`}
                    className={`rounded py-1 font-semibold tabular-nums enabled:cursor-pointer enabled:hover:underline disabled:text-slate-400 ${s.text}`}
                    onClick={() => openDetail(row, s)}>{items.length}</button>;
                })}
              </li>
            ))}
          </ul>
          {data.total > data.pageSize && <Pagination className="mt-4" size="small" total={data.total}
            currentPage={data.page} pageSize={data.pageSize} onPageChange={onPageChange} />}
        </>
      )}
      {detail && (
        <Modal
          visible
          centered
          width="min(520px, 92vw)"
          footer={null}
          onCancel={() => setDetail(undefined)}
          title={
            <span className="flex flex-wrap items-center gap-2">
              <span className="break-all text-lg font-semibold text-slate-900">{detail.name}</span>
              <span className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-medium ${detail.segment.text} ${detail.segment.key === "pending" ? "bg-amber-50" : "bg-emerald-50"}`}>
                <span className={`h-1.5 w-1.5 rounded-full ${detail.segment.bar}`} />
                {detail.segment.label}
              </span>
            </span>
          }
        >
          <div className="pb-6">
            <div className="mb-2 flex items-center justify-between text-sm">
              <span className="font-medium text-slate-700">培训清单</span>
              <span className="text-slate-500">共 {detail.items.length} 场</span>
            </div>
            <ol className="m-0 max-h-[55dvh] list-none divide-y divide-slate-100 overflow-y-auto rounded-lg border border-solid border-slate-200 p-0">
              {detail.items.map((item, index) => (
                <li key={item.id} className="flex items-start gap-3 px-4 py-3.5 text-sm leading-6 text-slate-800 hover:bg-slate-50">
                  <span aria-hidden="true" className="min-w-6 shrink-0 rounded-md bg-slate-100 px-1 text-center text-xs font-medium leading-6 tabular-nums text-slate-600">
                    {String(index + 1).padStart(2, "0")}
                  </span>
                  <span className="min-w-0 break-words">{item.name}</span>
                </li>
              ))}
            </ol>
          </div>
        </Modal>
      )}
    </Card>
  );
}
