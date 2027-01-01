import type { EffectiveDateInput, EffectiveDatePreview } from "./api";

export const entryLimit = 100;

export const effectiveDateLabels = {
  READY: "将补录", EXISTS: "已有日期，跳过", MISMATCH: "姓名与手机号不一致",
  MISSING: "未匹配到学员", DUPLICATE: "名单内重复",
};

// Excel copies cells separated by tabs. CSV may quote a name containing a comma.
function cells(line: string, number: number) {
  const separator = line.includes("\t") ? "\t" : ",";
  const fields: string[] = [];
  let value = "", quoted = false, closed = false;
  const quoteError = () => new Error(`第 ${number} 行引号格式不正确，请检查 CSV 文件。`);
  for (let i = 0; i < line.length; i++) {
    if (line[i] === '"') {
      if (quoted && line[i + 1] === '"') { value += '"'; i++; }
      else if (quoted) { quoted = false; closed = true; }
      else if (closed || value.trim()) throw quoteError();
      else quoted = true;
    } else if (!quoted && line[i] === separator) {
      fields.push(value.trim());
      value = "";
      closed = false;
    } else if (closed && line[i].trim()) throw quoteError();
    else value += line[i];
  }
  if (quoted || fields.length !== 2) throw new Error(`第 ${number} 行格式不正确，请按姓名、手机号、预计入职时间三列填写。`);
  return [...fields, value.trim()];
}

export function parseEffectiveDateList(text: string): EffectiveDateInput[] {
  const entries: EffectiveDateInput[] = [];
  let first = true;
  for (const [i, line] of text.replace(/^\uFEFF/, "").split(/\r\n?|\n/).entries()) {
    if (!line.trim()) continue;
    const [name, phone, raw] = cells(line, i + 1);
    if (first && name === "姓名" && /^手机号(码)?$/.test(phone) && /^预计入职(时间|日期)$/.test(raw)) {
      first = false;
      continue;
    }
    first = false;
    if (entries.length >= entryLimit) throw new Error(`每次最多补录 ${entryLimit} 人，请分批处理。`);
    if (!name || name.length > 100) throw new Error(`第 ${i + 1} 行请填写 1 至 100 个字符的姓名。`);
    if (!/^1\d{10}$/.test(phone)) throw new Error(`第 ${i + 1} 行请填写完整的 11 位手机号。`);
    const match = /^([1-9]\d{3})([-/])(\d{1,2})\2(\d{1,2})$/.exec(raw);
    const effectiveDate = match && `${match[1]}-${match[3].padStart(2, "0")}-${match[4].padStart(2, "0")}`;
    if (!effectiveDate || !Number.isFinite(Date.parse(effectiveDate)) ||
        new Date(effectiveDate).toISOString().slice(0, 10) !== effectiveDate)
      throw new Error(`第 ${i + 1} 行预计入职时间无效，请按 yyyy-MM-dd 填写真实日期。`);
    entries.push({ name, phone, effectiveDate });
  }
  if (!entries.length) throw new Error("请至少填写一名学员的完整信息。");
  return entries;
}

export function checkEffectiveDatePreview(entries: EffectiveDateInput[], preview: EffectiveDatePreview) {
  const { rows, ready, skipped, id, expiresAt } = preview;
  const changes = rows.filter(row => row.status === "READY");
  if (entries.length !== rows.length || ready !== changes.length || skipped !== rows.length - ready ||
      (ready > 0 && (!id || !Number.isFinite(expiresAt))) ||
      changes.some(row => !row.employeeId || row.currentDate) ||
      new Set(changes.map(row => row.employeeId)).size !== ready ||
      rows.some((row, i) => !Object.hasOwn(effectiveDateLabels, row.status) || row.effectiveDate !== entries[i].effectiveDate ||
          row.name !== entries[i].name || row.phoneTail !== entries[i].phone.slice(-4)))
    throw new Error("预览与输入的名单或日期不一致，请重新核对。");
}
