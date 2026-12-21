import assert from "node:assert/strict";
import test from "node:test";
import { pollWhenVisible } from "../features/notifications/polling.ts";

function browser(t, hidden = false) {
  globalThis.document = Object.assign(new EventTarget(), { hidden });
  globalThis.window = globalThis;
  t.mock.timers.enable({ apis: ["setTimeout"] });
  t.after(() => {
    delete globalThis.document;
    delete globalThis.window;
  });
  return value => {
    document.hidden = value;
    document.dispatchEvent(new Event("visibilitychange"));
  };
}

test("load immediately, recover from network errors and stop polling on logout", async t => {
  const hidden = browser(t);
  let calls = 0;
  const stop = pollWhenVisible(async () => {
    if (++calls === 1) throw new Error("offline");
  });
  assert.equal(calls, 1);
  await Promise.resolve();
  t.mock.timers.tick(59_999);
  assert.equal(calls, 1);
  t.mock.timers.tick(1);
  assert.equal(calls, 2);
  await Promise.resolve();
  stop();
  hidden(false);
  t.mock.timers.tick(120_000);
  assert.equal(calls, 2);
});

test("hidden tabs cancel stale requests and resume once without overlapping polls", async t => {
  const hidden = browser(t, true);
  const requests = [];
  const stop = pollWhenVisible(signal => new Promise(resolve => requests.push({ signal, resolve })));
  assert.equal(requests.length, 0);
  hidden(false);
  t.mock.timers.tick(120_000);
  assert.equal(requests.length, 1);
  hidden(true);
  assert.equal(requests[0].signal.aborted, true);
  requests[0].resolve();
  await Promise.resolve();
  t.mock.timers.tick(120_000);
  assert.equal(requests.length, 1);
  hidden(false);
  assert.equal(requests.length, 2);
  stop();
  assert.equal(requests[1].signal.aborted, true);
  requests[1].resolve();
  await Promise.resolve();
  t.mock.timers.tick(120_000);
  assert.equal(requests.length, 2);
});

test("a fresh list or a successful read already includes the count and skips the first poll", t => {
  const hidden = browser(t);
  let calls = 0;
  const stop = pollWhenVisible(async () => { calls++; }, false);
  assert.equal(calls, 0);
  hidden(true);
  t.mock.timers.tick(65_000);
  assert.equal(calls, 0);
  hidden(false);
  assert.equal(calls, 1);
  stop();
});
