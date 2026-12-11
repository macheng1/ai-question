import assert from 'node:assert/strict';
import test from 'node:test';
import fs from 'node:fs';
import ts from 'typescript';

function load(file, mocks, win = {}) {
  const src = fs.readFileSync(new URL('../'+file, import.meta.url),'utf8');
  const {outputText} = ts.transpileModule(src,{compilerOptions:{module:ts.ModuleKind.CommonJS,jsx:ts.JsxEmit.ReactJSX}});
  const exports = {};
  new Function('require','exports','window',outputText)(id=>mocks[id]??{},exports,win);
  return exports;
}
function storage() {
  const map=new Map();
  return {getItem:key=>map.get(key)??null,setItem:(key,value)=>map.set(key,value),removeItem:key=>map.delete(key)};
}
test('two tabs retain independent login entries through eligibility checks',async()=>{
  const localStorage=storage();
  const mocks={'@/lib/api/client':{apiClient:{post:async()=>({token:{accessToken:'test'}})}},
    './store':{useLearnerStore:{getState:()=>({setSession(){}})}}};
  const tab=()=>load('features/auth/learner-session.ts',mocks,{localStorage,sessionStorage:storage()});
  const center=tab(),qr=tab();
  await center.loginLearnerCenter('学员','手机号');
  await qr.confirmLearner('TRAINING',9,'学员','手机号','/training/9');
  await center.confirmLearner('EXAM',2,'学员','手机号');
  await qr.confirmLearner('EXAM',2,'学员','手机号');
  assert.equal(center.learnerEntry(),'/learner-login');
  assert.equal(qr.learnerEntry(),'/training/9');
});

const jsx=(type,props)=>({type,props});
const react={useEffect(){},useCallback:fn=>fn,useState:v=>[typeof v==='function'?v():v,()=>{}]};
function find(node,predicate) {
  if (!node || typeof node!=='object') return;
  if(predicate(node))return node;
  for(const child of [node.props?.children].flat(Infinity)){
    const match=find(child,predicate); if(match)return match;
  }
}
test('directory refresh retains an available selection and respects new required videos',()=>{
  const {CourseWorkspace}=load('features/trainings/components/CourseWorkspace.tsx',{
    react,'react/jsx-runtime':{jsx,jsxs:jsx},'./ExamTrainingVideos':{ExamTrainingVideos:'video'},'./ExamTrainingMaterials':{ExamTrainingMaterials:'reader'},
  });
  const docs=[1,2].map(id=>({id,materialType:'PDF',pages:[{completed:false}]}));
  const render=(materials,videos=[])=>CourseWorkspace({id:'9',preferredEntry:'m2',data:{trainings:[],materials,videos}});
  assert.equal(find(render(docs),n=>n.type==='reader').props.data.materials[0].id,2);
  assert.equal(find(render(docs.slice(0,1)),n=>n.type==='reader').props.data.materials[0].id,1);
  assert.equal(find(render(docs,[{id:3,completed:false}]),n=>n.type==='video').props.data.videos[0].id,3);
});
test('the attempt error button preserves learner origin and validated training ID only',()=>{
  for(const [query,expected] of [['trainingId=8&fromLearner=1&direct=1','/kaoshi/2?trainingId=8&fromLearner=1'],['trainingId=8','/kaoshi/2?trainingId=8'],['trainingId=null&fromLearner=1','/kaoshi/2?fromLearner=1']]){
    let dest, i=0;
    const {ExamAttemptPage}=load('features/exam/components/ExamAttemptPage.tsx',{
      'next/navigation':{useSearchParams:()=>new URLSearchParams(query)},
      react:{...react,useState:()=>[++i===2?'加载失败':undefined,()=>{}]},
      'react/jsx-runtime':{jsx,jsxs:jsx},'@/features/auth/store':{useLearnerStore:()=>null},
    },{location:{assign:value=>{dest=value;}}});
    find(ExamAttemptPage({id:'2',mode:'answer'}),n=>n.props?.children==='返回考试入口').props.onClick();
    assert.equal(dest,expected);
  }
});
