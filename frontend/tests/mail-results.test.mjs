import test from "node:test";
import assert from "node:assert/strict";
import { matchesSelection, splitDeliveryIssues } from "../lib/api/mailResults.ts";

test("same count cannot substitute a different employee or duplicate", () => {
  const results = [7, 8].map(employeeId => ({ employeeId }));
  assert.equal(matchesSelection([8, 7], results), true);
  assert.equal(matchesSelection([7, 9], results), false);
  assert.equal(matchesSelection([7, 8], [results[0], results[0]]), false);
});
test("timeouts never enter the forward retry list", () => {
  const pending = { email: "a@example.org", uncertain: true };
  const failed = { email: "b@example.org", uncertain: false };
  assert.deepEqual(splitDeliveryIssues([pending]), { retry: [], unknown: 1 });
  assert.deepEqual(splitDeliveryIssues([pending, failed]), { retry: [failed], unknown: 1 });
});
