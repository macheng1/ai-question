"use client";
import { Input, Select } from "@douyinfe/semi-ui";
import type { CleanupKind, FilterValues } from "../api";

export const filterLabels: Record<keyof FilterValues,string> = {
  trainingName:"培训名称包含", trainingStatus:"培训状态", category:"培训分类", requirementType:"学习要求",
  employeeName:"学员姓名包含", phone:"手机号（完整匹配）", employeeNo:"工号（完整匹配）",
  employeeStatus:"学员状态", learnerType:"学员类型", createdFrom:"创建日期从", createdTo:"创建日期至",
};
const choices: Partial<Record<keyof FilterValues, [string,string][]>> = {
  trainingStatus:[["未开始","NOT_STARTED"],["进行中","ONGOING"],["已结束","ENDED"],["未设置","UNSET"]],
  category:[["未分类","UNCATEGORIZED"],["入职培训","ONBOARDING"],["安全培训","SAFETY"],["规章制度","POLICY"]],
  requirementType:[["必修","REQUIRED"],["选修","ELECTIVE"]],
  employeeStatus:[["启用","ACTIVE"],["停用","INACTIVE"]],
  learnerType:[["内部","INTERNAL"],["外部","EXTERNAL"]],
};
export function FilterSummary({value}:{value?:FilterValues}) {
  if (!value) return null;
  return <ul className="space-y-1 text-sm text-slate-600">{(Object.entries(value) as [keyof FilterValues,string][]).filter(([,v])=>!!v).map(([key,v])=><li key={key}>{filterLabels[key]}：{choices[key]?.find(([,code])=>code===v)?.[0] ?? v}</li>)}</ul>;
}
export function MaintenanceFilters({kind,value,onChange,disabled}:{kind:CleanupKind;value:FilterValues;onChange:(value:FilterValues)=>void;disabled:boolean}) {
  const fields: (keyof FilterValues)[] = kind === "TRAININGS" ? ["trainingName","trainingStatus","category","requirementType"] : ["employeeName","phone","employeeNo","employeeStatus","learnerType"];
  function update(key:keyof FilterValues,text:string) { const next={...value}; if(text) next[key]=text; else delete next[key]; onChange(next); }
  return <fieldset disabled={disabled} className="space-y-3 rounded-xl border border-slate-200 p-4">
    <legend className="px-1 text-sm font-medium">组合筛选（可选）</legend>
    <p className="text-xs leading-5 text-slate-500">所有条件同时满足；填写 ID 后，只在这些 ID 中进一步筛选。不填 ID 时必须至少填写一个条件，每次最多 100 个目标。</p>
    <div className="grid gap-3 sm:grid-cols-2">{fields.map(key=><div key={key}><label className="mb-1 block text-sm" htmlFor={`filter-${key}`}>{filterLabels[key]}</label>{choices[key] ? <Select id={`filter-${key}`} aria-label={filterLabels[key]} style={{width:"100%"}} disabled={disabled} showClear value={value[key]} placeholder="不限" optionList={choices[key]!.map(([label,v])=>({label,value:v}))} onChange={v=>update(key,typeof v==="string"?v:"")} /> : <Input id={`filter-${key}`} disabled={disabled} value={value[key]??""} maxLength={160} placeholder="不限" onChange={v=>update(key,v)} />}</div>)}
    {(["createdFrom","createdTo"] as const).map(key=><div key={key}><label className="mb-1 block text-sm" htmlFor={`filter-${key}`}>{filterLabels[key]}</label><input id={`filter-${key}`} type="date" disabled={disabled} value={value[key]??""} onChange={e=>update(key,e.target.value)} className="w-full min-w-0 rounded border border-slate-200 bg-slate-50 px-2 py-1.5 text-sm" /></div>)}
    </div><p className="text-xs leading-5 text-slate-500">创建日期按服务器日期筛选，包含开始和结束当天；不是学习记录发生日期。</p>
  </fieldset>;
}
