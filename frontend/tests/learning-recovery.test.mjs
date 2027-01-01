import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import ts from "typescript";
import { formatBeijingTime } from "../lib/dateTime.ts";
import { formatDuration } from "../lib/duration.ts";

function compile(file) {
  const source = readFileSync(new URL("../features/maintenance/" + file, import.meta.url), "utf8");
  const { outputText } = ts.transpileModule(source, { compilerOptions: {
    jsx: ts.JsxEmit.ReactJSX, module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022,
  } });
  return mocks => {
    const exports = {};
    new Function("require", "exports", outputText)(key => mocks[key], exports);
    return exports;
  };
}

const loadApi = compile("api.ts");
const loadRecovery = compile("components/LearningRecovery.tsx");
const basePath = "/management/maintenance/trainings/1/learning-recovery/";
const reason = "更换视频后核对历史进度";
const emptyTotals = { historicalCount: 0, historicalSeconds: 0, estimatedCount: 0, estimatedSeconds: 0, statusOnlyCount: 0 };
const preview = {
  id: null, fingerprint: "data-1", trainingName: "已结束培训", oldVideoId: 12, currentVideoId: 15,
  durationCandidateCount: 1, suggestedDurationSeconds: null, duration: null, totals: { ...emptyTotals, statusOnlyCount: 1 },
  deletedAt: 1704067200000, source: "历史日志", expiresAt: Date.now() + 60000,
  recoverable: 1, skipped: 1, review: 1, rows: [
    { employeeId: 8, status: "READY", confirmedAt: 1704067200000, historicalSeconds: null, currentSeconds: 79 },
    { employeeId: 9, status: "SKIP", historicalSeconds: 0 },
    { employeeId: 10, status: "REVIEW", historicalSeconds: 62 },
  ],
};

function hooks() {
  const state = [];
  let cursor = 0;
  return {
    reset: () => { cursor = 0; },
    memo: fn => fn,
    useState(initial) {
      const i = cursor++;
      if (!(i in state)) state[i] = initial;
      return [state[i], value => { state[i] = typeof value === "function" ? value(state[i]) : value; }];
    },
    useRef(initial) {
      const i = cursor++;
      return state[i] ??= { current: initial };
    },
    useEffect(fn, deps) {
      const i = cursor++;
      if (state[i] && deps.every((d, index) => d === state[i].deps[index])) return;
      state[i]?.cleanup?.();
      state[i] = { deps, cleanup: fn() };
    },
  };
}

// Drive the real handlers with a local API stub; no requests leave the process.
function open(data = preview, execute = () => ({ restored: 1, withHours: 0, previousVersion: 4 }), prepare = {}) {
  const calls = [], react = hooks();
  let controls, restored = 0, lastChange;
  function jsx(type, props) {
    if (typeof type === "function") return type(props);
    if (type === "Button") controls[[props.children].flat().join("")] = props;
    if (type === "Table" || type === "Select" || type === "Modal" || type === "Checkbox") controls[type] = props;
    if (type === "Input") {
      controls[props["aria-label"]] = props;
      if (props.id === "recovery-reason") controls.Input = props;
    }
    if (type === "p" || type === "span" || type === "strong") controls.text += [props.children].flat().join("");
    if (props.role === "alert") controls.alert = props.children;
    return props;
  }
  const apiClient = { post: async (url, body) => {
    calls.push([url, body]);
    if (url.endsWith("/execute")) return execute();
    const response = typeof data === "function" ? data(body) : data;
    return url.endsWith("/preview") ? { ...response, id: "preview-1", ...prepare } : response;
  } };
  const { LearningRecovery } = loadRecovery({
    react, "react/jsx-runtime": { jsx, jsxs: jsx },
    "@douyinfe/semi-ui": { Button: "Button", Input: "Input", Select: "Select", Modal: "Modal", Table: "Table", Checkbox: "Checkbox" },
    "@/lib/dateTime": { formatBeijingTime }, "@/lib/duration": { formatDuration },
    "../api": loadApi({ "@/lib/api/client": { apiClient } }),
  });
  const options = { trainings: [{ id: 1, name: "已结束培训" }, { id: 2, name: "其他培训" }] };
  function render(now = Date.now()) {
    react.reset();
    controls = { text: "" };
    LearningRecovery({ options, now, disabled: false, onRestored: change => { restored++; lastChange = change; } });
    return controls;
  }
  render()["恢复历史学习记录"].onClick();
  render().Select.onChange(1);
  assert.ok(render()["预览恢复范围"].disabled);
  render().Input.onChange("  更换视频后核对历史进度  ");
  return { render, calls, restored: () => restored, change: () => lastChange };
}

