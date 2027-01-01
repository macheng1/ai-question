import { Button, Modal, Select, Toast } from "@douyinfe/semi-ui";
import { useRef, useState } from "react";
import { moveEmployees, type Department, type Employee } from "./api";

type Props = {
  selected: Employee[];
  departments: Department[];
  disabled: boolean;
  onMoved: () => Promise<void>;
};

export function BatchDepartmentMove({ selected, departments, disabled, onMoved }: Props) {
  const [open, setOpen] = useState(false);
  const [departmentId, setDepartmentId] = useState<number>();
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState("");
  const busy = useRef(false);
  const target = departments.find(d => d.id === departmentId);
  const unchanged = selected.filter(e => e.departmentId === departmentId).length;
  const changes = selected.length - unchanged;
  const canSubmit = !disabled && !saving && target && changes > 0;

  async function submit() {
    if (!canSubmit || !target || busy.current) return;
    busy.current = true;
    setSaving(true);
    setError("");
    try {
      const { changedCount, unchangedCount } = await moveEmployees(selected.map(e => e.id), target.id);
      setOpen(false);
      Toast.success(`已调整 ${changedCount} 名学员的部门` +
        (unchangedCount ? `，${unchangedCount} 人已在该部门` : ""));
      await onMoved();
    } catch (e) {
      setError(e instanceof Error ? e.message : "调部门失败，请重试");
    } finally {
      busy.current = false;
      setSaving(false);
    }
  }

  return <>
    <Button disabled={disabled || saving || !selected.length || !departments.length}
      onClick={() => { setDepartmentId(undefined); setError(""); setOpen(true); }}>
      批量调部门{selected.length > 0 && `（${selected.length}）`}
    </Button>
    <Modal title="批量调部门" visible={open} centered width="min(500px, 94vw)"
      bodyStyle={{ maxHeight: "65vh", overflowY: "auto" }} maskClosable={false}
      closable={!saving} closeOnEsc={!saving} onCancel={() => { if (!busy.current) setOpen(false); }}
      cancelText="取消" cancelButtonProps={{ disabled: saving }} okText="确认调部门"
      okButtonProps={{ disabled: !canSubmit }} confirmLoading={saving} onOk={() => void submit()}>
      <div className="space-y-4">
        <div>
          <p className="mb-2 font-medium">已选 {selected.length} 名学员</p>
          <ul className="max-h-36 divide-y divide-slate-100 overflow-y-auto rounded-lg border border-slate-200 px-3">
            {selected.map(e => <li key={e.id} className="flex items-center justify-between gap-3 py-2 text-sm">
              <span className="min-w-0 break-all">{e.name}
                <span className="ml-2 whitespace-nowrap text-xs text-slate-500">尾号 {e.phone.slice(-4)}</span>
              </span>
              <span className="max-w-[50%] break-all text-right text-slate-500">{e.departmentName}</span>
            </li>)}
          </ul>
        </div>
        <div>
          <label htmlFor="move-department" className="mb-2 block font-medium">目标部门</label>
          <Select id="move-department" aria-label="目标部门" filter showClear style={{ width: "100%" }}
            disabled={saving} placeholder="请选择目标部门" value={departmentId}
            optionList={departments.map(d => ({ label: d.name, value: d.id }))}
            onChange={value => { setDepartmentId(value == null ? undefined : Number(value)); setError(""); }} />
          {unchanged > 0 && <p role="status" className="mt-2 text-sm text-slate-600">
            {changes ? `将调整 ${changes} 人，另有 ${unchanged} 人已在该部门，将自动跳过。` : "所选学员均已在该部门，请选择其他部门。"}
          </p>}
        </div>
        <p className="text-sm leading-6 text-slate-500">
          原培训和考试记录保留。在用学员会按新部门的分配规则补充培训任务。
        </p>
        {error && <p role="alert" className="text-sm text-red-600">{error}</p>}
      </div>
    </Modal>
  </>;
}
