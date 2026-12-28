import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import ts from "typescript";
import { reportFilters } from "../features/dashboard/report.ts";

const Pagination = createRequire(import.meta.url)("@douyinfe/semi-foundation/lib/cjs/pagination/foundation").default;
const source = readFileSync(new URL("../features/dashboard/components/ExamHistoryModal.tsx", import.meta.url), "utf8");
const { outputText } = ts.transpileModule(source, { compilerOptions: { jsx: ts.JsxEmit.ReactJSX, module: ts.ModuleKind.CommonJS } });

// Render the modal's table props and exercise the installed Semi pagination callback sequence.
function history(page, pageSize, compact = false) {
  const params = { employeeId: 18, effectiveStart: "2026-12-01", page, pageSize };
  const data = { page, pageSize, total: 62, rows: [] };
  let next = params;
  const jsx = (_, props) => props;
  const mocks = {
    react: {
      useEffect() {},
      useState(initial) {
        if (typeof initial === "function") return [params, update => { next = typeof update === "function" ? update(next) : update; }];
        return [initial === undefined ? data : initial];
      },
    },
    "react/jsx-runtime": { jsx, jsxs: jsx },
    "@douyinfe/semi-ui": {},
    "@/lib/hooks/useCompactViewport": { useCompactViewport: () => compact },
    "../report": { reportFilters },
  };
  const exports = {};
  new Function("require", "exports", outputText)(key => mocks[key], exports);
  const table = exports.ExamHistoryModal({ row: { name: "王某", employeeId: 18 }, query: params }).children;
  const p = table.pagination;
  const pager = new Pagination({
    getStates: () => p, getProps: () => p,
    updatePageSize() {}, notifyChange() {},
    notifyPageSizeChange: p.onPageSizeChange,
    notifyPageChange: p.onPageChange,
  });
  pager.updatePage = () => {}; // No DOM is mounted.
  return { table, pager, current: () => next, params };
}

test("exam history page size resets to the first page without restoring the old size", () => {
  for (const [page, from, to] of [[1, 10, 20], [2, 10, 20], [3, 10, 20], [4, 10, 50], [2, 50, 10]]) {
    const h = history(page, from);
    h.pager.changePageSize(to);
    assert.deepEqual(h.current(), { ...h.params, page: 1, pageSize: to });
  }
});

test("exam history normal paging preserves the scope and size, with status fixed on both layouts", () => {
  for (const compact of [false, true]) {
    const h = history(1, 20, compact);
    h.pager.goPage(2);
    assert.deepEqual(h.current(), { ...h.params, page: 2 });
    assert.equal(h.table.pagination.showSizeChanger, !compact);
    const status = h.table.columns.at(-1);
    assert.equal(status.title, "考试状态");
    assert.equal(status.fixed, "right");
  }
});
