import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import ts from "typescript";
import { renderToStaticMarkup } from "react-dom/server";
import * as runtime from "react/jsx-runtime";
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

const base = "/management/notifications";
const path = base + "/daily";
const { NotificationList } = load("NotificationList.tsx", {
  "react/jsx-runtime": runtime, "@douyinfe/semi-icons": { IconInbox: "i" },
  "@douyinfe/semi-ui": {
    Button: ({ children, disabled }) => runtime.jsx("button", { children, disabled }),
    Pagination: ({ currentPage }) => runtime.jsx("nav", { children: currentPage }),
  },
});

const today = "2026-12-24";
const yesterday = "2026-12-23";

function day(date, total, unreadIds = [], failed = 0) {
  return {
    date, unreadIds,
    summary: { total, created: total - failed, unchanged: 0, updated: 0, failed, pushedAt: date + "T00:33:39Z" },
  };
}

function page(rows, extra = {}) {
  return {
    rows, today, total: rows.length, pageSize: 10, page: 1,
    batchCount: rows.reduce((total, row) => total + Math.max(row.unreadIds.length, 1), 0),
    unreadCount: rows.filter(row => row.unreadIds.length).length,
    unreadBatchCount: rows.flatMap(row => row.unreadIds).length,
    ...extra,
  };
}

test("one row per date shows the latest Beijing time, totals and failures without batch codes", () => {
  const data = page([day(today, 10, ["1", "2", "3"], 1), day(yesterday, 8)]);
  const html = renderToStaticMarkup(NotificationList({ data }));
  assert.equal(html.match(/<li>/g).length, 2);
  assert.equal(html.match(/标为已读<\/span>/g).length, 1);
  assert.match(html, /今天.*共推送 10 条学员数据/);
  assert.match(html, /2026\/12\/23.*共推送 8 条学员数据/);
  assert.match(html, /1 条未读/);
  assert.match(html, /成功 9 条/);
  assert.match(html, /失败 1 条/);
  assert.match(html, /08:33:39/);
  assert.doesNotMatch(html, /批次号|共 .* 批|<nav>/);
});

test("each day shows success and failure counts including zero and hides the employee breakdown", () => {
  const history = day(yesterday, 9, [], 1);
  Object.assign(history.summary, { created: 4, updated: 2, unchanged: 2 });
  const data = page([day(today, 6, ["1"]), history, day("2026-12-22", 3, [], 3)]);
  const html = renderToStaticMarkup(NotificationList({ data }));
  const rows = Array.from(html.matchAll(/<li\b[^>]*>(.*?)<\/li>/gs), match =>
    match[1].replace(/<[^>]*>/g, " ").replace(/\s+/g, " ").trim());
  assert.equal(rows.length, 3);
  assert.match(rows[0], /今天.*共推送 6 条学员数据.*成功 6 条.*失败 0 条/);
  assert.match(rows[1], /2026\/12\/23.*共推送 9 条学员数据.*成功 8 条.*失败 1 条/);
  assert.match(rows[2], /2026\/12\/22.*共推送 3 条学员数据.*成功 0 条.*失败 3 条/);
  for (const row of rows) {
    assert.match(row, /最近推送 08:33:39/);
    assert.doesNotMatch(row, /新增|更新|已存在/);
  }
});

test("empty history does not show a daily row, actions or pagination", () => {
  const html = renderToStaticMarkup(NotificationList({ data: page([]) }));
  assert.match(html, /暂无 HR 推送通知/);
  assert.doesNotMatch(html, /今天|今日|共推送|<button|<nav>/);
});

test("single-day read preserves other days and same-day pushes refresh even with an unchanged badge", async t => {
  const other = day(yesterday, 8, ["1"]);
  let current = page([day(today, 10, ["2", "3"]), other]);
  const requests = [];
  const ui = await mount(t, {
    async get(url, params) {
      requests.push([url, params]);
      return url.endsWith("/unread-count") ? { unreadCount: current.unreadCount } : current;
    },
    async post(url, body) {
      requests.push([url, body]);
      current = page([day(today, 10), other]);
      return { unreadCount: current.unreadCount };
    },
  });
  assert.match(ui.bell()["aria-label"], /2 条未读/);
  await ui.list().onRead({ date: today, ids: ui.list().data.rows[0].unreadIds });
  await ui.flush();
  assert.match(ui.bell()["aria-label"], /1 条未读/);
  assert.equal(ui.list().data.rows[0].summary.total, 10);
  assert.deepEqual(ui.list().data.rows[1], other);
  for (const total of [11, 12]) {
    current = page([day(today, total, [String(total)]), other]);
    t.mock.timers.tick(60_000);
    await ui.flush();
    assert.equal(ui.list().data.rows[0].summary.total, total);
    assert.match(ui.bell()["aria-label"], /2 条未读/);
  }
  const list = [path, { page: 1, pageSize: 10 }];
  assert.deepEqual(requests, [
    [path + "/unread-count", undefined], list, [path + "/read", { date: today, ids: ["2", "3"] }], list, list, list,
  ]);
});

