import test from "node:test";
import assert from "node:assert/strict";
import { reportPlayerError } from "../features/trainings/player-error.ts";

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
