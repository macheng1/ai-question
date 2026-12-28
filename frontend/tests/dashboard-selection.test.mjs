import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import ts from "typescript";
import * as navigation from "../features/dashboard/navigation.ts";
import { reportFilters } from "../features/dashboard/report.ts";

const source = readFileSync(new URL("../features/dashboard/components/Dashboard.tsx", import.meta.url), "utf8");
const { outputText } = ts.transpileModule(source, { compilerOptions: {
  jsx: ts.JsxEmit.ReactJSX, module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022,
} });

// Exercise the dashboard handlers. React keeps the child table's local selection while its key is stable.
async function openList(panel) {
  const state = [];
  let cursor, total = 25;
  const react = {
    useState(initial) {
      const i = cursor++;
      if (!(i in state)) state[i] = initial;
      return [state[i], next => { state[i] = typeof next === "function" ? next(state[i]) : next; }];
    },
    useRef: value => ({ current: value }),
    useMemo: fn => fn(),
    useEffect(fn, deps) {
      const i = cursor++;
      if (state[i] && deps.every((dep, index) => dep === state[i].deps[index])) return;
      state[i]?.cleanup?.();
      state[i] = { deps, cleanup: fn() };
    },
  };
  const controls = {};
  function jsx(type, props, key) {
    if (type === "Button") controls[props.children] = props.onClick;
    if (type === "metrics") controls.open = props.onPanel;
    if (type === "details") controls.list = { key, ...props };
  }
  const mocks = {
    react, "react/jsx-runtime": { jsx, jsxs: jsx },
    "@douyinfe/semi-ui": { Button: "Button", Typography: {}, Skeleton: {} },
    "../navigation": navigation, "../report": { reportFilters },
    "./DashboardMetrics": { DashboardMetrics: "metrics" }, "./DashboardDetails": { DashboardDetails: "details" },
    "../api": {
      getDashboardOptions: async () => ({ learners: [], departments: [], trainings: [] }),
      getDashboard: async query => ({ ...query, total, overview: { assignedPeople: 25 } }),
    },
  };
  const exports = {};
  new Function("require", "exports", outputText)(name => mocks[name] ?? {}, exports);
  function render() {
    cursor = 0;
    controls.list = undefined;
    exports.Dashboard();
  }
  async function update(action, count = total) {
    total = count;
    action?.();
    render();
    await new Promise(resolve => setImmediate(resolve));
    render();
    return controls.list;
  }
  await update();
  await update(() => controls.open(panel));
  return { controls, update };
}

test("repeated queries and default reset discard selections but ordinary paging preserves them", async () => {
  for (const panel of ["pendingPeople", "people", "trainings", "failedExams"]) {
    const { controls, update } = await openList(panel);
    const first = controls.list;
    const page = await update(() => first.onChange({ page: 2 }));
    assert.equal(page.key, first.key);
    const resized = await update(() => page.onChange({ page: 1, pageSize: 20 }));
    assert.equal(resized.key, first.key);
    const queried = await update(controls["查询"]);
    assert.notEqual(queried.key, first.key, panel);
    const reset = await update(controls["重置"]);
    assert.notEqual(reset.key, queried.key, panel);
    assert.equal(reset.query.pageSize, 20);
    const empty = await update(controls["查询"], 0);
    assert.notEqual(empty.key, reset.key, panel);
  }
});

test("paging clears old selection only when the entire pending list becomes empty", async () => {
  const { controls, update } = await openList("pendingPeople");
  const first = controls.list;
  const fewer = await update(() => first.onChange({ page: 2 }), 21);
  assert.equal(fewer.key, first.key);
  const empty = await update(() => fewer.onChange({ page: 1 }), 0);
  assert.notEqual(empty.key, fewer.key);
});
