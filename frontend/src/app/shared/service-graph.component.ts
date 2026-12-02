import { ChangeDetectionStrategy, Component, computed, input, output } from '@angular/core';
import { GraphNode } from '../core/models';

interface Placed extends GraphNode { x: number; y: number; level: number; }

/**
 * Layered dependency graph (callers on the left, dependencies on the right). Highlighting shows which services
 * an incident touches and marks the suspected origin.
 */
@Component({
  selector: 'app-service-graph',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (layout().nodes.length) {
      <svg [attr.viewBox]="'0 0 ' + layout().width + ' ' + layout().height" class="graph" [style.max-height.px]="maxHeight()"
           [style.min-width.px]="layout().width * 0.8">
        <defs>
          <marker id="arrow" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">
            <path d="M 0 0 L 10 5 L 0 10 z" fill="var(--border-strong)" />
          </marker>
          <marker id="arrowHot" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">
            <path d="M 0 0 L 10 5 L 0 10 z" fill="var(--danger)" />
          </marker>
        </defs>
        @for (e of layout().edges; track e.key) {
          <path [attr.d]="e.d" [class]="'edge' + (e.hot ? ' hot' : '') + (e.dim ? ' dim' : '')"
                [attr.marker-end]="e.hot ? 'url(#arrowHot)' : 'url(#arrow)'" />
        }
        @for (n of layout().nodes; track n.id) {
          <g [attr.transform]="'translate(' + n.x + ',' + n.y + ')'" class="node" [class.dim]="isDim(n)"
             [class.origin]="n.name === origin()" [class.hl]="isHighlighted(n)" (click)="nodeClick.emit(n)">
            <rect [attr.width]="NW" [attr.height]="NH" rx="8" [attr.class]="'box ' + n.health.toLowerCase()" />
            <circle cx="14" [attr.cy]="NH / 2" r="4.5" [attr.class]="'dot ' + n.health.toLowerCase()" />
            <text x="26" [attr.y]="NH / 2 - 3" class="name">{{ n.name }}</text>
            <text x="26" [attr.y]="NH / 2 + 11" class="meta">{{ n.criticality.toLowerCase() }} · {{ (n.errorRate * 100).toFixed(1) }}% err</text>
            @if (n.activeIncidents > 0) {
              <g [attr.transform]="'translate(' + (NW - 14) + ',0)'">
                <circle r="9" cx="0" cy="0" class="inc" />
                <text x="0" y="3.5" class="inc-text">{{ n.activeIncidents }}</text>
              </g>
            }
            @if (n.name === origin()) {
              <text [attr.x]="NW / 2" [attr.y]="NH + 14" class="origin-label">suspected origin</text>
            }
          </g>
        }
      </svg>
    } @else {
      <div class="empty"><span class="muted">No services registered yet.</span></div>
    }`,
  styles: [`
    :host { display: block; overflow-x: auto; }
    .graph { width: 100%; height: auto; display: block; }
    .edge { fill: none; stroke: var(--border-strong); stroke-width: 1.5; }
    .edge.hot { stroke: var(--danger); stroke-width: 2; stroke-dasharray: 6 4; animation: dash 1.2s linear infinite; }
    .edge.dim { opacity: 0.25; }
    .node { cursor: pointer; transition: opacity 0.2s; }
    .node.dim { opacity: 0.3; }
    .box { fill: var(--panel-2); stroke: var(--border-strong); stroke-width: 1.2; transition: stroke 0.2s; }
    .node:hover .box { stroke: var(--accent); }
    .node.hl .box { stroke: var(--warn); }
    .node.origin .box { stroke: var(--danger); stroke-width: 2; filter: drop-shadow(0 0 8px rgba(244, 63, 94, 0.55)); }
    .box.critical { fill: rgba(244, 63, 94, 0.08); }
    .box.degraded { fill: rgba(245, 158, 11, 0.06); }
    .dot.healthy { fill: var(--ok); } .dot.degraded { fill: var(--warn); } .dot.critical { fill: var(--danger); } .dot.idle { fill: var(--faint); }
    .name { fill: var(--text-strong); font-size: 12.5px; font-weight: 600; font-family: var(--font); }
    .meta { fill: var(--muted); font-size: 10.5px; font-family: var(--font); }
    .inc { fill: var(--danger); }
    .inc-text { fill: #fff; font-size: 10px; font-weight: 700; text-anchor: middle; font-family: var(--font); }
    .origin-label { fill: var(--danger); font-size: 10px; font-weight: 600; text-anchor: middle; text-transform: uppercase; letter-spacing: 0.06em; font-family: var(--font); }
    @keyframes dash { to { stroke-dashoffset: -20; } }
  `],
})
export class ServiceGraphComponent {
  readonly nodes = input<GraphNode[]>([]);
  readonly edges = input<{ from: string; to: string }[]>([]);
  readonly highlight = input<string[] | null>(null);
  readonly origin = input<string | null>(null);
  readonly maxHeight = input<number>(520);
  readonly nodeClick = output<GraphNode>();

  protected readonly NW = 168;
  protected readonly NH = 44;
  private readonly COL = 230;
  private readonly ROW = 70;

  protected isHighlighted(n: GraphNode): boolean {
    const h = this.highlight();
    return !!h && h.includes(n.name);
  }

  protected isDim(n: GraphNode): boolean {
    const h = this.highlight();
    return !!h && h.length > 0 && !h.includes(n.name);
  }

  protected readonly layout = computed(() => {
    const nodes = this.nodes();
    const edges = this.edges().filter(e => nodes.some(n => n.id === e.from) && nodes.some(n => n.id === e.to));
    const level = new Map<string, number>(nodes.map(n => [n.id, 0]));
    // Longest-path layering: a dependency sits one column to the right of its deepest caller.
    for (let iter = 0; iter < nodes.length; iter++) {
      let changed = false;
      for (const e of edges) {
        const want = (level.get(e.from) ?? 0) + 1;
        if (want > (level.get(e.to) ?? 0) && want < nodes.length) { level.set(e.to, want); changed = true; }
      }
      if (!changed) break;
    }
    const columns = new Map<number, GraphNode[]>();
    for (const n of nodes) {
      const l = level.get(n.id) ?? 0;
      columns.set(l, [...(columns.get(l) ?? []), n]);
    }
    const levels = [...columns.keys()].sort((a, b) => a - b);
    const maxRows = Math.max(...[...columns.values()].map(c => c.length), 1);
    const height = maxRows * this.ROW + 30;
    const placed = new Map<string, Placed>();
    for (const l of levels) {
      let col = columns.get(l)!;
      // Barycentre ordering against callers already placed reduces edge crossings.
      col = [...col].sort((a, b) => this.bary(a.id, edges, placed) - this.bary(b.id, edges, placed) || a.name.localeCompare(b.name));
      const offset = (height - col.length * this.ROW) / 2;
      col.forEach((n, i) => placed.set(n.id, { ...n, level: l, x: 10 + l * this.COL, y: offset + i * this.ROW + 8 }));
    }
    const h = this.highlight();
    const edgePaths = edges.map(e => {
      const a = placed.get(e.from)!;
      const b = placed.get(e.to)!;
      const x1 = a.x + this.NW, y1 = a.y + this.NH / 2, x2 = b.x - 4, y2 = b.y + this.NH / 2;
      const mx = (x1 + x2) / 2;
      const hot = !!h && h.includes(a.name) && h.includes(b.name);
      const dim = !!h && h.length > 0 && !hot;
      return { key: e.from + e.to, d: `M${x1},${y1} C${mx},${y1} ${mx},${y2} ${x2},${y2}`, hot, dim };
    });
    const width = 20 + (levels.length ? Math.max(...levels) : 0) * this.COL + this.NW;
    return { nodes: [...placed.values()], edges: edgePaths, width, height };
  });

  private bary(id: string, edges: { from: string; to: string }[], placed: Map<string, Placed>): number {
    const ys = edges.filter(e => e.to === id && placed.has(e.from)).map(e => placed.get(e.from)!.y);
    return ys.length ? ys.reduce((a, b) => a + b, 0) / ys.length : 0;
  }
}