test("after midnight the previous day's unread message remains with its date instead of today", async t => {
  let current = page([day(today, 10, ["1"])]);
  const ui = await mount(t, { async get() { return current; } });
  current = { ...current, today: "2026-12-25" };
  t.mock.timers.tick(60_000);
  await ui.flush();
  assert.match(ui.bell()["aria-label"], /1 条未读/);
  const html = renderToStaticMarkup(NotificationList(ui.list()));
  assert.match(html, /2026\/12\/24.*共推送 10 条学员数据/);
  assert.doesNotMatch(html, /今天|暂无 HR 推送通知/);
});

test("a lost success response clears after rechecking the selected batches despite other unread days and arrivals", async t => {
  const previous = day(yesterday, 8, ["1"]);
  let current = page([day(today, 10, ["2", "3"]), previous]);
  let writes = 0;
  const ui = await mount(t, {
    async get(url) {
      assert.ok(!url.endsWith("/unread-ids"), "the day is still on this page");
      return current;
    },
    async post() {
      writes++;
      current = page([day(today, 12, ["4"]), previous]);
      throw new Error("timeout after commit");
    },
  });
  await ui.list().onRead({ date: today, ids: ["2", "3"] });
  await ui.flush();
  assert.equal(ui.list().error, "");
  assert.deepEqual(ui.list().data.rows[0].unreadIds, ["4"]);
  assert.deepEqual(ui.list().data.rows[1], previous);
  assert.equal(writes, 1);
});

test("a failed verification recovers on the next poll even if another date remains unread", async t => {
  const previous = day(yesterday, 8, ["1"]);
  let current = page([day(today, 10, ["2"]), previous]);
  let offline = false;
  const ui = await mount(t, {
    async get() {
      if (offline) throw new Error("offline");
      return current;
    },
    async post() {
      offline = true;
      current = page([day(today, 10), previous]);
      throw new Error("lost response");
    },
  });
  await ui.list().onRead({ date: today, ids: ["2"] });
  await ui.flush();
  assert.match(ui.list().error, /标记已读失败/);
  offline = false;
  t.mock.timers.tick(60_000);
  await ui.flush();
  assert.equal(ui.list().error, "");
  assert.match(ui.bell()["aria-label"], /1 条未读/);
  assert.deepEqual(ui.list().data.rows[0].unreadIds, []);
});

test("retrying a day only marks the displayed snapshot, including more than ten batches and large IDs", async t => {
  const snapshot = Array.from({ length: 15 }, (_, i) => String(9007199254740993n + BigInt(i)));
  const sends = [];
  let current = page([day(yesterday, 15, snapshot)]);
  const ui = await mount(t, {
    async get() { return current; },
    async post(url, body) {
      sends.push([url, body]);
      if (sends.length === 1) throw new Error("timeout");
      current = page([day(yesterday, 16, ["42"])]);
      return { unreadCount: 1 };
    },
  });
  current = page([day(yesterday, 16, [...snapshot, "42"])]);
  await ui.list().onRead({ date: yesterday, ids: ui.list().data.rows[0].unreadIds });
  await ui.flush();
  assert.match(ui.list().error, /标记已读失败/);
  t.mock.timers.tick(60_000);
  await ui.flush();
  await ui.list().onRetry();
  await ui.flush();
  assert.deepEqual(sends, Array(2).fill([path + "/read", { date: yesterday, ids: snapshot }]));
  assert.deepEqual(ui.list().data.rows[0].unreadIds, ["42"]);
});

