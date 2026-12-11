import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import {createRequire} from 'node:module';
import {createProgressQueue} from '../features/trainings/progress-queue.ts';
import { mayLeaveLearning } from '../features/trainings/progress-navigation.ts';
import * as interruption from '../features/trainings/progress-interruption.ts';
import * as progress from '../features/trainings/video-progress.ts';
const require=createRequire(import.meta.url);
const ts=require('typescript');
const code=ts.transpileModule(fs.readFileSync(new URL('../features/trainings/components/ExamTrainingVideos.tsx',import.meta.url),'utf8'),{compilerOptions:{jsx:ts.JsxEmit.ReactJSX,module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText;

// Exercise the actual component effects with deterministic media events and network
// responses. No production learner records or real playback are changed.
async function harness(options={}) {
 const entryId=Number(options.examId??6);
 const expectedPath=entryId<0?`/public/courses/${-entryId}/learning`:`/public/exams/${entryId}/learning`;
 const identity={name:"测试学员",phone:"13000000000"};
 let saver;
 let now=0,cursor=0,tree,request=0;const slots=[],effects=[],writes=[],updates=[],toasts=[];
 class Media extends EventTarget {
  currentTime=0;duration=100;readyState=1;paused=true;ended=false;seeking=false;playbackRate=1;
  pause(){if(!this.paused){this.paused=true;this.dispatchEvent(new Event('pause'));}}
  async play(){if(options.mayPlay && !options.mayPlay())throw Error("NotAllowedError");this.paused=false;this.dispatchEvent(new Event('play'));this.dispatchEvent(new Event('playing'));}
 }
 const media=new Media(),doc=new EventTarget(),win=new EventTarget();doc.visibilityState='visible';
 let ticket=0, renderedSrc;
 const jsx=(type,props)=>{if(type==='VideoPlayer'){
   if(options.reviewTrainingId && props.src!==renderedSrc){media.currentTime=0;media.readyState=0;media.paused=true;}
   renderedSrc=props.src;props.ref.current=media;
 }return {type,props};};
 const react={useState(value){const i=cursor++;slots[i]??={value};return [slots[i].value,v=>{slots[i].value=typeof v==='function'?v(slots[i].value):v;}];},useRef(value){const i=cursor++;slots[i]??={current:value};return slots[i];},useEffect(fn,deps){const i=cursor++;const prev=slots[i];if(!prev||deps.some((d,j)=>d!==prev.deps[j])){effects.push(()=>{prev?.cleanup?.();slots[i]={deps,cleanup:fn()};});}}};
 const mocks={react,'../progress-interruption':interruption,'../player-error':{createPlaybackReporter:()=>options.onDiagnostic??(()=>{}),reportPlayerError:options.report??(async()=>{}),reportPlayerStall:options.reportStall??(async()=>{})},'react/jsx-runtime':{jsx,jsxs:jsx},'next/navigation':{useRouter:()=>({push(path){options.onNavigate?.(path);}})},'@/lib/duration':{formatDuration:String},'@/features/auth/learner-session':{confirmLearner:async()=>{}},'../progress-navigation':{mayLeaveLearning:(_save,confirm,notify)=>mayLeaveLearning(()=>saver?.(),confirm,notify),registerProgressSaver:fn=>{saver=fn;return ()=>{saver=undefined;};},flushActiveProgress:async()=>{await saver?.();}},'../progress-queue':{createProgressQueue},'../video-progress':{...progress,retryVideoSave:(send,o)=>progress.retryVideoSave(send,{...o,wait:async()=>{}})},'../progress-transport':{nextProgressRequestId:()=>String(++request),saveLearningProgress:async(path,p)=>{writes.push(p);return options.send?options.send(p):{positionSeconds:p.position,completed:p.completed};}},'../video-playback':{videoPlaybackUrl:options.playbackUrl??(async()=>`video-${++ticket}`)},'@/lib/api/client':{apiClient:{post:async(path,body)=>{assert.deepEqual(body,identity);assert.equal(path,expectedPath);return {token:'token',videos:(await options.directory?.())??[{id:1,title:'one',positionSeconds:20,completed:false}],trainings:[]};}}}};
 const semi=new Proxy({Layout:{Content:'Content'},Typography:{Title:'Title'},Toast:{error:m=>toasts.push(m),warning:m=>toasts.push(m),info:m=>toasts.push(m)}},{get:(o,k)=>o[k]??k});
 const componentModule={exports:{}};
 new Function('require','module','exports','performance','document','window',code)(id=>id==='@douyinfe/semi-ui'?semi:id==='@douyinfe/semi-icons'?new Proxy({},{get:(_,k)=>k}):mocks[id]??(()=>{throw Error(id);})(),componentModule,componentModule.exports,{now:()=>now},doc,win);
 const session=options.reviewTrainingId?{}:await componentModule.exports.loadExamLearning(options.examId??'6',' '+identity.name,identity.phone+' ');
 const props={onDirectoryChange:options.onDirectoryChange,reviewTrainingId:options.reviewTrainingId,examId:options.examId??'6',data:{...session,token:'token',videos:[{id:1,title:'one',positionSeconds:10,completed:false},{id:2,title:'two',positionSeconds:0,completed:false}],trainings:[]},onProgress:v=>updates.push(v),onBack(){},onContinue(){},starting:false};
 const settle=async()=>{for(let i=0;i<30;i++)await Promise.resolve();};
 const render=async()=>{cursor=0;tree=componentModule.exports.ExamTrainingVideos(props);while(effects.length)effects.shift()();await settle();};
 const text=n=>n==null||typeof n==='boolean'?'':Array.isArray(n)?n.map(text).join(''):typeof n==='object'?(text(n.props?.description)+text(n.props?.children)):String(n);
 const find=(n,label)=>{if(!n||typeof n!=='object')return; if(Array.isArray(n)){for(const x of n){const r=find(x,label);if(r)return r;}}else{if(n.type==='Button'&&text(n)===label)return n;return find(n.props?.children,label);}};
 await render();await render();await render();
 return {media,writes,updates,toasts,doc,settle,render,flush:()=>saver(),time(t){now=t;},async click(label){await render();const b=find(tree,label);assert.ok(b,`button ${label}`);assert.ok(!b.props.disabled);await b.props.onClick();await settle();await render();await render();},dispose(){for(const slot of slots)slot?.cleanup?.();},text:()=>text(tree)};
}

test('actual player credits a delayed event and only completes after acknowledgement',async()=>{
 const h=await harness();await h.media.play();await h.settle();h.time(4000);h.media.currentTime=14;h.media.dispatchEvent(new Event('timeupdate'));await h.settle();assert.equal(h.writes.at(-1).position,14);
 h.time(90000);h.media.currentTime=100;h.media.ended=true;h.media.dispatchEvent(new Event('ended'));await h.settle();assert.equal(h.updates.at(-1).completed,true);h.dispose();
});
test('permanent validation error pauses, then explicit synchronization escapes old batch',async()=>{
 const diagnostics=[];let fail=false;const h=await harness({onDiagnostic:event=>diagnostics.push(event),send:async p=>{if(fail)throw Object.assign(Error('invalid'),{status:400});return {positionSeconds:p.position,completed:false};}});
 await h.media.play();await h.settle();fail=true;h.time(4000);h.media.currentTime=14;h.media.dispatchEvent(new Event('timeupdate'));await h.settle();assert.equal(h.media.paused,true);
 assert.ok(diagnostics.includes('PROGRESS_SAVE_BLOCKED'));
 fail=false;await h.click('重新同步进度');assert.equal(h.media.currentTime,20);await h.media.play();await h.settle();h.time(8000);h.media.currentTime=24;h.media.dispatchEvent(new Event('timeupdate'));await h.settle();assert.equal(h.writes.at(-1).position,24);h.dispose();
});
test('metadata reload restores latest confirmed position, background pause offers resume',async()=>{
 const h=await harness({examId:'-7'});await h.media.play();await h.settle();h.time(4000);h.media.currentTime=14;h.media.dispatchEvent(new Event('timeupdate'));await h.settle();
 h.media.currentTime=0;h.media.dispatchEvent(new Event('loadedmetadata'));assert.equal(h.media.currentTime,14);
 h.doc.visibilityState='hidden';h.doc.dispatchEvent(new Event('visibilitychange'));await h.render();assert.equal(h.media.paused,true);assert.doesNotMatch(h.text(),/页面进入后台/);assert.equal(h.toasts.length,0);h.doc.visibilityState='visible';h.doc.dispatchEvent(new Event('visibilitychange'));assert.match(h.toasts.at(-1),/页面进入后台/);await h.click('继续播放');assert.equal(h.media.paused,false);h.dispose();
});
test('transient save failure recovers without pausing playback',async()=>{
 let failures=0;const h=await harness({send:async p=>{if(p.position>10&&failures++<2)throw new TypeError('offline');return {positionSeconds:p.position,completed:false};}});
 await h.media.play();await h.settle();h.time(4000);h.media.currentTime=14;h.media.dispatchEvent(new Event('timeupdate'));await h.settle();assert.equal(h.media.paused,false);assert.equal(h.updates.at(-1).positionSeconds,14);assert.equal(new Set(h.writes.filter(p=>p.position===14).map(p=>p.requestId)).size,1);h.dispose();
});

test('late failure from an unmounted player cannot pause the next player',async()=>{
 let rejectSave;const h=await harness({send:p=>p.position>10?new Promise((_,reject)=>rejectSave=reject):Promise.resolve({positionSeconds:p.position,completed:false})});
 await h.media.play();await h.settle();h.time(4000);h.media.currentTime=14;h.media.dispatchEvent(new Event('timeupdate'));await h.settle();
 h.dispose();h.media.paused=false;rejectSave(Object.assign(Error('old failure'),{status:400}));await h.settle();assert.equal(h.media.paused,false);
});
test('persistent network failure pauses only after bounded retries',async()=>{
 let attempts=0;const h=await harness({send:async p=>{if(p.position>10){attempts++;throw new TypeError('offline');}return {positionSeconds:p.position,completed:false};}});
 await h.media.play();await h.settle();h.time(4000);h.media.currentTime=14;h.media.dispatchEvent(new Event('timeupdate'));await h.settle();assert.equal(attempts,3);assert.equal(h.media.paused,true);h.dispose();
});

test('completion stays pending until the server acknowledges it',async()=>{
 let resolveFinish;const h=await harness({send:p=>p.completed?new Promise(resolve=>resolveFinish=resolve):Promise.resolve({positionSeconds:p.position,completed:false})});
 await h.media.play();await h.settle();h.time(90000);h.media.currentTime=100;h.media.ended=true;h.media.dispatchEvent(new Event('ended'));await h.settle();await h.render();
 assert.equal(h.updates.at(-1).completed,false);assert.doesNotMatch(h.text(),/正在确认本节学习完成/);assert.match(h.toasts.at(-1),/正在确认本节学习完成/);
 resolveFinish({positionSeconds:100,completed:true});await h.settle();await h.render();assert.equal(h.updates.at(-1).completed,true);h.dispose();
});
test('actual seeking event blocks unseen content and completed state unlocks replay',async()=>{
 const h=await harness();await h.media.play();await h.settle();h.time(3000);h.media.currentTime=80;h.media.seeking=true;h.media.dispatchEvent(new Event('seeking'));assert.equal(h.media.currentTime,10);h.media.seeking=false;
 h.time(93000);h.media.currentTime=100;h.media.ended=true;h.media.dispatchEvent(new Event('ended'));await h.settle();assert.equal(h.updates.at(-1).completed,true);
 h.media.currentTime=40;h.media.dispatchEvent(new Event('seeking'));assert.equal(h.media.currentTime,40);h.dispose();
});

test('save failure is toasted once while recovery actions stay available',async()=>{
 let fail=false;const h=await harness({send:async p=>{if(fail)throw Object.assign(Error('invalid'),{status:400});return {positionSeconds:p.position,completed:false};}});
 await h.media.play();await h.settle();fail=true;h.time(4000);h.media.currentTime=14;h.media.dispatchEvent(new Event('timeupdate'));await h.settle();await h.render();await h.render();
 assert.equal(h.toasts.length,1);assert.match(h.toasts[0],/invalid/);assert.doesNotMatch(h.text(),/invalid/);assert.match(h.text(),/重新同步进度/);h.dispose();
});

test('resume waits for server synchronization before playback so slow refresh cannot consume playback budget',async()=>{
 let release,hold=false;
 const h=await harness({send:async p=>{if(hold)await new Promise(r=>release=r);return {positionSeconds:p.position,completed:false};}});
 hold=true;
 await h.media.play();await h.settle();
 assert.equal(h.media.paused,true);
 h.time(10000);hold=false;release();await h.settle();await h.settle();
 assert.equal(h.media.paused,false);
 h.time(12000);h.media.currentTime=12;h.media.dispatchEvent(new Event('timeupdate'));await h.settle();
 assert.equal(h.writes.at(-1).position,12);h.dispose();
});

test('backgrounding while synchronization is pending never auto-resumes playback',async()=>{
 let release,hold=false;
 const h=await harness({send:async p=>{if(hold)await new Promise(r=>release=r);return {positionSeconds:p.position,completed:false};}});
 hold=true;await h.media.play();await h.settle();
 h.doc.visibilityState='hidden';h.doc.dispatchEvent(new Event('visibilitychange'));
 hold=false;release();await h.settle();assert.equal(h.media.paused,true);
 await h.render();h.doc.visibilityState='visible';h.doc.dispatchEvent(new Event('visibilitychange'));
 assert.match(h.toasts.at(-1),/后台/);await h.click('继续播放');assert.equal(h.media.paused,false);h.dispose();
});

test('disposing a player during synchronization never restarts its old video',async()=>{
 let release,hold=false;
 const h=await harness({send:async p=>{if(hold)await new Promise(r=>release=r);return {positionSeconds:p.position,completed:false};}});
 hold=true;await h.media.play();await h.settle();assert.equal(h.media.paused,true);
 h.dispose();hold=false;release();await h.settle();assert.equal(h.media.paused,true);
});

test('review: a manual retry after autoplay rejection should actually resume',async()=>{
 let gesture=false;const h=await harness({mayPlay:()=>gesture});
 gesture=true;await h.media.play();gesture=false;await h.settle();await h.render();
 assert.equal(h.media.paused,true);
 assert.match(h.toasts.at(-1),/点击继续播放/);
 gesture=true;await h.media.play();gesture=false;await h.settle();
 assert.equal(h.media.paused,false,'The second genuine user click must not be paused for another async play');
 h.dispose();
});

test('repeated media errors report once and do not change progress',async()=>{
 const reports=[];
 const h=await harness({report:async(src,media)=>reports.push([src,media.error.code])});
 const count=h.writes.length;
 h.media.error={code:2};
 h.media.dispatchEvent(new Event('error'));
 h.media.dispatchEvent(new Event('error'));
 await h.settle();
 assert.equal(reports.length,1);
 assert.equal(reports[0][1],2);
 assert.equal(h.writes.length,count);
 h.dispose();
});

for(const examId of ['6','-8']) test(`learner can reload a buffering video with the confirmed identity and resume (entry ${examId})`,async()=>{
 const h=await harness({examId});
 assert.doesNotMatch(h.text(), /重新加载视频/);
 h.media.dispatchEvent(new Event('error'));
 await h.click('重新加载视频');
 await h.render();
 assert.equal(h.media.currentTime,20);
 assert.equal(h.updates.at(-1).completed,false);
 h.dispose();
});

test('stalled while paused clears the stale badge without triggering reload',async()=>{
 const stalls=[];
 const h=await harness({reportStall:async(src)=>stalls.push(src)});
 let canplayCount=0;
 h.media.readyState=2;
 h.media.addEventListener('canplay',()=>{canplayCount++;});
 h.media.dispatchEvent(new Event('stalled'));
 await h.settle();
 assert.equal(canplayCount,1);
 assert.equal(stalls.length,0);
 h.dispose();
});

test('persistent stall while playing reports once and auto-reloads from saved position',async(t)=>{
 t.mock.timers.enable({apis:['setTimeout']});
 const stalls=[];
 const h=await harness({reportStall:async(src,media)=>stalls.push([src,media.currentTime])});
 await h.media.play();await h.settle();
 h.media.dispatchEvent(new Event('stalled'));
 t.mock.timers.tick(10_000);
 await h.settle();await h.render();await h.render();
 assert.equal(stalls.length,1);
 assert.equal(h.media.currentTime,20);
 assert.match(h.toasts.at(-1),/正在自动重新加载/);
 h.dispose();
});

test('buffered frames after stalled advance learning progress without another playing event',async()=>{
 const h=await harness();
 try {
  await h.media.play();await h.settle();
  h.time(2000);h.media.currentTime=12;h.media.dispatchEvent(new Event('timeupdate'));await h.settle();
  h.media.dispatchEvent(new Event('stalled'));
  h.time(6000);h.media.currentTime=16;h.media.dispatchEvent(new Event('timeupdate'));await h.settle();
  assert.equal(h.writes.at(-1).position,16);
 } finally {h.dispose();}
});

for(const automatic of [false,true]) {
 test(`review restores position after ${automatic?'automatic':'manual'} reload without writing learning progress`,async(t)=>{
  t.mock.timers.enable({apis:['setTimeout']});
  const h=await harness({reviewTrainingId:'8'});
  try {
   h.media.readyState=2;h.media.currentTime=74.5;
   if(automatic){
    await h.media.play();h.media.dispatchEvent(new Event('waiting'));t.mock.timers.tick(10_000);
    await h.settle();await h.render();await h.render();await h.render();
   }else {h.media.dispatchEvent(new Event('error'));await h.click('重新加载视频');}
   assert.equal(h.media.readyState,0);
   h.media.readyState=1;h.media.dispatchEvent(new Event('loadedmetadata'));
   assert.equal(h.media.currentTime,74.5);
   await h.click('2. two');
   h.media.readyState=1;h.media.dispatchEvent(new Event('loadedmetadata'));
   assert.equal(h.media.currentTime,0);
   assert.deepEqual(h.writes,[]);assert.deepEqual(h.updates,[]);
  }finally{h.dispose();}
 });
}

test('play after a blocked save reloads and resumes from the server position', async () => {
  let fail = false;
  const h = await harness({ examId: '-9', send: async p => {
    if (fail && p.position === 14) throw Object.assign(Error('invalid'), { status: 400 });
    return { positionSeconds: p.position, completed: false };
  } });
  try {
    await h.media.play(); await h.settle();
    fail = true;
    h.time(4000); h.media.currentTime = 14;
    h.media.dispatchEvent(new Event('timeupdate')); await h.settle();
    assert.equal(h.media.paused, true);
    await h.media.play(); await h.settle();
    await h.render(); await h.render(); await h.render();
    assert.equal(h.media.currentTime, 20);
    assert.equal(h.media.paused, false);
    assert.equal(h.updates.at(-1).completed, false);
  } finally { h.dispose(); }
});

for (const background of [false, true]) test(`play retries the failed batch before reload (background switch: ${background})`, async () => {
  let fail = false, release;
  const h = await harness({ send: async p => {
    if (fail) throw Object.assign(Error('offline'), {status: 400});
    if (p.position === 14) await new Promise(resolve => { release = resolve; });
    return {positionSeconds: p.position, completed: false};
  }});
  try {
    await h.media.play(); await h.settle();
    fail = true; h.time(4000); h.media.currentTime = 14;
    h.media.dispatchEvent(new Event('timeupdate')); await h.settle();
    const batch = h.writes.at(-1);
    fail = false; await h.media.play(); await h.settle();
    assert.equal(h.writes.at(-1).requestId, batch.requestId);
    if (background) for (const state of ['hidden', 'visible']) {
      h.doc.visibilityState = state; h.doc.dispatchEvent(new Event('visibilitychange'));
    }
    // The queue can also send the zero-advance playback refresh after the retry.
    for (let i = 0; i < 2; i++) { release(); await h.settle(); }
    await h.render(); await h.render();
    assert.equal(h.media.currentTime, 14);
    assert.equal(h.media.paused, background);
    assert.doesNotMatch(h.text(), /重新加载视频/);
  } finally { h.dispose(); }
});

test('missing playback URL leaves a reload button until the video loads', async () => {
  let available = false;
  const h = await harness({ playbackUrl: async () => {
    if (!available) throw Error('视频地址暂不可用');
    return 'recovered-video';
  } });
  try {
    assert.match(h.text(), /重新加载视频/);
    available = true;
    await h.click('重新加载视频'); await h.render();
    assert.doesNotMatch(h.text(), /重新加载视频/);
    assert.equal(h.media.currentTime, 10);
  } finally { h.dispose(); }
});

test('return controls allow leaving only after the directory confirms the video was removed',async()=>{
 let missing=false, reject=false, destination, directory;
 const h=await harness({
   directory:()=>missing?[]:[{id:1,positionSeconds:10,completed:false}],
   onDirectoryChange:fresh=>{directory=fresh;},
   send:async p=>{if(reject)throw Object.assign(Error('video or token invalid'),{status:404});return {positionSeconds:p.position,completed:false};},
   onNavigate:path=>{destination=path;},
 });
 await h.media.play();await h.settle();reject=true;
 h.time(4000);h.media.currentTime=14;h.media.dispatchEvent(new Event('timeupdate'));await h.settle();
 await assert.rejects(h.flush(),/video or token invalid/);
 assert.equal(directory,undefined);
 missing=true;
 await h.flush();
 assert.deepEqual(directory.videos,[]);
 assert.equal(directory.token,'token');
 await h.click('返回个人中心');
 assert.equal(destination,'/learner');
 assert.ok(h.updates.every(v=>!v.completed));
 h.dispose();
});

test('training ending mid-video allows return without confirming the unsaved interval', async () => {
  let destination;
  const h = await harness({
    send: async p => {
      if (p.position > 10) throw Object.assign(Error('培训已结束，不能继续学习或考试'), {status: 400});
      return {positionSeconds: p.position, completed: false};
    },
    onNavigate: path => { destination = path; },
  });
  try {
    await h.media.play(); await h.settle();
    h.time(4000); h.media.currentTime = 14; h.media.dispatchEvent(new Event('timeupdate')); await h.settle();
    await h.click('返回个人中心');
    assert.equal(destination, '/learner');
    assert.ok(h.toasts.some(message => message.includes('最后一次保存')));
    assert.ok(h.updates.every(v => v.positionSeconds <= 10 && !v.completed));
  } finally { h.dispose(); }
});

test('leaving during player synchronization waits for the directory result', async () => {
  let resolveDirectory;
  let syncing = false;
  const h = await harness({
    directory: () => syncing ? new Promise(resolve => {resolveDirectory=resolve;}) : undefined,
    send: async p => {
      if(p.position>10) throw Object.assign(Error('需同步'),{status:400});
      return {positionSeconds:p.position,completed:false};
    },
  });
  try {
    await h.media.play(); await h.settle();
    h.time(4000); h.media.currentTime=14; h.media.dispatchEvent(new Event('timeupdate')); await h.settle();
    syncing=true;
    await h.click('重新同步进度');
    let left=false;
    const leaving=h.flush().then(()=>{left=true;});
    await h.settle(); assert.equal(left,false);
    resolveDirectory([{id:1,title:'one',positionSeconds:10,completed:false}]);
    await leaving; assert.equal(left,true);
  } finally {h.dispose();}
});
