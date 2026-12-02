"use client";
import { useEffect, useRef, useState } from "react";
import { Button, Input, Select } from "@douyinfe/semi-ui";
import { apiClient } from "@/lib/api/client";

type HttpDetail = { method:string;uri:string;query:string;requestHeaders:string;requestBody:string;status:number;responseHeaders:string;responseBody:string;durationMs:number;responseBytes:number;failure:string };
type Entry = { http?:HttpDetail; id:number;time:number;level:string;logger:string;traceId:string;message:string };
type Batch = { instance:string;startedAt:number;nextCursor:number;hasMore:boolean;retentionMinutes:number;entries:Entry[] };
type Filters = { level?:string;keyword:string;traceId:string };
const defaults:Filters={keyword:"",traceId:""};
export function BackendLogsPage() {
 useEffect(()=>{
  let closed:HTMLDetailsElement[]=[];
  const before=()=>{closed=Array.from(document.querySelectorAll<HTMLDetailsElement>("details:not([open])"));closed.forEach(node=>node.open=true);};
  const after=()=>{closed.forEach(node=>node.open=false);closed=[];};
  window.addEventListener("beforeprint",before);window.addEventListener("afterprint",after);
  return ()=>{window.removeEventListener("beforeprint",before);window.removeEventListener("afterprint",after);};
 },[]);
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
  setEntries([]);setInfo(undefined);setError("");setUpdated(undefined);
  async function read() {
   setBusy(true);
   try {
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
   finally { if(active) {setBusy(false);timer=setTimeout(tick,3000);} }
  }
  function tick() {
   if(!active)return;
   if(autoRef.current && document.visibilityState==="visible") void read();
   else timer=setTimeout(tick,3000);
  }
  void read();
  return ()=>{active=false;clearTimeout(timer);};
 },[filters,version]);
 function download() {
  const lines=entries.map(e=>`${new Date(e.time).toISOString()} ${e.level} [${e.traceId||"-"}] ${e.logger}\n${e.message}${e.http?"\n"+JSON.stringify(e.http,null,2):""}`).join("\n\n");
  const url=URL.createObjectURL(new Blob([lines],{type:"text/plain;charset=utf-8"}));
  const a=document.createElement("a");a.href=url;a.download=`backend-logs-${new Date().toISOString().replaceAll(":","-")}.txt`;a.click();setTimeout(()=>URL.revokeObjectURL(url),1000);
 }
 return <main className="min-h-screen bg-slate-50 px-4 py-8 text-slate-800 sm:px-8 print:bg-white print:p-0"><div className="mx-auto max-w-7xl space-y-5">
  <header className="flex flex-wrap items-start justify-between gap-3"><div><h1 className="text-3xl font-semibold">后端日志</h1><p className="mt-2 text-sm text-slate-500">当前企业 · 已验证请求的应用日志</p></div><Button className="print:hidden" onClick={()=>window.location.assign("/profile/maintenance")}>返回数据维护</Button></header>
  <div className="rounded-xl border border-blue-100 bg-blue-50 p-4 text-sm leading-6 text-blue-900">展示当前后端实例最近 {info?.retentionMinutes??30} 分钟内的应用日志，日志缓存有数量上限，重启后清空。包含已归属本企业的管理、学员请求及视频播放日志；不包含服务器启动、历史日志文件及未归属企业的后台任务。请求详情包含查询参数、请求头、请求体、响应头及 JSON 返回正文；密码、凭证与个人联系方式脱敏，非 JSON 正文和超过 32 KiB 的正文不展示。多实例部署只能看到本次请求所连实例的记录。</div>
  <form className="grid gap-3 rounded-xl border border-slate-200 bg-white p-4 sm:grid-cols-[140px_1fr_1fr_auto] print:hidden" onSubmit={e=>{e.preventDefault();setFilters({...draft,keyword:draft.keyword.trim(),traceId:draft.traceId.trim()});}}>
   <div><label className="mb-1 block text-sm">级别</label><Select aria-label="日志级别" style={{width:"100%"}} showClear placeholder="全部级别" value={draft.level} optionList={["INFO","WARN","ERROR"].map(value=>({value,label:value}))} onChange={value=>setDraft({...draft,level:typeof value==="string"?value:undefined})}/></div>
   <div><label htmlFor="log-keyword" className="mb-1 block text-sm">关键词</label><Input id="log-keyword" value={draft.keyword} maxLength={160} placeholder="错误内容、视频事件、类名" onChange={keyword=>setDraft({...draft,keyword})}/></div>
   <div><label htmlFor="log-trace" className="mb-1 block text-sm">traceId</label><Input id="log-trace" value={draft.traceId} maxLength={160} placeholder="完整请求追踪编号" onChange={traceId=>setDraft({...draft,traceId})}/></div>
   <div className="flex items-end gap-2"><Button htmlType="submit" theme="solid">查询</Button><Button onClick={()=>{setDraft(defaults);setFilters({...defaults});}}>重置</Button></div>
  </form>
  <div className="flex flex-wrap items-center justify-between gap-3"><p className="text-sm text-slate-500">当前显示 {entries.length} 条（最多 1000 条）{updated?` · 更新于 ${new Date(updated).toLocaleTimeString()}`:""}{info?.hasMore?" · 后续刷新继续加载":""}</p><div className="flex flex-wrap gap-2 print:hidden">
   <Button onClick={()=>{autoRef.current=!autoRef.current;setAuto(autoRef.current);}}>{auto?"暂停自动刷新":"开启自动刷新"}</Button>
   <Button loading={busy} onClick={()=>setVersion(v=>v+1)}>刷新最近日志</Button>
   <Button disabled={!entries.length} onClick={()=>setEntries([])}>清空显示</Button>
   <Button disabled={!entries.length} onClick={download}>下载 TXT</Button>
   <Button disabled={!entries.length} onClick={()=>window.print()}>打印</Button>
  </div></div>
  {error&&<div role="alert" className="rounded-xl bg-red-50 p-4 text-sm text-red-700">{error}。可手动刷新重试。</div>}
  <section aria-label="日志内容" tabIndex={0} className="max-h-[65vh] overflow-y-auto overscroll-contain [scrollbar-gutter:stable] rounded-xl border border-slate-200 bg-slate-950 text-slate-200 print:max-h-none print:overflow-visible print:border-0 print:bg-white print:text-black">
   {!entries.length?<p className="p-8 text-center text-sm text-slate-400">{busy?"正在读取日志…":"暂无符合条件的日志。可在另一个页面执行操作后刷新。"}</p>:<ol className="divide-y divide-slate-800 print:divide-slate-200">{entries.map(e=><li key={e.id} className="p-4 print:break-inside-avoid"><div className="flex flex-wrap gap-x-3 gap-y-1 font-mono text-xs"><time>{new Date(e.time).toLocaleString()}</time><span className={e.level==="ERROR"?"text-red-400":e.level==="WARN"?"text-amber-300":"text-sky-300"}>{e.level}</span><span className="break-all">{e.logger}</span>{e.traceId&&<span className="break-all text-slate-400">traceId={e.traceId}</span>}</div><pre className="mt-2 whitespace-pre-wrap break-all font-mono text-sm leading-6">{e.message}</pre>{e.http&&<details className="mt-3 rounded border border-slate-700 p-3"><summary className="cursor-pointer text-sm text-sky-300">请求与返回详情 · {e.http.status} · {e.http.durationMs} ms · {e.http.responseBytes} 字节</summary><div className="mt-3 space-y-4">{[
    ["查询参数",e.http.query||"无"],["请求头",e.http.requestHeaders],["请求体",e.http.requestBody],
    ["响应头",e.http.responseHeaders],["返回正文",e.http.responseBody],...(e.http.failure?[["异常类型",e.http.failure]]:[])
   ].map(([label,value])=><div key={label}><h3 className="text-sm font-semibold text-slate-400">{label}</h3><pre className="mt-1 max-h-96 overflow-auto whitespace-pre-wrap break-all font-mono text-xs leading-5 print:max-h-none">{value}</pre></div>)}</div></details>}</li>)}</ol>}
  </section><p className="text-xs text-slate-500">自动刷新间隔 3 秒，切到后台标签页会暂停轮询。“清空显示”只清空当前页面，不删除服务器日志。下载与打印仅包含当前页面记录。</p>
 </div></main>;
}
