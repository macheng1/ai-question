import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import ts from "typescript";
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
  return { flush, list: () => tree.content.props };
}

test("the open page refreshes even when a new batch replaces one read in this or another tab", async t => {
  let current = "1";
  const requests = [];
  const ui = await mount(t, {
    async get(url, params) {
      requests.push(params?.page ?? url);
      return { rows: [{ id: current, read: false }], unreadCount: 1 };
    },
    async post() { current = "2"; return { unreadCount: 1 }; },
  });
  assert.equal(ui.list().data.rows[0].id, "1");
  await ui.list().onRead("1");
  await ui.flush();
  assert.equal(ui.list().data.rows[0].id, "2");
  current = "3";
  t.mock.timers.tick(60_000);
  await ui.flush();
  assert.equal(ui.list().data.rows[0].id, "3");
  assert.deepEqual(requests, ["/management/notifications/unread-count", 1, 1, 1]);
});

test("read-all retries the exact cross-page snapshot after a lost response", async t => {
  const snapshot = ["9007199254740993", "5"];
  const sends = [];
  let reads = 0;
  const ui = await mount(t, {
    async get(url, params) {
      if (url.endsWith("/unread-ids")) { reads++; return snapshot; }
      return { rows: [{ id: snapshot[params?.page - 1], read: false }], unreadCount: 2 };
    },
    async post(url, body) {
      sends.push([url, body.ids]);
      if (sends.length === 1) throw new Error("timeout after commit");
      return { unreadCount: 1 };
    },
  });
  ui.list().onPage(2);
  await ui.flush();
  assert.equal(reads, 0);
  await ui.list().onReadAll();
  await ui.flush();
  assert.match(ui.list().error, /标记已读失败/);
  await ui.list().onRetry();
  await ui.flush();
  assert.equal(reads, 1);
  assert.deepEqual(sends, Array(2).fill(["/management/notifications/read-all", snapshot]));
});

test("a changed snapshot requires refreshing the list without writing", async t => {
  let writes = 0;
  const ui = await mount(t, {
    async get(url) {
      return url.endsWith("/unread-ids") ? ["2"] : { rows: [{ id: "1", read: false }], unreadCount: 1 };
    },
    async post() { writes++; },
  });
  await ui.list().onReadAll();
  await ui.flush();
  assert.match(ui.list().error, /未读通知已变化/);
  await ui.list().onRetry();
  await ui.flush();
  assert.equal(writes, 0);
});