test("only confirmed preview executes once, with the training and preview IDs but no client-selected rows", async () => {
  const { render, calls, restored } = open();
  const inspect = render()["预览恢复范围"].onClick;
  inspect(); inspect();
  assert.ok(render().Select.disabled);
  await Promise.resolve();
  const { Table, "恢复 1 人": restore } = render();
  const cell = (title, row = 0) => Table.columns.find(c => c.title === title).render(null, Table.dataSource[row]);
  assert.match(cell("原学习完成时间"), /08:00:00/);
  assert.equal(cell("当前视频学时"), "1分19秒");
  assert.equal(cell("历史学时"), "未知");
  assert.equal(cell("历史学时", 1), "0秒");
  assert.equal(cell("历史学时", 2), "1分2秒");
  assert.deepEqual([0, 1, 2].map(i => cell("处理方式", i).children), ["将恢复", "跳过", "待核实"]);
  restore.onClick();
  assert.deepEqual(calls, [[basePath + "estimate", { reason }]]);
  const submit = render()["确认恢复"].onClick;
  submit(); submit();
  assert.equal(render().Modal.closable, false);
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(calls.length, 3);
  assert.deepEqual(calls[1], [basePath + "preview", { reason, fingerprint: preview.fingerprint }]);
  assert.deepEqual(calls[2], [basePath + "execute", { id: "preview-1" }]);
  assert.equal(restored(), 1);
  assert.equal(render().Modal.title, "历史学习记录恢复结果");
  render()["关闭"].onClick();
  render()["恢复历史学习记录"].onClick();
  assert.equal(render().Select.value, undefined);
  assert.equal(render().Input.value, "");
});

test("changing the training or reason and preview expiry prevent stale recovery", async () => {
  const { render, calls } = open();
  render()["预览恢复范围"].onClick();
  await Promise.resolve();
  render().Input.onChange("再次核查");
  assert.equal(render().Table, undefined);
  render()["预览恢复范围"].onClick();
  await Promise.resolve();
  render().Select.onChange(2);
  assert.equal(render().Table, undefined);
  assert.ok(render()["预览恢复范围"].disabled);
  render().Input.onChange("第二场培训");
  render()["预览恢复范围"].onClick();
  await Promise.resolve();
  render()["恢复 1 人"].onClick();
  const expired = render(preview.expiresAt);
  assert.ok(expired["确认恢复"].disabled);
  expired["确认恢复"].onClick();
  assert.ok(calls.every(([url]) => url.endsWith("/estimate")));
});

test("no eligible learners and inconsistent preview details fail closed", async () => {
  const { render } = open({ ...preview, recoverable: 0, totals: emptyTotals, rows: preview.rows.slice(1) });
  render()["预览恢复范围"].onClick();
  await Promise.resolve();
  assert.ok(render()["恢复 0 人"].disabled);
  const bad = open({ ...preview, recoverable: 3 });
  bad.render()["预览恢复范围"].onClick();
  await Promise.resolve();
  assert.equal(bad.render().Table, undefined);
  assert.match(bad.render().alert, /不一致/);
});

test("an ambiguous execution response requires a fresh preview", async () => {
  const { render, restored } = open(preview, () => { throw new Error("响应超时"); });
  render()["预览恢复范围"].onClick();
  await Promise.resolve();
  render()["恢复 1 人"].onClick();
  render()["确认恢复"].onClick();
  await Promise.resolve();
  await Promise.resolve();
  assert.match(render().alert, /重新预览.*preview-1/);
  assert.equal(render().Table, undefined);
  assert.equal(render()["确认恢复"], undefined);
  assert.equal(restored(), 0);
});

const duration = { oldVideoId: 12, seconds: 120.375, source: "原视频备份" };
const withDuration = {
  ...preview, duration, fingerprint: "combined", recoverable: 3,
  totals: { historicalCount: 1, historicalSeconds: 63.5, estimatedCount: 1, estimatedSeconds: 41.375, statusOnlyCount: 1 },
  rows: [
    { ...preview.rows[0], estimatedSeconds: 41.375 },
    { ...preview.rows[0], employeeId: 11, historicalSeconds: 63.5, estimatedSeconds: null },
    { ...preview.rows[0], employeeId: 12, currentSeconds: 135, estimatedSeconds: 0 },
    ...preview.rows.slice(1),
  ],
};
const changeMode = (render, checked) => render().Checkbox.onChange({ target: { checked } });
const durationMock = body => body.duration ? withDuration : preview;

