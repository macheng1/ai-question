import test from "node:test";
import assert from "node:assert/strict";
import { createPlaybackReporter, reportPlayerError, reportPlayerStall } from "../features/trainings/player-error.ts";

test("offline error is sent on reconnect with original position and no raw diagnostic URL", async t => {
  const win = new EventTarget();
  win.location = new URL("https://example.test/learning");
  t.mock.method(globalThis, "fetch", async () => { throw new TypeError("offline"); });
  const oldWindow = globalThis.window;
  globalThis.window = win;
  Object.defineProperty(navigator, "onLine", { configurable: true, value: false });
  t.after(() => { globalThis.window = oldWindow; delete navigator.onLine; });
  const media = { currentTime: 244.7, error: {code: 2, message: "net::ERR_CONNECTION_RESET https://example.test/private"},
    readyState: 2, networkState: 2 };
  await reportPlayerError("/api/video-playback/14?ticket=opaque", media);
  media.currentTime = 245;
  fetch.mock.mockImplementation(async () => new Response());
  win.dispatchEvent(new Event("online"));
  assert.equal(fetch.mock.callCount(), 2);
  const [url, options] = fetch.mock.calls[1].arguments;
  assert.equal(url.href, "https://example.test/api/video-playback/14/errors");
  const body = JSON.parse(options.body);
  assert.equal(body.detail, "ERR_CONNECTION_RESET");
  assert.equal(body.position, 244.7);
  assert.equal(body.online, false);
  assert.ok(!options.body.includes("private"));
});

test("persistent stall reports PLAYBACK_STALLED with code 0 even when media.error is null", async t => {
  const win = new EventTarget();
  win.location = new URL("https://example.test/learning");
  const fetchMock = t.mock.method(globalThis, "fetch", async () => new Response(null, { status: 204 }));
  const oldWindow = globalThis.window;
  globalThis.window = win;
  Object.defineProperty(navigator, "onLine", { configurable: true, value: true });
  t.after(() => { globalThis.window = oldWindow; delete navigator.onLine; });
  const media = { currentTime: 453.13, error: null, readyState: 2, networkState: 2 };
  await reportPlayerStall("/api/video-playback/14?ticket=opaque", media);
  assert.equal(fetchMock.mock.callCount(), 1);
  const [url, options] = fetchMock.mock.calls[0].arguments;
  assert.equal(url.href, "https://example.test/api/video-playback/14/errors");
  const body = JSON.parse(options.body);
  assert.equal(body.code, 0);
  assert.equal(body.detail, "PLAYBACK_STALLED");
  assert.equal(body.position, 453.13);
});

test("playback diagnostics deduplicate by event and measure only contiguous buffer", async t => {
  const original = globalThis.window;
  globalThis.window = { location: new URL("https://example.test") };
  t.after(() => { globalThis.window = original; });
  const send = t.mock.method(globalThis, "fetch", async () => new Response());
  const media = { currentTime: 12, buffered: { length: 2, start: i => [0, 20][i], end: i => [15, 40][i] } };
  const report = createPlaybackReporter("/video-playback/1?ticket=test", media);
  report("PROGRESS_SAVE_BLOCKED");
  report("PROGRESS_SAVE_BLOCKED");
  assert.equal(send.mock.callCount(), 1);
  const body = JSON.parse(send.mock.calls[0].arguments[1].body);
  assert.equal(body.bufferedAheadSeconds, 3);
  assert.equal(body.detail, "PROGRESS_SAVE_BLOCKED");
});
