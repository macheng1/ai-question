const beijingTime = new Intl.DateTimeFormat("zh-CN", {
  timeZone: "Asia/Shanghai",
  year: "numeric", month: "numeric", day: "numeric",
  hour: "2-digit", minute: "2-digit", second: "2-digit", hour12: false,
});

export function formatBeijingTime(value?: string | null) {
  const timestamp = value ? Date.parse(value) : NaN;
  return Number.isFinite(timestamp) ? beijingTime.format(timestamp) : "—";
}

// 日期选择器返回本地日历日期，保留所选年月日，由服务端按北京时间划分范围。
export function dateText(date: Date) {
  return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, "0")}-${String(date.getDate()).padStart(2, "0")}`;
}

export const pushTimeHint = "显示筛选范围内该学员最近一次成功推送的时间（北京时间）。同批其他学员推送失败不影响此记录。";
