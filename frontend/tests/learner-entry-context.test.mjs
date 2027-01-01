import assert from 'node:assert/strict';
import test from 'node:test';
import fs from 'node:fs';
import ts from 'typescript';
import { formatEffectiveDate } from '../lib/dateTime.ts';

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
function learnerList(state, hooks = react, getLearnerProfile) {
  const useLearnerStore = Object.assign(selector => selector(state), {
    getState: () => state,
    setState: update => Object.assign(state, update),
  });
  return load('features/learner/TrainingList.tsx', {
    react: hooks, 'react/jsx-runtime': {jsx,jsxs:jsx}, 'next/navigation': {useRouter:()=>({})},
    '@/features/auth/store': {useLearnerStore}, '@/features/auth/learner-session': {getLearnerProfile},
    '@/lib/dateTime': {formatEffectiveDate}, '@douyinfe/semi-ui': {Typography:{Title:'title'}},
    './status': {learningLabels:{},examLabels:{}}, './api': {getLearnerTrainings: async()=>[]},
  }).TrainingList;
}

test('learner home shows the profile date even without courses, not on shared exam or survey lists',()=>{
  const state = {user:{effectiveDate:'2026-12-01'}};
  const render = learnerList(state);
  const date = node => node.type === 'span' && node.props.children?.[0] === '预计入职时间';
  assert.equal(find(render({}),date).props.children[1].props.children,'2026-12-01');
  state.user.effectiveDate = null;
  assert.equal(find(render({}),date).props.children[1].props.children,'—');
  assert.equal(find(render({exams:true}),date),undefined);
  assert.equal(find(render({surveys:true}),date),undefined);
});

test('refresh syncs a changed date and drops replies after switching learners',async()=>{
  const state = {user:{userId:1,enterpriseId:3}};
  let respond;
  const render = learnerList(state, {
    ...react, useState:v=>[v===0 ? 1 : v,()=>{}], useEffect:fn=>fn(),
  }, ()=>new Promise(resolve=>{respond=resolve;}));
  const updated = {...state.user,effectiveDate:'2026-12-14'};
  render({});
  respond(updated);
  await Promise.resolve();
  assert.equal(state.user.effectiveDate,'2026-12-14');
  render({});
  state.user = {userId:2,enterpriseId:3};
  respond(updated);
  await Promise.resolve();
  assert.deepEqual(state.user,{userId:2,enterpriseId:3});
});

test('employee account details include the same read-only date',()=>{
  const profile = {accountType:'EMPLOYEE',effectiveDate:'2026-12-02'};
  const {AccountSettings} = load('features/auth/components/AccountSettings.tsx',{
    react:{...react,useState:v=>[v===undefined ? profile : v,()=>{}]}, 'react/jsx-runtime':{jsx,jsxs:jsx},
    '@douyinfe/semi-ui':{Typography:{Title:'title',Text:'text'},Descriptions:'details'},
    '@/lib/dateTime':{formatEffectiveDate},
  });
  const items = find(AccountSettings({employee:true}),node=>node.type==='details').props.data;
  assert.equal(items.find(item=>item.key==='预计入职时间').value,'2026-12-02');
});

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
