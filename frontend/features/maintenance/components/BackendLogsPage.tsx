"use client";
import { useEffect, useRef, useState } from "react";
import { Button, Input, Select } from "@douyinfe/semi-ui";
import { apiClient } from "@/lib/api/client";

type HttpDetail = { method:string;uri:string;query:string;requestHeaders:string;requestBody:string;status:number;responseHeaders:string;responseBody:string;durationMs:number;responseBytes:number;failure:string };
type Entry = { http?:HttpDetail; id:number;time:number;level:string;logger:string;traceId:string;message:string };
type Batch = { instance:string;startedAt:number;nextCursor:number;hasMore:boolean;retentionMinutes:number;entries:Entry[] };
type HistoryBatch = {enabled:boolean;retentionDays:number;maxBytes:number;dropped:number;warning:string;nextCursor:string|null;hasMore:boolean;entries:Entry[]};
type Filters = { level?:string;keyword:string;traceId:string;from?:string;to?:string };
const localTime=(time:number)=>{const d=new Date(time);return new Date(time-d.getTimezoneOffset()*60000).toISOString().slice(0,16);};
const defaults:Filters={keyword:"",traceId:""};
export function BackendLogsPage() {
 useEffect(()=>{
  let closed:HTMLDetailsElement[]=[];
  const before=()=>{closed=Array.from(document.querySelectorAll<HTMLDetailsElement>("details:not([open])"));closed.forEach(node=>node.open=true);};
  const after=()=>{closed.forEach(node=>node.open=false);closed=[];};
  window.addEventListener("beforeprint",before);window.addEventListener("afterprint",after);
  return ()=>{window.removeEventListener("beforeprint",before);window.removeEventListener("afterprint",after);};
 },[]);
 const [history,setHistory]=useState(false);
 const [historyCursor,setHistoryCursor]=useState<string|null>(null);
 const [historyInfo,setHistoryInfo]=useState<HistoryBatch>();
 useEffect(()=>{const initial={...defaults,from:localTime(Date.now()-86400000),to:localTime(Date.now()+60000)};setDraft(initial);setFilters(initial);},[]);
 const [draft,setDraft]=useState<Filters>(defaults);
 const [filters,setFilters]=useState<Filters>(defaults);
 const [version,setVersion]=useState(0);
 const [entries,setEntries]=useState<Entry[]>([]);
 const [auto,setAuto]=useState(true);
 const autoRef=useRef(true);
 const [busy,setBusy]=useState(false);
 const [error,setError]=useState("");
 const [info,setInfo]=useState<Batch>();
 const [updated,setUpdated]=useState<number>();
 useEffect(()=>{
  let active=true;let timer:ReturnType<typeof setTimeout>;let cursor=0;let instance="";
  setEntries([]);setInfo(undefined);setHistoryInfo(undefined);setError("");setUpdated(undefined);
  async function read() {
   setBusy(true);
   try {
    if(history) {
     const from=Date.parse(filters.from||""),to=Date.parse(filters.to||"");
     if(!Number.isFinite(from)||!Number.isFinite(to)||to<=from)throw new Error("请选择有效的开始和结束时间");
     const data=await apiClient.get<HistoryBatch>("/management/maintenance/logs/history",{level:filters.level,keyword:filters.keyword,traceId:filters.traceId,from,to,cursor:historyCursor||undefined,limit:100},{timeout:15000});
     if(!active)return;
     setEntries(data.entries);setHistoryInfo(data);setUpdated(Date.now());setError("");return;
    }
    let data=await apiClient.get<Batch>("/management/maintenance/logs",{...filters,after:cursor,limit:200},{timeout:15000});
    if(!active) return;
    if(instance && data.instance!==instance) {
     cursor=0;setEntries([]);
     data=await apiClient.get<Batch>("/management/maintenance/logs",{...filters,after:0,limit:200},{timeout:15000});
     if(!active) return;
    }
    instance=data.instance;cursor=data.nextCursor;
    setEntries(previous=>{const merged=new Map(previous.map(e=>[e.id,e]));data.entries.forEach(e=>merged.set(e.id,e));return [...merged.values()].slice(-1000);});
    setInfo(data);setUpdated(Date.now());setError("");
   } catch(e) { if(active) setError(e instanceof Error?e.message:"日志加载失败"); }
   finally { if(active) {setBusy(false);if(!history)timer=setTimeout(tick,3000);} }
  }
  function tick() {
   if(!active)return;
   if(autoRef.current && document.visibilityState==="visible") void read();
   else timer=setTimeout(tick,3000);
  }
  void read();
  return ()=>{active=false;clearTimeout(timer);};
 },[filters,version,history,historyCursor]);
 function download() {
  const lines=entries.map(e=>`${new Date(e.time).toISOString()} ${e.level} [${e.traceId||"-"}] ${e.logger}\n${e.message}${e.http?"\n"+JSON.stringify(e.http,null,2):""}`).join("\n\n");
  const url=URL.createObjectURL(new Blob([lines],{type:"text/plain;charset=utf-8"}));
  const a=document.createElement("a");a.href=url;a.download=`backend-logs-${new Date().toISOString().replaceAll(":","-")}.txt`;a.click();setTimeout(()=>URL.revokeObjectURL(url),1000);
 }
 return <main className="min-h-screen bg-slate-50 px-4 py-8 text-slate-800 sm:px-8 print:bg-white print:p-0"><div className="mx-auto max-w-7xl space-y-5">
  <header className="flex flex-wrap items-start justify-between gap-3"><div><h1 className="text-3xl font-semibold">后端日志</h1><p className="mt-2 text-sm text-slate-500">当前企业 · 已验证请求的应用日志</p></div><Button className="print:hidden" onClick={()=>window.location.assign("/profile/maintenance")}>返回数据维护</Button></header>
  <div className="rounded-xl border border-blue-100 bg-blue-50 p-4 text-sm leading-6 text-blue-900">{history?"历史模式：独立日志文件默认保留7天，受总容量上限约束。仅包含开启归档后的记录，重建容器需保留日志卷。":"实时模式：当前实例最近30分钟缓存，受容量限制，重启后清空。"} 仅显示本企业已验证请求的日志。请求与返回详情沿用脱敏规则，非 JSON 或超过32 KiB的正文不展示。多实例需分别查询；不读取任意服务器历史文件。</div>
  <div className="flex gap-2 print:hidden"><Button theme={!history?"solid":"light"} onClick={()=>{setHistory(false);setHistoryCursor(null);}}>实时日志</Button><Button theme={history?"solid":"light"} onClick={()=>{setHistory(true);setHistoryCursor(null);}}>历史日志</Button></div>
  <form className="grid gap-3 rounded-xl border border-slate-200 bg-white p-4 sm:grid-cols-[140px_1fr_1fr_auto] print:hidden" onSubmit={e=>{e.preventDefault();setHistoryCursor(null);setFilters({...draft,keyword:draft.keyword.trim(),traceId:draft.traceId.trim()});}}>
   {history&&<div className="grid gap-3 sm:col-span-4 sm:grid-cols-2"><label className="text-sm">开始时间（浏览器本地时间）<input aria-label="历史日志开始时间" type="datetime-local" value={draft.from||""} onChange={e=>setDraft({...draft,from:e.target.value})} className="mt-1 block w-full rounded border p-2"/></label><label className="text-sm">结束时间（不含）<input aria-label="历史日志结束时间" type="datetime-local" value={draft.to||""} onChange={e=>setDraft({...draft,to:e.target.value})} className="mt-1 block w-full rounded border p-2"/></label></div>}
   <div><label className="mb-1 block text-sm">级别</label><Select aria-label="日志级别" style={{width:"100%"}} showClear placeholder="全部级别" value={draft.level} optionList={["INFO","WARN","ERROR"].map(value=>({value,label:value}))} onChange={value=>setDraft({...draft,level:typeof value==="string"?value:undefined})}/></div>
   <div><label htmlFor="log-keyword" className="mb-1 block text-sm">关键词</label><Input id="log-keyword" value={draft.keyword} maxLength={160} placeholder="错误内容、视频事件、类名" onChange={keyword=>setDraft({...draft,keyword})}/></div>
   <div><label htmlFor="log-trace" className="mb-1 block text-sm">traceId</label><Input id="log-trace" value={draft.traceId} maxLength={160} placeholder="完整请求追踪编号" onChange={traceId=>setDraft({...draft,traceId})}/></div>
   <div className="flex items-end gap-2"><Button htmlType="submit" theme="solid">查询</Button><Button onClick={()=>{const reset={...defaults,from:localTime(Date.now()-86400000),to:localTime(Date.now()+60000)};setDraft(reset);setFilters(reset);setHistoryCursor(null);}}>重置</Button></div>
  </form>
  <div className="flex flex-wrap items-center justify-between gap-3"><p className="text-sm text-slate-500">当前显示 {entries.length} 条（{history?"历史每页最多100条":"实时最多1000条"}）{updated?` · 更新于 ${new Date(updated).toLocaleTimeString()}`:""}{info?.hasMore?" · 后续刷新继续加载":""}</p><div className="flex flex-wrap gap-2 print:hidden">
   {!history&&<Button onClick={()=>{autoRef.current=!autoRef.current;setAuto(autoRef.current);}}>{auto?"暂停自动刷新":"开启自动刷新"}</Button>}
   <Button loading={busy} onClick={()=>{setHistoryCursor(null);setVersion(v=>v+1);}}>{history?"重新查询历史":"刷新最近日志"}</Button>
   {history&&<Button disabled={busy||!historyInfo?.hasMore} onClick={()=>setHistoryCursor(historyInfo?.nextCursor||null)}>继续读取历史</Button>}
   <Button disabled={!entries.length} onClick={()=>setEntries([])}>清空显示</Button>
   <Button disabled={!entries.length} onClick={download}>下载 TXT</Button>
   <Button disabled={!entries.length} onClick={()=>window.print()}>打印</Button>
  </div></div>
  {historyInfo&&<div className="rounded-xl bg-blue-50 p-3 text-sm">历史保存：{historyInfo.enabled?"已开启":"未开启"} · 保留{historyInfo.retentionDays}天 · 总容量上限{Math.round(historyInfo.maxBytes/1024/1024)} MiB{historyInfo.hasMore?" · 还有记录，可继续读取（筛选扫描也会分页）":" · 本次查询已读完"}{historyInfo.warning&&<p className="text-amber-800">{historyInfo.warning}</p>}{historyInfo.dropped>0&&<p className="text-amber-800">本次运行有{historyInfo.dropped}条日志未成功归档，请检查磁盘、权限或写入负载。</p>}</div>}
  {error&&<div role="alert" className="rounded-xl bg-red-50 p-4 text-sm text-red-700">{error}。可手动刷新重试。</div>}
  <section aria-label="日志内容" tabIndex={0} className="max-h-[65vh] overflow-y-auto overscroll-contain [scrollbar-gutter:stable] rounded-xl border border-slate-200 bg-slate-950 text-slate-200 print:max-h-none print:overflow-visible print:border-0 print:bg-white print:text-black">
   {!entries.length?<p className="p-8 text-center text-sm text-slate-400">{busy?"正在读取日志…":"暂无符合条件的日志。可在另一个页面执行操作后刷新。"}</p>:<ol className="divide-y divide-slate-800 print:divide-slate-200">{entries.map(e=><li key={`${e.time}-${e.traceId}-${e.id}`} className="p-4 print:break-inside-avoid"><div className="flex flex-wrap gap-x-3 gap-y-1 font-mono text-xs"><time>{new Date(e.time).toLocaleString()}</time><span className={e.level==="ERROR"?"text-red-400":e.level==="WARN"?"text-amber-300":"text-sky-300"}>{e.level}</span><span className="break-all">{e.logger}</span>{e.traceId&&<span className="break-all text-slate-400">traceId={e.traceId}</span>}</div><pre className="mt-2 whitespace-pre-wrap break-all font-mono text-sm leading-6">{e.message}</pre>{e.http&&<details className="mt-3 rounded border border-slate-700 p-3"><summary className="cursor-pointer text-sm text-sky-300">请求与返回详情 · {e.http.status} · {e.http.durationMs} ms · {e.http.responseBytes} 字节</summary><div className="mt-3 space-y-4">{[
    ["查询参数",e.http.query||"无"],["请求头",e.http.requestHeaders],["请求体",e.http.requestBody],
    ["响应头",e.http.responseHeaders],["返回正文",e.http.responseBody],...(e.http.failure?[["异常类型",e.http.failure]]:[])
   ].map(([label,value])=><div key={label}><h3 className="text-sm font-semibold text-slate-400">{label}</h3><pre className="mt-1 max-h-96 overflow-auto whitespace-pre-wrap break-all font-mono text-xs leading-5 print:max-h-none">{value}</pre></div>)}</div></details>}</li>)}</ol>}
  </section><p className="text-xs text-slate-500">实时日志每3秒刷新，后台标签页暂停；历史日志手动分页，时间筛选按浏览器本地时区解释。“清空显示”只清空当前页面，不删除服务器日志。下载与打印仅包含当前页面记录。</p>
 </div></main>;
}