test("duration recovery is opt-in, read-only until final confirmation, and includes only the verified duration", async () => {
  const { render, calls } = open(durationMock, () => ({ restored: 3, withHours: 2, totals: withDuration.totals }));
  render()["预览恢复范围"].onClick();
  await Promise.resolve();
  assert.equal(render().Checkbox.checked, false);
  changeMode(render, true);
  assert.equal(render().Table, undefined);
  assert.ok(render()["预览补录结果"].disabled);
  render()["片长来源"].onChange("  原视频备份  ");
  for (const invalid of ["0", "86400.001", "20.1111", "1e3", "-3", "NaN"]) {
    render()["原视频时长（秒）"].onChange(invalid);
    assert.ok(render()["预览补录结果"].disabled);
  }
  render()["原视频时长（秒）"].onChange("120.375");
  assert.equal(render()["预览补录结果"].disabled, false);
  render()["预览补录结果"].onClick();
  await Promise.resolve();
  const { Table } = render();
  assert.match(render().text, /有历史依据 1 人.*按片长折算 1 人.*仅恢复状态 1 人.*合计补回 1分44秒/);
  const cell = (title, row) => Table.columns.find(c => c.title === title).render(null, Table.dataSource[row]);
  assert.equal(cell("本次折算", 0), "41秒");
  assert.equal(cell("历史学时", 0), "未知");
  assert.equal(cell("本次折算", 1), "—");
  assert.equal(cell("历史学时", 1), "1分3秒");
  assert.equal(cell("本次折算", 2), "0秒");
  render()["恢复 3 人"].onClick();
  assert.match(render().text, /原视频 ID 12.*120.375 秒.*原视频备份/);
  assert.deepEqual(calls, [[basePath + "estimate", { reason }], [basePath + "estimate", { reason, duration }]]);
  const submit = render()["确认恢复"].onClick;
  submit(); submit();
  await Promise.resolve();
  await Promise.resolve();
  assert.deepEqual(calls.slice(2), [
    [basePath + "preview", { reason, duration, fingerprint: "combined" }],
    [basePath + "execute", { id: "preview-1" }],
  ]);
  assert.match(render().text, /已处理 3 人.*按片长折算 1 人/);
});

test("source, duration, mode, reason and training changes invalidate the previous estimate", async () => {
  const { render, calls } = open(durationMock);
  render()["预览恢复范围"].onClick();
  await Promise.resolve();
  changeMode(render, true);
  render()["片长来源"].onChange(duration.source);
  render()["原视频时长（秒）"].onChange(String(duration.seconds));
  for (const field of ["片长来源", "原视频时长（秒）"]) {
    render()["预览补录结果"].onClick();
    await Promise.resolve();
    assert.ok(render()["恢复 3 人"]);
    const before = render()[field].value;
    render()[field].onChange(" ");
    assert.equal(render()["恢复 3 人"], undefined);
    assert.ok(render()["预览补录结果"].disabled);
    render()[field].onChange(before);
  }
  render()["预览补录结果"].onClick();
  await Promise.resolve();
  changeMode(render, false);
  assert.equal(render().Table, undefined);
  render()["预览恢复范围"].onClick();
  await Promise.resolve();
  assert.deepEqual(calls.at(-1), [basePath + "estimate", { reason }]);
  changeMode(render, true);
  render().Input.onChange("其他原因");
  assert.equal(render().Checkbox, undefined);
  render()["预览恢复范围"].onClick();
  await Promise.resolve();
  changeMode(render, true);
  render().Select.onChange(2);
  assert.equal(render()["原视频时长（秒）"], undefined);
  assert.ok(calls.every(([url]) => url.endsWith("/estimate")));
});

test("status-only recoveries can be supplemented using the verified audit duration", async () => {
  const { render } = open({ ...preview, recoverable: 0, skipped: 2, suggestedDurationSeconds: 464.382,
    rows: preview.rows.map(r => r.status === "READY" ? { ...r, status: "SKIP" } : r), totals: emptyTotals });
  render()["预览恢复范围"].onClick();
  await Promise.resolve();
  assert.equal(render().Checkbox.disabled, false);
  changeMode(render, true);
  assert.equal(render()["原视频时长（秒）"].value, "464.382");
  assert.ok(render()["原视频时长（秒）"].disabled);
  assert.ok(render()["预览补录结果"].disabled);
  render()["片长来源"].onChange("历史补录审计核实");
  assert.equal(render()["预览补录结果"].disabled, false);
});

