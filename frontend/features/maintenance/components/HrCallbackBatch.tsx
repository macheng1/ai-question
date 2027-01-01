"use client";

import { useState } from "react";
import { Button, Modal, Select, Toast } from "@douyinfe/semi-ui";
import { maintenanceApi, type HrCallbackQueueResult, type Options } from "../api";

const statusLabels: Record<HrCallbackQueueResult["status"], string> = {
  QUEUED: "已入队",
  ALREADY_QUEUED: "已在队列",
  ALREADY_SENT: "相同结果已发送",
  SKIPPED: "暂不可推送",
  ERROR: "处理失败",
};

export function HrCallbackBatch({ employees, disabled, onQueued }: {
  employees: Options["employees"];
  disabled: boolean;
  onQueued: () => void;
}) {
  const [selected, setSelected] = useState<number[]>([]);
  const [confirming, setConfirming] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [results, setResults] = useState<HrCallbackQueueResult[]>([]);
  const hrEmployees = employees.filter(employee => employee.data_source === "THIRD_PARTY");
  const employeeNames = new Map(hrEmployees.map(employee => [employee.id, employee.name]));
  const selectedIds = selected.filter(id => employeeNames.has(id));

  async function queue() {
    if (disabled || submitting || selectedIds.length === 0 || selectedIds.length > 100) return;
    setSubmitting(true);
    try {
      const rows = await maintenanceApi.queueHrCallbacks(selectedIds);
      setResults(rows);
      setConfirming(false);
      if (rows.some(row => row.status === "QUEUED")) onQueued();
    } catch (error) {
      Toast.error(error instanceof Error ? error.message : "批量提交失败，请稍后重试");
    } finally {
      setSubmitting(false);
    }
  }

  return <div className="mt-4 space-y-3 rounded-xl border border-slate-200 p-4">
    <h3 className="text-base font-semibold">批量推送学习结果</h3>
    <p className="text-sm text-slate-500">每批最多 100 名 HR 来源学员。已形成最终结果的学员将在入队后由定时任务发送给镭芯。</p>
    <div className="flex flex-col gap-2 sm:flex-row">
      <Select aria-label="选择要推送学习结果的学员" style={{ width: "100%" }} multiple filter showClear
        disabled={disabled || submitting} value={selectedIds} placeholder="搜索姓名、手机号或学员 ID"
        optionList={hrEmployees.map(employee => ({
          label: employee.name + " · " + employee.phone + "（ID " + employee.id + "）", value: employee.id,
        }))} onChange={value => setSelected(Array.isArray(value) ? value as number[] : [])} />
      <Button theme="solid" disabled={disabled || submitting || selectedIds.length === 0 || selectedIds.length > 100}
        onClick={() => { setResults([]); setConfirming(true); }}>批量推送</Button>
    </div>
    {selectedIds.length > 100 && <p role="alert" className="text-sm text-red-600">所选学员超过 100 名，请分批推送。</p>}
    {hrEmployees.length === 0 && <p className="text-sm text-slate-500">当前企业没有 HR 来源学员。</p>}
    <Modal title="确认批量推送学习结果" visible={confirming} confirmLoading={submitting}
      okText="确认入队" cancelText="取消" onOk={() => void queue()} onCancel={() => { if (!submitting) setConfirming(false); }}>
      <p>将重新评估已选的 {selectedIds.length} 名学员，并把符合条件的结果加入镭芯回传队列。</p>
      <ul className="mt-3 max-h-40 list-inside list-disc overflow-auto text-sm">
        {selectedIds.map(id => <li key={id}>{employeeNames.get(id)}（ID {id}）</li>)}
      </ul>
    </Modal>
    {results.length > 0 && <div className="space-y-2" aria-live="polite">
      <p className="text-sm font-medium">已处理 {results.length} 名学员，{results.filter(row => row.status === "QUEUED").length} 名已入队。</p>
      <div className="max-h-80 overflow-auto">
        <table className="w-full text-left text-sm">
          <thead className="border-b text-slate-500"><tr><th scope="col" className="p-2">学员</th><th scope="col" className="p-2">处理状态</th><th scope="col" className="p-2">回传结果 / 原因</th></tr></thead>
          <tbody>{results.map(row => <tr key={row.employeeId} className="border-b border-slate-100 align-top">
            <td className="p-2">{employeeNames.get(row.employeeId)}（ID {row.employeeId}）</td>
            <td className="p-2">{statusLabels[row.status]}</td>
            <td className="p-2">{row.result === "PASS" ? "通过" : row.result === "FAIL" ? "未通过" : null}
              {row.reasons.length > 0 && <ul className="space-y-1">{row.reasons.map(reason => <li key={reason}>{reason}</li>)}</ul>}
            </td>
          </tr>)}</tbody>
        </table>
      </div>
    </div>}
  </div>;
}
