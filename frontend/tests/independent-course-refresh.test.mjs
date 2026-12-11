import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import ts from 'typescript';

const source = fs.readFileSync(new URL('../features/trainings/components/Learning.tsx', import.meta.url), 'utf8');
const { outputText } = ts.transpileModule(source, {compilerOptions: {jsx: ts.JsxEmit.ReactJSX, module: ts.ModuleKind.CommonJS}});

async function mount({ getCourse, loadLearning, complete }) {
  let cursor, tree;
  const slots = [], effects = [];
  const react = {
    useState(initial) {
      const index = cursor++;
      if (!(index in slots)) slots[index] = initial;
      return [slots[index], value => { slots[index] = typeof value === 'function' ? value(slots[index]) : value; }];
    },
    useEffect(fn, deps) {
      const index = cursor++;
      if (!slots[index] || deps.some((v,i) => v !== slots[index].deps[i])) {
        slots[index]?.cleanup?.();
        effects.push(() => { slots[index] = {deps, cleanup: fn()}; });
      }
    },
  };
  const jsx = (type,props,key) => ({type,props,key});
  const router = {push(){},replace(){}};
  const mocks = {
    react, 'react/jsx-runtime':{jsx,jsxs:jsx},
    'next/navigation':{useRouter:()=>router,useSearchParams:()=>new URLSearchParams()},
    '@douyinfe/semi-ui':new Proxy({Layout:{Header:'Header',Content:'Content'},Form:{Input:'Input'},Toast:{error(){}}},
      {get:(obj,key)=>obj[key]??key}),
    '@douyinfe/semi-icons':{}, '@/lib/api/client':{apiClient:{get:getCourse,post:complete}},
    './CourseWorkspace':{CourseWorkspace:'workspace'}, './ExamTrainingVideos':{loadExamLearning:loadLearning},
    '../api':{trainingCategories:[]}, './learning.css':{}, '@/features/auth/store':{}, '../progress-navigation':{}, './TrainingReview':{},
  };
  const exports = {};
  new Function('require','exports',outputText)(key=>mocks[key],exports);
  function findNode(node,predicate) {
    if (!node || typeof node !== 'object') return;
    if (predicate(node)) return node;
    for (const child of [node.props?.children].flat(Infinity)) {
      const found = findNode(child,predicate);
      if (found) return found;
    }
  }
  async function render() {
    cursor=0; tree=exports.Learning({id:'12'}); effects.splice(0).forEach(fn=>fn());
    await new Promise(resolve=>setImmediate(resolve));
  }
  await render(); await render();
  return {render,find:predicate=>findNode(tree,predicate)};
}

test('QR entry can retry an initial failure and reach the identity form',async()=>{
  let requests=0;
  const ui=await mount({getCourse:async()=>{if(++requests===1)throw Error('offline');return {name:'course'};}});
  assert.ok(ui.find(n=>n.props?.children==='返回'));
  ui.find(n=>n.props?.children==='重试加载').props.onClick();
  await ui.render(); await ui.render();
  assert.equal(requests,2);
  assert.ok(ui.find(n=>typeof n.props?.onSubmit==='function'));
});

test('a rejected completion reloads a document-only change with the same token and videos',async()=>{
  let opens=0, submissions=0;
  const ui=await mount({getCourse:async()=>({name:'course'}),
    loadLearning:async()=>({token:'same-token',videos:[],materials:++opens===1?[]:[{id:51}]}),
    complete:async()=>{submissions++;throw Error('请先完成全部培训材料学习');}});
  ui.find(n=>typeof n.props?.onSubmit==='function').props.onSubmit({name:'测试学员',phone:'13000000000'});
  await ui.render(); await ui.render();
  const first=ui.find(n=>n.type==='workspace');
  await first.props.onComplete(); await ui.render();
  const refreshed=ui.find(n=>n.type==='workspace');
  assert.notEqual(first.key,refreshed.key);
  assert.equal(refreshed.props.data.materials[0].id,51);
  assert.equal(submissions,1);
  assert.equal(ui.find(n=>n.props?.children==='培训学习已完成'),undefined);
});
