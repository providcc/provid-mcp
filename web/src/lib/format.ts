export function formatDate(value?: string | number | null): string {
  if (value === null || value === undefined || value === "") return "—";
  const date = typeof value === "number" ? new Date(value) : new Date(value);
  if (Number.isNaN(date.getTime())) return String(value);
  return date.toLocaleString("zh-CN", {
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hour12: false,
  });
}

export function relativeTime(value?: string | number | null): string {
  if (value === null || value === undefined || value === "") return "—";
  const time = typeof value === "number" ? value : new Date(value).getTime();
  if (Number.isNaN(time)) return String(value);
  const diff = Date.now() - time;
  const abs = Math.abs(diff);
  if (abs < 60_000) return diff >= 0 ? "刚刚" : "片刻后";
  if (abs < 3_600_000) return `${Math.round(abs / 60_000)} 分钟${diff >= 0 ? "前" : "后"}`;
  if (abs < 86_400_000) return `${Math.round(abs / 3_600_000)} 小时${diff >= 0 ? "前" : "后"}`;
  if (abs < 7 * 86_400_000) return `${Math.round(abs / 86_400_000)} 天${diff >= 0 ? "前" : "后"}`;
  return formatDate(time);
}

export function formatDuration(ms?: number | null): string {
  if (ms === null || ms === undefined) return "—";
  if (ms < 1000) return `${Math.round(ms)} ms`;
  if (ms < 60_000) return `${(ms / 1000).toFixed(ms < 10_000 ? 1 : 0)} s`;
  return `${Math.floor(ms / 60_000)} 分 ${Math.round((ms % 60_000) / 1000)} 秒`;
}

export function formatNumber(value?: number | null): string {
  if (value === null || value === undefined) return "0";
  return new Intl.NumberFormat("zh-CN").format(value);
}