test("changed fingerprints, missing prepared IDs and inconsistent time totals block execution", async () => {
  for (const changed of [{fingerprint: "changed"}, {id: null}, {totals: emptyTotals}, {oldVideoId: 20}, {duration}]) {
    const { render, calls } = open(preview, undefined, changed);
    render()["预览恢复范围"].onClick();
    await Promise.resolve();
    render()["恢复 1 人"].onClick();
    render()["确认恢复"].onClick();
    await Promise.resolve();
    assert.match(render().alert, /重新预览/);
    assert.equal(render().Table, undefined);
    assert.equal(calls.length, 2);
    assert.ok(calls.every(([url]) => !url.endsWith("/execute")));
  }
});

test("recovery appears only in audit history and does not reset an open correction draft", async () => {
  const react = hooks();
  let courseRequests = 0, historyRequests = 0, controls;
  const previews = [];
  function jsx(type, props) {
    if (typeof type === "function") return type(props);
    if (type === "Select") controls[props["aria-label"]] = props;
    if (type === "Button") controls[props.children] = props;
    if (type === "input") controls.input = props;
    if (type === "p") controls.text += [props.children].flat().join("");
  }
  const { TrainingCorrections } = compile("components/TrainingCorrections.tsx")({
    react, "react/jsx-runtime": { jsx, jsxs: jsx },
    "@douyinfe/semi-ui": { Select: "Select", Button: "Button" },
    "@/lib/duration": { formatDuration },
    "@/features/trainings/api": { getTraining: async () => { courseRequests++; return { id: 1, version: 4 }; } },
    "@/lib/api/client": { apiClient: { post: async (_, data) => { previews.push(data); }, get: async () => ++historyRequests === 1 ? [] : [{
      id: "log", kind: "RECOVERY", reason: "更换视频", appliedAt: 1704067200000, operatorId: 7,
      impact: { restored: 9, withHours: 5, oldVideoId: 12, currentVideoId: 15 },
    }, {
      id: "log-2", kind: "RECOVERY", reason: "补录", appliedAt: 1704067200000, operatorId: 7,
      impact: { restored: 3, withHours: 2, oldVideoId: 12, currentVideoId: 15, duration, totals: withDuration.totals },
    }] } },
  });
  function render(recovery) {
    react.reset();
    controls = { text: "" };
    TrainingCorrections({ options: { trainings: [{ id: 1, name: "培训" }] }, recovery });
    return controls;
  }
  render()["选择待纠错培训"].onChange(1);
  render();
  await Promise.resolve();
  const editor = render();
  assert.deepEqual(editor["纠错项目"].optionList.map(o => o.value), ["SCOPE", "VIDEO", "VIDEO_HOURS", "TIME"]);
  editor.input.onChange({ target: { value: "编辑中" } });
  const recovery = { trainingId: 1, previousVersion: 4 };
  render(recovery);
  await Promise.resolve();
  const updated = render(recovery);
  assert.equal(courseRequests, 1);
  assert.equal(historyRequests, 2);
  assert.equal(updated.input.value, "编辑中");
  assert.match(updated.text, /恢复历史学习记录.*已恢复 9 人.*5 人补回.*旧视频 ID 12.*当前视频 ID 15.*更换视频/);
  assert.match(updated.text, /已处理 3 人.*按片长折算 1 人（41秒）.*原视频时长 120.375 秒.*原视频备份/);

  updated["预览本次修改"].onClick();
  await Promise.resolve();
  assert.equal(previews[0].version, 5);
  assert.equal(previews[0].reason, "编辑中");
  for (const event of [{trainingId: 2, previousVersion: 5}, {trainingId: 1, previousVersion: 6}]) {
    render(event);
    await Promise.resolve();
    render(event)["预览本次修改"].onClick();
    await Promise.resolve();
    assert.equal(previews.at(-1).version, 5, "其他培训或并发编辑不能覆盖当前表单版本");
  }
});

test("successful recovery identifies exactly which draft may advance", async () => {
  const {render, change} = open();
  render()["预览恢复范围"].onClick();
  await Promise.resolve();
  render()["恢复 1 人"].onClick();
  render()["确认恢复"].onClick();
  await Promise.resolve();
  await Promise.resolve();
  assert.deepEqual(change(), {trainingId: 1, previousVersion: 4});
});
