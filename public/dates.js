// Client mirror of WarrantyPro DateService.java for instant form preview.
// Authoritative evaluations always come from the server DateService.

export function parseIsoDate(iso) {
  if (!iso || typeof iso !== "string") return null;
  const m = iso.trim().match(/^(\d{4})-(\d{2})-(\d{2})$/);
  if (!m) return null;
  const y = Number(m[1]), mo = Number(m[2]), d = Number(m[3]);
  const dt = new Date(Date.UTC(y, mo - 1, d));
  if (dt.getUTCFullYear() !== y || dt.getUTCMonth() !== mo - 1 || dt.getUTCDate() !== d) return null;
  return { y, m: mo, d };
}

export function addClampedMonths(isoStart, months) {
  const p = parseIsoDate(isoStart);
  const n = Number(months);
  if (!p || !Number.isInteger(n) || n < 1 || n > 240) return null;
  const total = p.y * 12 + (p.m - 1) + n;
  const ty = Math.floor(total / 12);
  const tm = (total % 12) + 1;
  const maxDay = new Date(Date.UTC(ty, tm, 0)).getUTCDate();
  const td = Math.min(p.d, maxDay);
  return `${ty}-${String(tm).padStart(2, "0")}-${String(td).padStart(2, "0")}`;
}

export function formatEnIn(iso, locale = "en-IN") {
  const p = parseIsoDate(iso);
  if (!p) return "—";
  const dt = new Date(Date.UTC(p.y, p.m - 1, p.d));
  return new Intl.DateTimeFormat(locale, { day: "numeric", month: "short", year: "numeric", timeZone: "UTC" }).format(dt);
}

export function formatMoneyMinor(minor, currency = "INR") {
  if (minor == null || Number.isNaN(Number(minor))) return "—";
  return new Intl.NumberFormat(currency === "INR" ? "en-IN" : "en-US", {
    style: "currency",
    currency,
    maximumFractionDigits: Number(minor) % 100 === 0 ? 0 : 2,
  }).format(Number(minor) / 100);
}

export function todayInZone(tz = "Asia/Kolkata") {
  try {
    return new Intl.DateTimeFormat("en-CA", { timeZone: tz, year: "numeric", month: "2-digit", day: "2-digit" }).format(new Date());
  } catch {
    return new Intl.DateTimeFormat("en-CA", { year: "numeric", month: "2-digit", day: "2-digit" }).format(new Date());
  }
}
