import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { runInNewContext } from "node:vm";
import ts from "typescript";

const source = readFileSync(new URL("../lib/api/mailJobs.ts", import.meta.url), "utf8");
const { outputText } = ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
});

// Keep terminal results in this tab to simulate an interrupted poll. No real mail API.
function harness() {
  const stored = new Map();
  const calls = [];
  const sessionStorage = {
    getItem: key => stored.get(key),
    setItem: (key, value) => stored.set(key, value),
    removeItem: key => stored.delete(key),
  };
  const reply = (method, url) => {
    calls.push(method);
    return { state: "DONE", result: url };
  };
  const apiClient = { post: url => reply("POST", url), get: url => reply("GET", url) };
  const exports = {};
  runInNewContext(outputText, {
    exports, sessionStorage,
    require: () => ({ apiClient, createTraceId: () => String(calls.length + 1) }),
  });
  const send = (range, kind = "FORWARD", scope = "incomplete") =>
    exports.sendMailJob({ kind, scope, selection: {
      records: ["18-7", "18-8"], recipients: ["A@example.org"], ...range,
    } }, () => true);
  return { send, calls, stored };
}

test("incomplete forwards resume only for the same push date range", async () => {
  const { send, calls } = harness();
  const day = { inviteStart: "2026-12-10", inviteEnd: "2026-12-10" };
  const first = await send(day);
  assert.notEqual(await send({ ...day, inviteEnd: "2026-12-18" }), first);
  assert.notEqual(await send({ inviteStart: day.inviteStart }), await send({ inviteEnd: day.inviteEnd }));
  assert.equal(await send({ ...day, records: ["18-8", "18-7"], recipients: ["a@example.org"] }), first);
  assert.deepEqual(calls, ["POST", "POST", "POST", "POST", "GET"]);
});

test("undated forwards keep their original lookup key and other mail retains existing deduplication", async () => {
  const { send, stored } = harness();
  stored.set("mail-job:-1870937564:490836169", "old-job");
  assert.equal(await send({}), "/management/mail-jobs/old-job");
  for (const [kind, scope] of [["NOTIFY", "incomplete"], ["FORWARD", "overdue"], ["FORWARD", "failedExams"]]) {
    assert.equal(await send({}, kind, scope), await send({ inviteEnd: "2026-12-18" }, kind, scope));
  }
});
