"use client";
import { formatDuration } from "@/lib/duration";
import { useEffect, useRef, useState } from "react";
import { Banner, Button, Image, Space, Spin, Tag, Tooltip, Toast } from "@douyinfe/semi-ui";
import { IconMinus, IconPlus, IconExpand } from "@douyinfe/semi-icons";
import { apiClient } from "@/lib/api/client";
import { learningBase, ExamTrainingVideos, type ExamLearning } from "./ExamTrainingVideos";
import { trainingCategories } from "../api";
import { flushActiveProgress, mayLeaveLearning, registerProgressSaver } from "../progress-navigation";
import { progressInterruption } from "../progress-interruption";
import { createProgressQueue } from "../progress-queue";
import { saveLearningProgress } from "../progress-transport";
import type { Material } from "./TrainingMaterials";
type Props={onDirectoryChange?:(data:ExamLearning)=>void;reviewTrainingId?:string;examId:string;data:ExamLearning;onBack:()=>void;onContinue:()=>void;starting:boolean;continueLabel?:string;onMaterialProgress?:(material:Material)=>void};
export function ExamTrainingMaterials(props:Props){
 const flushProgress=useRef<(leaving?:boolean)=>Promise<void>>(async()=>{});
 const [saving,setSaving]=useState(false);
 const navigate=async(action:()=>void,exit=false)=>{if(saving)return;setSaving(true);try{if(exit){if(!await mayLeaveLearning(()=>flushProgress.current(true),undefined,m=>Toast.warning(m)))return;}else await flushProgress.current(true);action();}catch(e){Toast.error(e instanceof Error?e.message:"进度保存失败，请重试后离开");}finally{setSaving(false);}};
 const viewer=useRef<HTMLDivElement>(null);
 const [zoom,setZoom]=useState(100);
 const [previewVisible,setPreviewVisible]=useState(false);
 useEffect(()=>setPreviewVisible(false),[props.examId]);
 const {onMaterialProgress}=props;
 const [videoDone,setVideoDone]=useState(props.data.videos.every(v=>v.completed || v.optional));
 const [showOptional,setShowOptional]=useState(false);
 const [optionalVideos,setOptionalVideos]=useState(()=>props.data.videos.filter(video=>video.optional));
 const [materials,setMaterials]=useState<Material[]>(props.data.materials||[]);
 const [selected,setSelected]=useState(materials.find(m=>!m.completed)?.id??materials[0]?.id);
 const material=materials.find(m=>m.id===selected);
 const [page,setPage]=useState(material?.pages.find(p=>!p.completed)?.pageNumber??1);
 const [url,setUrl]=useState(""),[error,setError]=useState(""),[retry,setRetry]=useState(0),[paused,setPaused]=useState(false);
 useEffect(()=>{if(material)onMaterialProgress?.(material);},[material,onMaterialProgress]);
 const [canRetrySave,setCanRetrySave]=useState(false);
 const [liveSeconds,setLiveSeconds]=useState(0);
 const active=material?.pages[page-1];const done=materials.every(m=>m.pages.every(p=>p.completed));const lastActivity=useRef(0);
 const activePageRef=useRef(active);activePageRef.current=active;
 useEffect(()=>{
  if(!videoDone||!selected||showOptional)return;
  let alive=true,objectUrl="",heartbeatToken:string|undefined,last=performance.now();
  let timer:ReturnType<typeof setInterval>|undefined,previewRetry:ReturnType<typeof setTimeout>|undefined;
  let saved=activePageRef.current?.studiedSeconds||0,unconfirmed=0,complete=false,initialized=false,blocked=false,suspended=false,resumeBaseline=false;
  let retired=false;
  let wasActive=!document.hidden;
  const required=activePageRef.current?.requiredSeconds||1;
  setLiveSeconds(saved);
  const controller=new AbortController();setCanRetrySave(false);setUrl("");setPreviewVisible(false);setError("");setPaused(false);lastActivity.current=Date.now();
  const base=props.reviewTrainingId ? `/learner/trainings/${props.reviewTrainingId}/review/materials/${selected}/pages/${page}` : `${learningBase(props.examId)}/materials/${selected}/pages/${page}`;
  type Result={heartbeatToken:string;studiedSeconds:number;completed:boolean};
  const queue=createProgressQueue({
   snapshot:()=>!initialized?{token:props.data.token,heartbeatToken,seconds:0}:unconfirmed>0.001&&!complete?{token:props.data.token,heartbeatToken,seconds:Math.min(unconfirmed,15)}:resumeBaseline?{token:props.data.token,heartbeatToken,seconds:0}:null,
   send:(payload)=>saveLearningProgress<Result>(`${base}/progress`,payload),
   acknowledge:(payload,p)=>{heartbeatToken=p.heartbeatToken;initialized=true;if(payload.seconds===0)resumeBaseline=false;saved=p.studiedSeconds;unconfirmed=Math.max(0,unconfirmed-payload.seconds);complete=p.completed;
    if(alive){setLiveSeconds(Math.min(required,saved+unconfirmed));setMaterials(ms=>ms.map(m=>m.id===selected?{...m,pages:m.pages.map(x=>x.pageNumber===page?{...x,...p}:x)}:m));}
   },
  });
  const collect=()=>{
   const now=performance.now(),elapsed=(now-last)/1000;last=now;
   if(initialized&&!resumeBaseline&&wasActive&&!blocked&&!suspended&&!complete&&elapsed<=1)unconfirmed+=elapsed;
   wasActive=!document.hidden&&Date.now()-lastActivity.current<=180000;
   if(alive){setPaused(!wasActive);setLiveSeconds(Math.min(required,saved+unconfirmed));}
  };
  const checkPageError=(error:unknown)=>{
   const identity=props.data.learnerIdentity;
   return progressInterruption(error,"page",identity && (async()=>{
    const directory=await apiClient.post<ExamLearning>(learningBase(props.examId),identity);
    if(!Array.isArray(directory.materials))throw error;
    const present=directory.materials.some(m=>m.id===selected && m.pages.some(p=>p.pageNumber===page));
    if(!present&&alive)props.onDirectoryChange?.({...directory,learnerIdentity:identity});
    return present;
   }));
  };
  const flush=async(leaving=false)=>{
   if(props.reviewTrainingId||retired)return;
   collect();if(leaving)suspended=true;
   try{await queue.flush();if(resumeBaseline&&!complete)await queue.flush();blocked=false;last=performance.now();if(alive)setError("");}
   catch(e){
    blocked=true;
    let failure=e;
    const reason=await checkPageError(e).catch(lookupError=>{failure=lookupError;return undefined;});
    if(reason){
     if(alive&&!retired){setCanRetrySave(false);setError(reason);setLiveSeconds(saved);setPreviewVisible(false);Toast.warning(reason);}
     retired=true;suspended=true;return;
    }
    suspended=false;if(alive){setCanRetrySave(true);setError(failure instanceof Error?failure.message:"进度保存失败，请重试");setLiveSeconds(saved);}throw failure;}
  };
  // Before the image opens there is no learning interval to save.
  let ready=false;
  const flushReady=async(leaving=false)=>{if(ready)await flush(leaving);};
  flushProgress.current=flushReady;
  const unregister=registerProgressSaver(flushReady);
  async function loadPage() {
   const options = {responseType:"blob" as const, signal:controller.signal, timeout:120000};
   const params = props.reviewTrainingId ? undefined : {token:props.data.token};
   let blob = await apiClient.get<Blob>(base, params && {...params, direct:true}, options);
   if (blob.type.includes("application/json")) {
    const {url: signedUrl} = await blob.text().then(JSON.parse);
    const image = new window.Image();
    image.referrerPolicy = "no-referrer";
    image.src = signedUrl;
    try {
     await image.decode();
     return signedUrl as string;
    } catch {
     if (controller.signal.aborted) return "";
     blob = await apiClient.get<Blob>(base, params, options);
    }
   }
   if (!alive) return "";
   objectUrl = URL.createObjectURL(blob);
   return objectUrl;
  }
  loadPage().then(async pageUrl=>{
   if(!alive)return;setUrl(pageUrl);if(props.reviewTrainingId)return;ready=true;
   if(alive)timer=setInterval(()=>{
    if(retired)return;
    collect();
    const interval=Math.min(5,Math.max(0.5,required-saved));
    if(!queue.pending()&&!blocked&&!suspended&&!complete&&unconfirmed>=interval)void flush().catch(()=>{});
   },100);
   await flush();last=performance.now();
  }).catch(async e=>{
   if(!alive||retired)return;
   let message=e.message;
   if(!ready&&!props.reviewTrainingId){
    try { message=(await checkPageError(e))??message; }
    catch(lookupError){if(lookupError instanceof Error)message=lookupError.message;}
   }
   if(!alive)return;
   setError(message);
   if(e.code==="PREVIEW_PENDING")previewRetry=setTimeout(()=>setRetry(n=>n+1),5000);
  });
  const activity=()=>{if(retired)return;lastActivity.current=Date.now();if(!wasActive){last=performance.now();wasActive=!document.hidden;if(wasActive){resumeBaseline=true;void flushReady().catch(()=>{});}}setPaused(document.hidden);};
  const visibility=()=>{if(retired)return;collect();if(!document.hidden){suspended=false;resumeBaseline=true;}void flushReady().catch(()=>{});};
  const leave=()=>{void flushReady(true).catch(()=>{});};
  window.addEventListener("pagehide",leave);window.addEventListener("pointerdown",activity);window.addEventListener("keydown",activity);window.addEventListener("scroll",activity,true);document.addEventListener("visibilitychange",visibility);
  return()=>{unregister();leave();alive=false;controller.abort();if(flushProgress.current===flushReady)flushProgress.current=async()=>{};if(previewRetry)clearTimeout(previewRetry);if(timer)clearInterval(timer);if(objectUrl)URL.revokeObjectURL(objectUrl);window.removeEventListener("pagehide",leave);window.removeEventListener("pointerdown",activity);window.removeEventListener("keydown",activity);window.removeEventListener("scroll",activity,true);document.removeEventListener("visibilitychange",visibility);};

 },[props.examId,props.data.token,selected,page,videoDone,showOptional,retry,props.reviewTrainingId]);
 if(!videoDone)return <ExamTrainingVideos {...props} continueLabel={materials.length?"继续材料学习":Number(props.examId)<0?"完成培训学习":"开始考试"} onContinue={()=>{if(materials.length)setVideoDone(true);else props.onContinue();}}/>;
 const closeOptional=async()=>{
  try { await flushActiveProgress();setShowOptional(false); }
  catch(e) { Toast.error(e instanceof Error?e.message:"进度保存失败，请重试"); }
 };
 if(showOptional)return <ExamTrainingVideos {...props} data={{...props.data,videos:optionalVideos}} continueLabel="返回课程"
  onProgress={video=>setOptionalVideos(list=>list.map(item=>item.id===video.id?video:item))}
  onBack={()=>setShowOptional(false)} onContinue={()=>void closeOptional()} />;
 const optionalLink=optionalVideos.length>0 && <Button disabled={saving} onClick={()=>void navigate(()=>setShowOptional(true))}>查看选学视频（{optionalVideos.length}）</Button>;
 if(!materials.length)return <div className="h5-content">{optionalLink}<Button theme="solid" loading={props.starting} onClick={props.onContinue}>{props.continueLabel || (Number(props.examId)<0?"完成培训学习":"继续考试")}</Button></div>;
 return <div className="h5-content flex flex-col gap-4 pb-10"><h1 className="text-xl font-semibold">培训材料学习</h1>{optionalLink}
 <Space wrap>{props.data.trainings.map(t=><span key={t.id}>{t.name} <Tag>{trainingCategories.find(c=>c.value===t.category)?.label||"未分类"}</Tag> <Tag>{t.requirementType==="ELECTIVE"?"选修":"必修"}</Tag></span>)}</Space>
 <Space wrap>{materials.map(m=><Button key={m.id} theme={selected===m.id?"solid":"light"} disabled={saving||selected===m.id} onClick={()=>void navigate(()=>{setSelected(m.id);setPage(m.pages.find(p=>!p.completed)?.pageNumber??1);})}>{m.title}</Button>)}</Space><h2 className="break-words font-semibold">{material?.title}</h2>
 {props.reviewTrainingId ? <p>第 {page} / {material?.pageCount} 页 · 回看材料</p> : <><p>第 {page} / {material?.pageCount} 页 · {active?.completed?"本页已完成":liveSeconds>=(active?.requiredSeconds||1)?"正在确认阅读进度…":`本页还需阅读 ${formatDuration(Math.max(0,Math.ceil((active?.requiredSeconds||0)-liveSeconds)))}`}</p><div role="progressbar" aria-label="本页阅读进度" aria-valuemin={0} aria-valuemax={100} aria-valuenow={Math.min(100,Math.round(liveSeconds/(active?.requiredSeconds||1)*100))} className="h-1 overflow-hidden rounded-full bg-slate-100">
  <div key={`${selected}-${page}`} className="h-full w-full origin-left rounded-full bg-green-500" style={{transform:`scaleX(${Math.min(1,Math.max(0,liveSeconds/(active?.requiredSeconds||1)))})`,transition:paused||error?"none":"transform 100ms linear",willChange:"transform"}} />
 </div></>}
 <Space><Button disabled={!url||!!error} onClick={()=>setPreviewVisible(true)}>预览</Button><Tooltip content="缩小"><Button aria-label="缩小" icon={<IconMinus/>} disabled={zoom<=50} onClick={()=>setZoom(z=>z-25)}/></Tooltip><span>{zoom}%</span><Tooltip content="放大"><Button aria-label="放大" icon={<IconPlus/>} disabled={zoom>=200} onClick={()=>setZoom(z=>z+25)}/></Tooltip><Tooltip content="全屏阅读"><Button aria-label="全屏阅读" icon={<IconExpand/>} onClick={()=>{if(viewer.current?.requestFullscreen)void viewer.current.requestFullscreen().catch(()=>Toast.info("请使用缩放阅读"));else Toast.info("请使用缩放阅读");}}/></Tooltip></Space>
 {paused&&<Banner type="info" description="计时已暂停，点击页面继续阅读。"/>}{error?<Banner type="danger" description={error}>{canRetrySave&&<Button disabled={saving} onClick={()=>void flushProgress.current().catch(()=>{})}>重试保存</Button>}<Button disabled={saving} onClick={()=>void navigate(()=>setRetry(n=>n+1))}>重新加载</Button></Banner>:url?<div ref={viewer} className="overflow-auto rounded-lg border border-slate-200 bg-slate-100 p-3" style={{maxHeight:"72dvh"}}><div style={{width:`${zoom}%`,margin:"0 auto"}}><Image src={url} alt={`第${page}页`} width="100%" preview={{visible:previewVisible,onVisibleChange:setPreviewVisible,previewTitle:`${material?.title || "培训材料"} · 第 ${page} 页`,disableDownload:true,closeOnEsc:true,getPopupContainer:()=>viewer.current || document.body}}/></div></div>:<div className="flex min-h-48 flex-col items-center justify-center gap-3 rounded-lg border border-slate-200 bg-slate-100"><Spin size="large"/><p className="text-sm text-slate-500">加载材料…</p></div>}
 <div className="sticky bottom-0 z-10 flex flex-col gap-3 border-t border-slate-200 bg-white pt-3 pb-[max(12px,env(safe-area-inset-bottom))]"><Space><Button size="large" disabled={saving||page<=1} onClick={()=>void navigate(()=>setPage(p=>p-1))}>上一页</Button><Button size="large" disabled={saving||(!props.reviewTrainingId&&!active?.completed)||page===(material?.pageCount||0)} onClick={()=>void navigate(()=>setPage(p=>p+1))}>下一页</Button></Space>{!props.reviewTrainingId && <><p className="text-sm text-slate-500">阅读时自动计时，达到要求后解锁下一页。退出后可继续；{Number(props.examId)<0?"全部材料完成后可提交完成。":"全部材料完成后进入考试。"}</p>
 <Button block theme="solid" disabled={saving||!done||!!error} loading={props.starting||saving} onClick={()=>void navigate(props.onContinue)}>{props.continueLabel || (Number(props.examId)<0?"完成培训学习":"完成学习，继续考试")}</Button></>}<Button block theme="borderless" disabled={saving} onClick={()=>void navigate(props.onBack,true)}>返回</Button></div></div>;
}
