import { compact, duration, pct, relationLabel, shortException, timeAgo } from './format';

describe('format helpers', () => {
  it('formats durations compactly', () => {
    expect(duration(42)).toBe('42s');
    expect(duration(125)).toBe('2m 5s');
    expect(duration(3 * 3600 + 120)).toBe('3h 2m');
    expect(duration(null)).toBe('—');
  });

  it('formats relative times', () => {
    expect(timeAgo(new Date(Date.now() - 5 * 60_000).toISOString())).toBe('5m ago');
    expect(timeAgo(undefined)).toBe('—');
  });

  it('formats numbers and percentages', () => {
    expect(compact(1530)).toBe('1.5k');
    expect(compact(25_000)).toBe('25k');
    expect(pct(0.1638, 2)).toBe('16.38%');
  });

  it('humanises domain values', () => {
    expect(shortException('java.sql.SQLTransientConnectionException')).toBe('SQLTransientConnectionException');
    expect(relationLabel('ROOT_CAUSE_CANDIDATE')).toBe('Root-cause candidate');
  });
});
