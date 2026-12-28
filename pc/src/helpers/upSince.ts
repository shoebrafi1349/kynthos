const DAYS = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];
const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
const MS_PER_DAY = 86_400_000;

function pad(n: number): string {
  return String(n).padStart(2, "0");
}

function dayNumber(d: Date): number {
  return Math.round(Date.UTC(d.getFullYear(), d.getMonth(), d.getDate()) / MS_PER_DAY);
}

/** "today, 9:12", "yesterday, 22:40" or "Mon 3 Nov, 9:12", in local time. */
export function upSince(bootUnix: number, now: Date = new Date()): string {
  const boot = new Date(bootUnix * 1000);
  const time = `${boot.getHours()}:${pad(boot.getMinutes())}`;
  const ago = dayNumber(now) - dayNumber(boot);
  if (ago <= 0) return `today, ${time}`;
  if (ago === 1) return `yesterday, ${time}`;
  return `${DAYS[boot.getDay()]} ${boot.getDate()} ${MONTHS[boot.getMonth()]}, ${time}`;
}

/** "9.8 of 16 GB". */
export function memoryText(usedBytes: number, totalBytes: number): string {
  const g = (b: number) => (b / 1024 ** 3).toFixed(1).replace(/\.0$/, "");
  return `${g(usedBytes)} of ${g(totalBytes)} GB`;
}

/** "played 3 days ago" or "not played yet", for the free-up-space list. */
export function lastPlayedText(iso: string | null, now: Date = new Date()): string {
  if (!iso) return "not played yet";
  const then = new Date(iso);
  if (Number.isNaN(then.getTime())) return "not played yet";
  const days = dayNumber(now) - dayNumber(then);
  if (days <= 0) return "played today";
  if (days === 1) return "played yesterday";
  if (days < 60) return `played ${days} days ago`;
  return `played ${Math.round(days / 30)} months ago`;
}
