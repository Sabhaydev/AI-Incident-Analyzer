import { ChangeDetectionStrategy, Component, computed, input, signal } from '@angular/core';
import { SeriesPoint } from '../core/models';
import { clock } from '../core/format';

/** Lightweight SVG time-series chart: total events (area) with errors and warnings overlaid. */
@Component({
  selector: 'app-area-chart',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="chart" (mouseleave)="hover.set(null)">
      <svg [attr.viewBox]="'0 0 ' + W + ' ' + H" preserveAspectRatio="none" (mousemove)="onMove($event)">
        <defs>
          <linearGradient id="gTotal" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0%" stop-color="var(--accent)" stop-opacity="0.35" />
            <stop offset="100%" stop-color="var(--accent)" stop-opacity="0" />
          </linearGradient>
          <linearGradient id="gErr" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0%" stop-color="var(--danger)" stop-opacity="0.45" />
            <stop offset="100%" stop-color="var(--danger)" stop-opacity="0.02" />
          </linearGradient>
        </defs>
        @for (g of gridLines(); track g.y) {
          <line [attr.x1]="0" [attr.x2]="W" [attr.y1]="g.y" [attr.y2]="g.y" class="grid" />
        }
        <path [attr.d]="geometry().totalArea" fill="url(#gTotal)" />
        <path [attr.d]="geometry().totalLine" class="line total" />
        <path [attr.d]="geometry().errArea" fill="url(#gErr)" />
        <path [attr.d]="geometry().errLine" class="line err" />
        <path [attr.d]="geometry().warnLine" class="line warn" />
        @if (hover(); as h) {
          <line [attr.x1]="h.x" [attr.x2]="h.x" y1="0" [attr.y2]="H" class="cursor" />
        }
      </svg>
      <div class="axis">
        @for (l of labels(); track l.x) { <span [style.left.%]="l.x">{{ l.text }}</span> }
      </div>
      <div class="ymax">{{ geometry().max }}</div>
      @if (hover(); as h) {
        <div class="tip" [style.left.%]="(h.x / W) * 100">
          <div class="strong">{{ h.time }}</div>
          <div><span class="sw" style="background: var(--accent)"></span>{{ h.p.total }} events</div>
          <div><span class="sw" style="background: var(--danger)"></span>{{ h.p.errors }} errors</div>
          <div><span class="sw" style="background: var(--warn)"></span>{{ h.p.warnings }} warnings</div>
        </div>
      }
    </div>`,
  styles: [`
    .chart { position: relative; height: var(--h, 200px); padding-bottom: 20px; }
    svg { width: 100%; height: 100%; display: block; overflow: visible; }
    .grid { stroke: var(--border); stroke-width: 1; vector-effect: non-scaling-stroke; stroke-dasharray: 3 4; }
    .line { fill: none; stroke-width: 2; vector-effect: non-scaling-stroke; stroke-linejoin: round; }
    .line.total { stroke: var(--accent); }
    .line.err { stroke: var(--danger); }
    .line.warn { stroke: var(--warn); stroke-width: 1.5; stroke-dasharray: 4 3; opacity: 0.8; }
    .cursor { stroke: var(--muted); stroke-width: 1; vector-effect: non-scaling-stroke; }
    .axis { position: absolute; left: 0; right: 0; bottom: 0; height: 16px; font-size: 11px; color: var(--faint); }
    .axis span { position: absolute; transform: translateX(-50%); white-space: nowrap; }
    .ymax { position: absolute; top: -2px; left: 4px; font-size: 11px; color: var(--faint); }
    .tip { position: absolute; top: 8px; transform: translateX(-50%); background: var(--panel-2); border: 1px solid var(--border-strong);
      border-radius: 6px; padding: 6px 10px; font-size: 12px; pointer-events: none; box-shadow: var(--shadow); white-space: nowrap; z-index: 2; }
    .sw { display: inline-block; width: 8px; height: 8px; border-radius: 2px; margin-right: 6px; }
  `],
})
export class AreaChartComponent {
  readonly points = input<SeriesPoint[]>([]);
  protected readonly W = 1000;
  protected readonly H = 200;
  protected readonly hover = signal<{ x: number; p: SeriesPoint; time: string } | null>(null);

  protected readonly geometry = computed(() => {
    const pts = this.points();
    const max = Math.max(5, ...pts.map(p => p.total));
    const n = Math.max(pts.length - 1, 1);
    const x = (i: number) => (i / n) * this.W;
    const y = (v: number) => this.H - (v / max) * (this.H - 8);
    const line = (key: 'total' | 'errors' | 'warnings') => pts.map((p, i) => `${i ? 'L' : 'M'}${x(i).toFixed(1)},${y(p[key]).toFixed(1)}`).join(' ');
    const area = (key: 'total' | 'errors') => pts.length ? `${line(key)} L${this.W},${this.H} L0,${this.H} Z` : '';
    return { max, totalLine: line('total'), totalArea: area('total'), errLine: line('errors'), errArea: area('errors'), warnLine: line('warnings') };
  });

  protected readonly gridLines = computed(() => [0.25, 0.5, 0.75].map(f => ({ y: this.H * f })));

  protected readonly labels = computed(() => {
    const pts = this.points();
    if (pts.length < 2) return [];
    const step = Math.max(1, Math.floor(pts.length / 6));
    const out: { x: number; text: string }[] = [];
    for (let i = 0; i < pts.length; i += step) {
      out.push({ x: (i / (pts.length - 1)) * 100, text: clock(pts[i].t).slice(0, 5) });
    }
    return out.filter(l => l.x > 3 && l.x < 97);
  });

  protected onMove(e: MouseEvent): void {
    const pts = this.points();
    if (!pts.length) return;
    const rect = (e.currentTarget as SVGElement).getBoundingClientRect();
    const ratio = Math.min(1, Math.max(0, (e.clientX - rect.left) / rect.width));
    const i = Math.round(ratio * (pts.length - 1));
    this.hover.set({ x: (i / Math.max(pts.length - 1, 1)) * this.W, p: pts[i], time: clock(pts[i].t) });
  }
}
