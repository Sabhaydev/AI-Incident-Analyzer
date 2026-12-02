// Small presentation helpers shared by templates (pure functions keep templates readable).

export function timeAgo(iso?: string | null): string {
  if (!iso) return '—';
  const diff = Date.now() - new Date(iso).getTime();
  const s = Math.round(diff / 1000);
  if (s < 0) return 'just now';
  if (s < 45) return `${s}s ago`;
  const m = Math.round(s / 60);
  if (m < 60) return `${m}m ago`;
  const h = Math.round(m / 60);
  if (h < 24) return `${h}h ago`;
  const d = Math.round(h / 24);
  return `${d}d ago`;
}

export function duration(seconds?: number | null): string {
  if (seconds === null || seconds === undefined) return '—';
  const s = Math.max(0, Math.round(seconds));
  if (s < 60) return `${s}s`;
  const m = Math.floor(s / 60);
  if (m < 60) return `${m}m ${s % 60 ? (s % 60) + 's' : ''}`.trim();
  const h = Math.floor(m / 60);
  if (h < 48) return `${h}h ${m % 60}m`;
  return `${Math.floor(h / 24)}d ${h % 24}h`;
}

export function clock(iso?: string | null, withDate = false): string {
  if (!iso) return '—';
  const d = new Date(iso);
  const time = d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false });
  if (!withDate) return time;
  return `${d.toLocaleDateString([], { month: 'short', day: 'numeric' })} ${time}`;
}

export function dateTime(iso?: string | null): string {
  if (!iso) return '—';
  return new Date(iso).toLocaleString([], { year: 'numeric', month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false });
}

export function pct(v?: number | null, digits = 1): string {
  if (v === null || v === undefined || Number.isNaN(v)) return '—';
  return `${(v * 100).toFixed(digits)}%`;
}

export function compact(n?: number | null): string {
  if (n === null || n === undefined) return '—';
  if (Math.abs(n) >= 1_000_000) return (n / 1_000_000).toFixed(1) + 'M';
  if (Math.abs(n) >= 10_000) return (n / 1000).toFixed(0) + 'k';
  if (Math.abs(n) >= 1000) return (n / 1000).toFixed(1) + 'k';
  return String(Math.round(n * 10) / 10);
}

export function sevClass(sev?: string | null): string {
  return (sev ?? '').toLowerCase();
}

export function statusClass(status?: string | null): string {
  switch (status) {
    case 'OPEN': return 'danger';
    case 'ACKNOWLEDGED': return 'warn';
    case 'INVESTIGATING': return 'violet';
    case 'MITIGATED': return 'info';
    case 'RESOLVED': return 'ok';
    default: return '';
  }
}

export function healthClass(h?: string | null): string {
  switch (h) {
    case 'HEALTHY': return 'ok';
    case 'DEGRADED': return 'warn';
    case 'CRITICAL': return 'danger';
    default: return '';
  }
}

export function relationLabel(r?: string | null): string {
  switch (r) {
    case 'ROOT_CAUSE_CANDIDATE': return 'Root-cause candidate';
    case 'TRIGGER': return 'Trigger';
    case 'SAME_TRACE': return 'Same trace';
    case 'SAME_FINGERPRINT': return 'Same error';
    case 'DEPENDENCY': return 'Dependency';
    case 'CONTINUATION': return 'Continuation';
    default: return r ?? '';
  }
}

export function relationClass(r?: string | null): string {
  switch (r) {
    case 'ROOT_CAUSE_CANDIDATE': return 'danger';
    case 'TRIGGER': return 'warn';
    case 'SAME_TRACE': return 'violet';
    case 'DEPENDENCY': return 'info';
    default: return '';
  }
}

export function titleCase(s?: string | null): string {
  if (!s) return '';
  return s.toLowerCase().replace(/_/g, ' ').replace(/\b\w/g, c => c.toUpperCase());
}

export function shortException(e?: string | null): string {
  if (!e) return '';
  const i = e.lastIndexOf('.');
  return i >= 0 ? e.slice(i + 1) : e;
}
