"use client";

import { useRef, useState } from "react";
import { useMountedRef } from "@/lib/hooks/useMountedRef";
import { Banner, Button, Input, Modal, Toast } from "@douyinfe/semi-ui";
import { splitDeliveryIssues } from "@/lib/api/mailResults";
import { sendMailJob, type RosterScope } from "@/lib/api/mailJobs";
import { selectedLearnerCount } from "../roster";
import type { DashboardFilters } from "../types";

const titles: Record<RosterScope, string> = {
  incomplete: "发送未完成人员清单",
  overdue: "发送逾期需跟进人员清单",
  failedExams: "发送考试未通过人员清单",
};

export function OverdueEmailDialog({ scope, records, filters, onClose }: {
  scope: RosterScope; records: string[]; filters: DashboardFilters; onClose: () => void;
}) {
  const active = useMountedRef();
  const [manual, setManual] = useState("");
  const [error, setError] = useState("");
  const [failures, setFailures] = useState<{ email: string; reason: string }[]>([]);
  const [busy, setBusy] = useState(false);
  const sending = useRef(false);
  const recipients = Array.from(new Set(manual.split(/[\s,;，；]+/).map(s => s.trim().toLowerCase()).filter(Boolean)));
  async function send() {
    if (sending.current || !recipients.length) return;
    if (recipients.some(email => !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email))) {
      setError("请检查收件邮箱格式"); return;
    }
    sending.current = true;
    setBusy(true);
    setError("");
    setFailures([]);
    try {
      const issues = await sendMailJob<{ email: string; reason: string; uncertain: boolean }[]>({ kind: "FORWARD", scope, selection: { ...filters, records, recipients } },
        rows => !active.current && rows.length > 0);
      const { retry, unknown } = splitDeliveryIssues(issues);
      if (!issues.length) { Toast.success("名单发送成功"); if (active.current) onClose(); }
      else if (!active.current) Toast.warning(`名单有 ${issues.length} 个地址需核对，使用原名单和收件地址可查看详情`);
      else {
        setManual(retry.map(item => item.email).join("；"));
        setFailures(issues);
        setError(`发送成功 ${recipients.length - issues.length} 个，失败 ${retry.length} 个。`
          + (unknown ? `${unknown} 个结果待确认，请先核对收件情况。` : "")
          + (retry.length ? "仅保留明确失败的地址供重试。" : ""));
      }
    } catch (e) { const message = e instanceof Error ? e.message : "发送失败"; if (active.current) setError(message); else Toast.error(message); }
    finally { sending.current = false; setBusy(false); }
  }
  return <Modal title={titles[scope]} visible onCancel={onClose} closable
    maskClosable={false} closeOnEsc footer={<>
      <Button onClick={onClose}>{busy ? "后台发送" : "取消"}</Button>
      <Button theme="solid" loading={busy} disabled={!recipients.length || busy} onClick={send}>发送</Button>
    </>}>
    <div className="space-y-4">
      <p>已选 {selectedLearnerCount(records)} 名学员，共 {records.length} 条{scope === "failedExams" ? "考试未通过" : "培训"}记录。</p>
      <Input aria-label="手动填写收件邮箱" value={manual} disabled={busy} onChange={setManual}
        placeholder="手动填写邮箱，多个地址用逗号或分号分隔" />
      {!!failures.length && <div className="max-h-64 overflow-auto"><table className="w-full text-left text-sm"><thead><tr><th>收件邮箱</th><th>失败原因</th></tr></thead><tbody>{failures.map(item => <tr key={item.email}><td className="py-2 pr-3">{item.email}</td><td>{item.reason}</td></tr>)}</tbody></table></div>}
      {error && <Banner type="danger" description={error} closeIcon={null} />}
    </div>
  </Modal>;
}
