import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import ts from "typescript";
import { renderToStaticMarkup } from "react-dom/server";
import * as runtime from "react/jsx-runtime";
import { formatBeijingTime } from "../lib/dateTime.ts";
import { pollWhenVisible } from "../features/notifications/polling.ts";

function load(file, mocks) {
  const source = readFileSync(new URL(`../features/notifications/${file}`, import.meta.url), "utf8");
  const { outputText } = ts.transpileModule(source, { compilerOptions: {
    jsx: ts.JsxEmit.ReactJSX, module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022,
  } });
  const exports = {};
  new Function("require", "exports", outputText)(key => mocks[key], exports);
  return exports;
}

// Run the bell's handlers, effect cleanup and API calls without a browser or remote service.
async function mount(t, apiClient) {
  globalThis.document = Object.assign(new EventTarget(), { hidden: false });
  globalThis.window = globalThis;
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const state = [];
  let cursor, tree;
  const react = {
    useSyncExternalStore: () => "admin",
    useRef(value) { return state[cursor++] ??= { current: value }; },
    useState(value) {
      const i = cursor++;
      if (!(i in state)) state[i] = value;
      return [state[i], next => { state[i] = next; }];
    },
    useEffect(fn, deps) {
      const i = cursor++;
      if (!state[i] || deps.some((v, j) => v !== state[i].deps[j])) {
        state[i]?.cleanup?.();
        state[i] = { deps, cleanup: fn() };
      }
    },
  };
  t.after(() => {
    state.forEach(slot => slot?.cleanup?.());
    delete globalThis.document;
    delete globalThis.window;
  });
  const jsx = (type, props) => ({ type, props });
  const { NotificationBell } = load("NotificationBell.tsx", {
    react, "react/jsx-runtime": { jsx, jsxs: jsx },
    "@douyinfe/semi-ui": {}, "@douyinfe/semi-icons": {}, "./NotificationList": {},
    "@/features/auth/store": { useAuthStore: () => "admin" },
    "./api": load("api.ts", { "@/lib/api/client": { apiClient } }),
    "./polling": { pollWhenVisible },
  });
  const { type: Bell } = NotificationBell();
  const render = () => { cursor = 0; tree = Bell().props; };
  async function flush() {
    render();
    await new Promise(resolve => setImmediate(resolve));
    render();
  }
  await flush();
  tree.children.props.onClick();
  await flush();
  return { flush, list: () => tree.content.props, bell: () => tree.children.props };
}

const path = "/management/notifications/today";
const { NotificationList } = load("NotificationList.tsx", {
  "react/jsx-runtime": runtime, "@douyinfe/semi-icons": { IconInbox: "i" },
  "@douyinfe/semi-ui": {}, "@/lib/dateTime": { formatBeijingTime },
});

function today(total, unreadIds, failed = 0) {
  return {
    summary: total ? { total, created: total - failed, unchanged: 0, updated: 0, failed, pushedAt: "2026-12-23T16:00:00Z" } : null,
    unreadIds, unreadCount: unreadIds.length ? 1 : 0,
  };
}

test("a single notification shows today's total, failures and most recent Beijing time", () => {
  const data = today(10, ["1", "2", "3"], 1);
  const html = renderToStaticMarkup(NotificationList({ data }));
  assert.equal(html.match(/<button/g).length, 1);
  assert.match(html, /今日共推送 10 条学员数据/);
  assert.match(html, /1 条未读/);
  assert.match(html, /成功 9 条/);
  assert.match(html, /失败 1 条/);
  assert.match(html, /2026\/12\/24 00:00:00/);
  assert.doesNotMatch(html, /批次号|共 .* 批/);
});

test("unread count tracks a single message and an open summary refreshes even when the badge stays at 1", async t => {
  let current = today(10, ["1", "2"]);
  const requests = [];
  const ui = await mount(t, {
    async get(url) {
      requests.push(url);
      return url.endsWith("/unread-count") ? { unreadCount: current.unreadCount } : current;
    },
    async post(url, body) {
      requests.push([url, body]);
      current = today(10, []);
      return { unreadCount: 0 };
    },
  });
  assert.match(ui.bell()["aria-label"], /1 条未读/);
  await ui.list().onRead();
  await ui.flush();
  assert.match(ui.bell()["aria-label"], /0 条未读/);
  assert.equal(ui.list().data.summary.total, 10);
  assert.match(renderToStaticMarkup(NotificationList(ui.list())), /disabled=""/);
  for (const total of [11, 12]) {
    current = today(total, [String(total)]);
    t.mock.timers.tick(60_000);
    await ui.flush();
    assert.equal(ui.list().data.summary.total, total);
    assert.match(ui.bell()["aria-label"], /1 条未读/);
  }
  assert.deepEqual(requests, [path + "/unread-count", path, [path + "/read", { ids: ["1", "2"] }], path, path, path]);
});

test("reading and retrying only marks the displayed snapshot, including more than ten batches and large IDs", async t => {
  const snapshot = Array.from({ length: 15 }, (_, i) => String(9007199254740993n + BigInt(i)));
  const sends = [];
  let current = today(15, snapshot);
  const ui = await mount(t, {
    async get() { return current; },
    async post(url, body) {
      sends.push([url, body.ids]);
      if (sends.length === 1) throw new Error("timeout");
      current = today(16, ["42"]);
      return { unreadCount: 1 };
    },
  });
  current = today(16, [...snapshot, "42"]);
  await ui.list().onRead();
  await ui.flush();
  assert.match(ui.list().error, /标记已读失败/);
  t.mock.timers.tick(60_000);
  await ui.flush();
  await ui.list().onRetry();
  await ui.flush();
  assert.deepEqual(sends, Array(2).fill([path + "/read", snapshot]));
  assert.deepEqual(ui.list().data.unreadIds, ["42"]);
});

test("after midnight a refresh removes yesterday's notification, badge and pending read error", async t => {
  let current = today(10, ["1"]);
  const ui = await mount(t, {
    async get() { return current; },
    async post() { throw new Error("timeout"); },
  });
  await ui.list().onRead();
  await ui.flush();
  current = today(0, []);
  t.mock.timers.tick(60_000);
  await ui.flush();
  assert.match(ui.bell()["aria-label"], /0 条未读/);
  assert.equal(ui.list().error, "");
  const html = renderToStaticMarkup(NotificationList(ui.list()));
  assert.match(html, /今日暂无 HR 推送通知/);
  assert.doesNotMatch(html, /共推送|<button/);
});