test("read-all from the second page retries the original cross-page batches and counts days separately", async t => {
  const snapshot = ["9007199254740993", "5", "6"];
  const sends = [];
  const pages = [];
  let reads = 0;
  const ui = await mount(t, {
    async get(url, params) {
      if (url === path + "/unread-ids") { reads++; return { batchCount: 12, ids: snapshot }; }
      if (url.endsWith("/unread-count")) return { unreadCount: 2 };
      pages.push(params);
      const second = params.page === 2;
      const rows = second ? [day("2026-12-02", 2, sends.length > 1 ? [] : ["5", "6"])] : [day(today, 1, [snapshot[0]])];
      return page(rows, { page: params.page, total: 11, batchCount: 12, unreadCount: sends.length > 1 ? 1 : 2, unreadBatchCount: sends.length > 1 ? 1 : 3 });
    },
    async post(url, body) {
      sends.push([url, body]);
      if (sends.length === 1) throw new Error("timeout after commit");
      return { unreadCount: 1 };
    },
  });
  ui.list().onPage(2);
  await ui.flush();
  assert.equal(reads, 0);
  assert.match(renderToStaticMarkup(NotificationList(ui.list())), /共 11 天.*<nav>2<\/nav>/);
  await ui.list().onReadAll();
  await ui.flush();
  assert.match(ui.list().error, /标记已读失败/);
  await ui.list().onRetry();
  await ui.flush();
  assert.equal(reads, 1);
  assert.deepEqual(sends, Array(2).fill([path + "/read", { ids: snapshot }]));
  assert.deepEqual(pages, [1, 2, 2, 2].map(page => ({ page, pageSize: 10 })));
  assert.match(ui.bell()["aria-label"], /1 条未读/);
});

test("a lost read-all response is reconciled across pages without reading a new arrival", async t => {
  const sends = [];
  let snapshots = 0;
  const ui = await mount(t, {
    async get(url, params) {
      const committed = sends.length > 0;
      if (url === path + "/unread-ids") {
        snapshots++;
        return committed ? { batchCount: 12, ids: ["33"] } : { batchCount: 11, ids: ["11", "22"] };
      }
      if (url.endsWith("/unread-count")) return { unreadCount: 2 };
      const rows = params.page === 2 ? [day("2026-12-01", 2, committed ? [] : ["11"])] : [day(today, 1, ["22"])];
      return page(rows, { page: params.page, total: 11, batchCount: committed ? 12 : 11,
        unreadCount: committed ? 1 : 2, unreadBatchCount: committed ? 1 : 2 });
    },
    async post(url, body) {
      sends.push(body.ids);
      throw new Error("timeout after commit");
    },
  });
  ui.list().onPage(2);
  await ui.flush();
  await ui.list().onReadAll();
  await ui.flush();
  assert.equal(ui.list().error, "");
  assert.match(ui.bell()["aria-label"], /1 条未读/);
  assert.deepEqual(sends, [["11", "22"]]);
  assert.equal(snapshots, 2);
});

test("read-all rejects changed snapshots even if unread day count stays the same", async t => {
  let writes = 0;
  let snapshot;
  const ui = await mount(t, {
    async get(url) {
      return url.endsWith("/unread-ids") ? { batchCount: 2, ids: snapshot } : page([day(today, 2, ["1", "2"])]);
    },
    async post() { writes++; },
  });
  for (snapshot of [["1", "2", "3"], ["2", "3"]]) {
    await ui.list().onReadAll();
    await ui.flush();
    assert.match(ui.list().error, /未读通知已变化/);
    await ui.list().onRetry();
    await ui.flush();
  }
  assert.equal(writes, 0);
});

test("read-all on page two stops when another page loses one unread batch and gains one", async t => {
  let writes = 0;
  let changed = false;
  const ui = await mount(t, {
    async get(url, params) {
      if (url.endsWith("/unread-count")) return { unreadCount: 2 };
      if (url.endsWith("/unread-ids")) {
        changed = true;
        return { batchCount: 12, ids: ["11", "33"] };
      }
      const rows = params.page === 2 ? [day("2026-12-01", 2, ["11"])] : [day(today, 1, [changed ? "33" : "22"])];
      return page(rows, { page: params.page, total: 11, batchCount: changed ? 12 : 11, unreadCount: 2, unreadBatchCount: 2 });
    },
    async post() { writes++; },
  });
  ui.list().onPage(2);
  await ui.flush();
  await ui.list().onReadAll();
  await ui.flush();
  assert.equal(writes, 0);
  assert.match(ui.list().error, /未读通知已变化/);
  await ui.list().onRetry();
  await ui.flush();
  ui.list().onPage(1);
  await ui.flush();
  assert.deepEqual(ui.list().data.rows[0].unreadIds, ["33"]);
  assert.equal(writes, 0);
});

test("closing the popover while fetching a read-all snapshot prevents the write", async t => {
  let resume;
  let writes = 0;
  const ui = await mount(t, {
    async get(url) {
      if (url.endsWith("/unread-ids")) return new Promise(resolve => { resume = resolve; });
      return page([day(today, 2, ["1", "2"])]);
    },
    async post() { writes++; },
  });
  const pending = ui.list().onReadAll();
  ui.bell().onClick();
  await ui.flush();
  resume({ batchCount: 2, ids: ["1", "2"] });
  await pending;
  assert.equal(writes, 0);
  assert.equal(ui.list().data, undefined);
});
