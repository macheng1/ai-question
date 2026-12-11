import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import ts from 'typescript';
import {progressInterruption} from '../features/trainings/progress-interruption.ts';
import {createProgressQueue} from '../features/trainings/progress-queue.ts';

const source = fs.readFileSync(new URL('../features/trainings/components/ExamTrainingMaterials.tsx', import.meta.url), 'utf8');
const {outputText} = ts.transpileModule(source, {compilerOptions:{jsx:ts.JsxEmit.ReactJSX,module:ts.ModuleKind.CommonJS}});
for(const removed of [true,false]) test(`initial page 404 checks the current directory (removed: ${removed})`, async()=>{
  const cleanups=[], replacements=[];
  const react={
    useState(initial){return [typeof initial==='function'?initial():initial,()=>{}];},
    useRef(value){return {current:value};},
    useEffect(fn){const cleanup=fn();if(cleanup)cleanups.push(cleanup);},
  };
  const identity={name:'测试学员',phone:'13000000000'};
  const old={id:7,title:'旧材料',pageCount:1,pages:[{pageNumber:1,requiredSeconds:60}]};
  const fresh={token:'token',videos:[],materials:[removed?{...old,id:8}:old],trainings:[]};
  let checks=0;
  const mocks={
    react,'react/jsx-runtime':{jsx:()=>null,jsxs:()=>null},'@/lib/duration':{formatDuration:String},
    '@douyinfe/semi-ui':{},'@douyinfe/semi-icons':{},'../api':{},
    './ExamTrainingVideos':{learningBase:()=>'/public/exams/3/learning'},
    '../progress-navigation':{registerProgressSaver:()=>()=>{}},'../progress-queue':{createProgressQueue},
    '../progress-interruption':{progressInterruption},'../progress-transport':{},
    '@/lib/api/client':{apiClient:{
      get:async()=>{throw Object.assign(Error('无此页'),{status:404});},
      post:async(path,body)=>{checks++;assert.equal(path,'/public/exams/3/learning');assert.deepEqual(body,identity);return fresh;},
    }},
  };
  const exports={};
  new Function('require','exports','window','document',outputText)(id=>mocks[id],exports,new EventTarget(),new EventTarget());
  try {
    exports.ExamTrainingMaterials({examId:'3',data:{...fresh,materials:[old],learnerIdentity:identity},onDirectoryChange:value=>replacements.push(value)});
    await new Promise(resolve=>setImmediate(resolve));
    assert.equal(checks,1);
    assert.deepEqual(replacements,removed?[{...fresh,learnerIdentity:identity}]:[]);
  } finally {for(const cleanup of cleanups)cleanup();}
});
