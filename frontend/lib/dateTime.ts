const beijingTime = new Intl.DateTimeFormat("zh-CN", {
  timeZone: "Asia/Shanghai",
  year: "numeric", month: "numeric", day: "numeric",
  hour: "2-digit", minute: "2-digit", second: "2-digit", hour12: false,
});

export function formatBeijingTime(value?: string | null) {
  const timestamp = value ? Date.parse(value) : NaN;
  return Number.isFinite(timestamp) ? beijingTime.format(timestamp) : "—";
}

// 日期选择器返回本地日历日期，保留所选年月日。
export function dateText(date: Date) {
  return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, "0")}-${String(date.getDate()).padStart(2, "0")}`;
}

export const effectiveDateHint = "优先取 HR 最近一次成功推送的非空预计入职日期，缺失时使用运维补录日期，两者均无时显示“—”。";

export function formatEffectiveDate(value?: string | null) {
  return value && /^\d{4}-\d{2}-\d{2}$/.test(value) ? value : "—";
}
