"use client";

import { matchesSelection } from "@/lib/api/mailResults";
import { useEffect, useState } from "react";
import { useMountedRef } from "@/lib/hooks/useMountedRef";
import { Banner, Button, Modal, Space, Table, Toast, Typography } from "@douyinfe/semi-ui";
import { getReminderPreview, sendReminders, type Training, type ReminderPreview, type ReminderRecipient } from "../api";

const dateText = (value: string | null) => value ? value.replace("T", " ").slice(0, 16) : "未设置";

export function TrainingReminderModal({ training, onClose }: { training: Training; onClose: () => void }) {
  const activeModal = useMountedRef();
  const [preview, setPreview] = useState<ReminderPreview>();
  const [selected, setSelected] = useState<number[]>([]);
  const [loading, setLoading] = useState(true);
  const [sending, setSending] = useState(false);
  const [error, setError] = useState("");
  const [submitted, setSubmitted] = useState(false);
  const [reload, setReload] = useState(0);
  useEffect(() => {
    let active = true;
    setLoading(true); setError(""); setSubmitted(false); setPreview(undefined); setSelected([]);
    getReminderPreview(training.id).then(data => {
      if (!active) return;
      setPreview(data);
      setSelected(data.recipients.filter(person => person.selectable).slice(0, 50).map(person => person.employeeId));
    }).catch(e => { if (active) setError(e instanceof Error ? e.message : "名单加载失败"); })
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [training.id, reload]);

  const hasExam = training.assessmentId != null;

  const send = async () => {
    if (!preview || sending || submitted || !selected.length) return;
    setSending(true); setError("");
    try {
      const response = await sendReminders(training.id, selected,
        rows => !activeModal.current && rows.some(row => row.status === "FAILED" || row.status === "UNKNOWN"));
      if (!matchesSelection(selected, response))
        throw new Error("发送结果与所选学员不一致，请核对发送记录后再操作");
      setSubmitted(true);
      const sent = response.filter(result => result.status === "SENT").length;
      if (sent === selected.length) {
        Toast.success("发送成功");
        if (activeModal.current) onClose();
        return;
      }
      const failed = response.filter(result => result.status === "FAILED").length;
      const unknown = response.filter(result => result.status === "UNKNOWN").length;
      const skipped = response.filter(result => result.status === "SKIPPED").length;
      const summary = [
        sent && `${sent} 人发送成功`,
        failed && `${failed} 人发送失败`,
        unknown && `${unknown} 人结果待确认，请先核对收件情况`,
        skipped && `${skipped} 人已跳过`,
      ].filter(Boolean).join("，");
      if (!activeModal.current) { Toast.warning(failed || unknown ? summary + "。重新选择原名单可查看发送详情" : summary); return; }
      setSelected(response.filter(item => item.status === "FAILED").map(item => item.employeeId));
      if (failed) setSubmitted(false);
      setError([summary, ...response.filter(result => result.status === "FAILED" || result.status === "UNKNOWN").map(result => `${result.name}：${result.message}`)].filter(Boolean).join("；") || "未收到发送结果，请刷新名单核对");
    } catch (e) { const message = e instanceof Error ? e.message : "邮件任务异常"; if (activeModal.current) setError(message); else Toast.error(message); }
    finally { setSending(false); }
  };

  return <Modal visible title={`一键提醒 · ${training.name}`} width="min(960px, calc(100vw - 24px))" maskClosable={!sending} closable onCancel={onClose} bodyStyle={{ maxHeight: "65dvh", overflowY: "auto" }} footer={<Space wrap>
    <Button onClick={onClose}>{sending ? "后台发送" : "关闭"}</Button>
    <Button disabled={sending || loading} onClick={() => setReload(value => value + 1)}>刷新名单</Button>
    <Button theme="solid" loading={sending} disabled={loading || !preview?.mailConfigured || !selected.length || selected.length > 50 || submitted} onClick={send}>发送提醒（{selected.length} 人）</Button>
  </Space>}>
    <div className="flex flex-col gap-4">
      <Banner type="info" closeIcon={null} description={<div className="space-y-2">
        <strong>逾期未完成规则</strong>
        <p>培训：超过培训结束时间，仍未完成全部材料学习（无材料培训需确认完成）。</p>
        {hasExam && <p>考试：超过关联考试结束时间，尚未参加、未交卷或最后一次成绩未通过。</p>}
        <p>{hasExam && "培训与考试使用相同起止时间。"}未开始学习的员工也包含在内；满意度评估不计入。同一员工的多个原因合并为一封邮件。</p>
        <p>结束后可回看材料，不再记录学习进度{hasExam && "或参加考试"}；如需继续学习{hasExam && "或考试"}，请联系培训管理员。</p>
      </div>} />
      {preview && <Space wrap><Typography.Text>培训结束：{dateText(preview.trainingEndAt)}</Typography.Text>{hasExam && <Typography.Text>考试结束：{dateText(preview.examEndAt)}</Typography.Text>}</Space>}
      {preview && !preview.trainingEndAt && <Banner type="warning" description="历史培训未设置结束时间，无法判定培训逾期，请联系管理员核查。" />}
      {preview && !preview.mailConfigured && <Banner type="warning" description="当前后端未读取到完整的邮件配置，请确认已加载发件邮箱配置，并重启后端后刷新名单。" />}
      {error && <Banner type="danger" description={error} />}
      <p className="text-sm text-slate-500">每次最多选择 50 人。缺少有效邮箱的员工不可选；发送前再次检查完成情况。刷新名单后再次发送会产生新的提醒。</p>
      <Table<ReminderRecipient> rowKey="employeeId" loading={loading} dataSource={preview?.recipients || []} pagination={{ pageSize: 10 }} scroll={{ x: 880 }} empty="当前没有逾期未完成的学员，仅在结束时间后列出未完成人员" rowSelection={{ selectedRowKeys: selected, onChange: keys => setSelected((keys || []).map(Number)), getCheckboxProps: row => ({ disabled: sending || submitted || !row.selectable }) }} columns={[
        { title: "姓名", dataIndex: "name", width: 100 },
        { title: "部门", dataIndex: "department", width: 120 },
        { title: "邮箱", width: 220, render: (_, row) => <span className="break-all">{row.email || "未填写"}{!row.selectable && <Typography.Text type="danger">（邮箱无效）</Typography.Text>}</span> },
        { title: "未完成原因", width: 180, render: (_, row) => row.reasons.join("、") },
        { title: "上次发送", width: 160, render: (_, row) => row.lastSentAt ? dateText(row.lastSentAt) : "未发送" },
      ]} />
    </div>
  </Modal>;
}
