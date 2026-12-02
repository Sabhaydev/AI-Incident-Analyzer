import { ChangeDetectionStrategy, Component, OnInit, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';
import { ApiService } from '../../core/api.service';
import { AuthService } from '../../core/auth.service';
import { compact, pct, timeAgo } from '../../core/format';
import { apiError } from '../../core/http';
import { Criticality, GraphNode, Service, ServiceGraph } from '../../core/models';
import { ToastService } from '../../core/toast.service';
import { HealthBadgeComponent } from '../../shared/badges';
import { IconComponent } from '../../shared/icon.component';
import { ServiceGraphComponent } from '../../shared/service-graph.component';

const THRESHOLDS = [
  { key: 'errorBurstThreshold', label: 'Error burst (errors / window)', placeholder: '10' },
  { key: 'http5xxThreshold', label: 'HTTP 5xx spike (responses / window)', placeholder: '8' },
  { key: 'repeatedFingerprintThreshold', label: 'Repeated failure (same error / window)', placeholder: '6' },
  { key: 'baselineMultiplier', label: 'Baseline multiplier (× normal rate)', placeholder: '5' },
  { key: 'latencyP95ThresholdMs', label: 'Latency p95 threshold (ms)', placeholder: '2000' },
];

@Component({
  selector: 'app-services',
  imports: [FormsModule, IconComponent, HealthBadgeComponent, ServiceGraphComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="page">
      <div class="page-header">
        <div>
          <h1>Services</h1>
          <p class="subtitle">Service registry and dependency graph used for correlation and causal ranking. New services register themselves on first log.</p>
        </div>
        <div class="actions">
          <div class="segmented">
            @for (w of [15, 60, 1440]; track w) { <button [class.active]="window() === w" (click)="setWindow(w)">{{ w === 1440 ? '24h' : w + 'm' }}</button> }
          </div>
          @if (auth.canWrite()) { <button class="btn primary" (click)="createOpen.set(true)"><app-icon name="plus" [size]="14" /> Register service</button> }
        </div>
      </div>

      <div class="card mb-16">
        <div class="card-header">
          <h2><app-icon name="git" /> Dependency topology</h2>
          <span class="hint">Callers on the left, dependencies on the right · click a service for details</span>
        </div>
        <div class="card-body">
          <app-service-graph [nodes]="graph()?.nodes ?? []" [edges]="graph()?.edges ?? []" [maxHeight]="560" (nodeClick)="selectNode($event)" />
        </div>
      </div>

      <div class="card flush">
        <div class="table-wrap">
          <table class="table">
            <thead><tr><th>Service</th><th>Health</th><th>Criticality</th><th>Owner</th><th class="right">Events</th><th class="right">Error rate</th><th class="right">5xx</th><th class="right">p95</th><th>Incidents</th><th>Last seen</th></tr></thead>
            <tbody>
              @for (s of sorted(); track s.id) {
                <tr class="clickable" [class.selected]="selected()?.id === s.id" (click)="select(s)">
                  <td><div class="strong">{{ s.name }}</div><div class="tiny muted">{{ s.environment }}</div></td>
                  <td><app-health [value]="s.stats?.health ?? 'IDLE'" /></td>
                  <td><span [class]="'badge ' + critClass(s.criticality)">{{ s.criticality }}</span></td>
                  <td class="small">{{ s.ownerTeam ?? '—' }}</td>
                  <td class="right small">{{ fmt.compact(s.stats?.total) }}</td>
                  <td class="right small" [class.bad]="(s.stats?.errorRate ?? 0) >= 0.05">{{ fmt.pct(s.stats?.errorRate, 2) }}</td>
                  <td class="right small">{{ s.stats?.http5xx ?? 0 }}</td>
                  <td class="right small mono">{{ s.stats?.p95LatencyMs ? s.stats?.p95LatencyMs + 'ms' : '—' }}</td>
                  <td>@if (s.stats?.activeIncidents) { <span class="badge danger">{{ s.stats?.activeIncidents }} active</span> } @else { <span class="faint small">—</span> }</td>
                  <td class="small muted nowrap">{{ fmt.timeAgo(s.lastSeenAt) }}</td>
                </tr>
              }
            </tbody>
          </table>
        </div>
      </div>
    </div>

    @if (selected(); as s) {
      <div class="drawer-backdrop" (click)="selected.set(null)"></div>
      <aside class="drawer" role="dialog" [attr.aria-label]="s.name">
        <header>
          <div>
            <div class="row"><h2>{{ s.name }}</h2><app-health [value]="s.stats?.health ?? 'IDLE'" /></div>
            <div class="small muted mt-8">{{ s.description || 'No description' }}</div>
          </div>
          <button class="btn ghost icon" (click)="selected.set(null)" aria-label="Close"><app-icon name="x" /></button>
        </header>
        <div class="body stack-lg">
          <div class="grid grid-3 mini-stats">
            <div class="card stat"><span class="label">Error rate</span><span class="value">{{ fmt.pct(s.stats?.errorRate, 1) }}</span></div>
            <div class="card stat"><span class="label">p95 latency</span><span class="value">{{ s.stats?.p95LatencyMs ?? '—' }}<small>ms</small></span></div>
            <div class="card stat"><span class="label">Events</span><span class="value">{{ fmt.compact(s.stats?.total) }}</span></div>
          </div>

          <div>
            <div class="section-title">Ownership</div>
            <div class="grid grid-2">
              <div class="field"><label>Owner team</label><input class="input" [(ngModel)]="form.ownerTeam" [disabled]="!auth.canWrite()" /></div>
              <div class="field"><label>Criticality</label>
                <select class="select" [(ngModel)]="form.criticality" [disabled]="!auth.canWrite()">
                  @for (c of criticalities; track c) { <option [value]="c">{{ c }}</option> }
                </select>
              </div>
            </div>
            <div class="field mt-12"><label>Description</label><textarea class="textarea" [(ngModel)]="form.description" [disabled]="!auth.canWrite()"></textarea></div>
          </div>

          <div>
            <div class="section-title">Depends on</div>
            <div class="row wrap">
              @for (d of s.dependsOn; track d.id) {
                <span class="chip">{{ d.name }}
                  @if (auth.canWrite()) { <button class="x" (click)="removeDep(s, d.id)" [attr.aria-label]="'Remove ' + d.name"><app-icon name="x" [size]="11" /></button> }
                </span>
              } @empty { <span class="small faint">No dependencies declared.</span> }
            </div>
            @if (auth.canWrite()) {
              <div class="row mt-8">
                <select class="select grow" [(ngModel)]="newDep" aria-label="Add dependency">
                  <option value="">Add a dependency…</option>
                  @for (o of candidates(); track o.id) { <option [value]="o.id">{{ o.name }}</option> }
                </select>
                <button class="btn" [disabled]="!newDep" (click)="addDep(s)">Add</button>
              </div>
            }
            <div class="section-title mt-16">Used by</div>
            <div class="row wrap">
              @for (d of s.dependents; track d.id) { <span class="chip">{{ d.name }}</span> } @empty { <span class="small faint">Nothing depends on this service.</span> }
            </div>
          </div>

          <div>
            <div class="section-title">Detection thresholds</div>
            <p class="small muted mb-12">Override global defaults for this service. Leave blank to inherit. Applied to new events immediately.</p>
            <label class="switch mb-12"><input type="checkbox" [(ngModel)]="form.enabled" [disabled]="!auth.canWrite()" /><span class="track"></span> Detection enabled</label>
            <div class="grid grid-2">
              @for (t of thresholds; track t.key) {
                <div class="field"><label>{{ t.label }}</label>
                  <input class="input" type="number" min="0" [placeholder]="t.placeholder" [(ngModel)]="form.thresholds[t.key]" [disabled]="!auth.canWrite()" />
                </div>
              }
            </div>
          </div>

          @if (auth.canWrite()) {
            <div class="row"><div class="grow"></div><button class="btn primary" [disabled]="saving()" (click)="save(s)">Save changes</button></div>
          }
        </div>
      </aside>
    }

    @if (createOpen()) {
      <div class="modal-backdrop" (click)="createOpen.set(false)">
        <div class="modal" (click)="$event.stopPropagation()" role="dialog">
          <header><h2>Register service</h2></header>
          <div class="body">
            <div class="grid grid-2">
              <div class="field"><label>Name</label><input class="input" [(ngModel)]="create.name" placeholder="checkout-api" /></div>
              <div class="field"><label>Environment</label><input class="input" [(ngModel)]="create.environment" /></div>
              <div class="field"><label>Owner team</label><input class="input" [(ngModel)]="create.ownerTeam" /></div>
              <div class="field"><label>Criticality</label>
                <select class="select" [(ngModel)]="create.criticality">@for (c of criticalities; track c) { <option [value]="c">{{ c }}</option> }</select>
              </div>
            </div>
            <div class="field"><label>Description</label><textarea class="textarea" [(ngModel)]="create.description"></textarea></div>
            <span class="tiny muted">Names: lowercase letters, digits, dots, dashes and underscores.</span>
          </div>
          <footer>
            <button class="btn" (click)="createOpen.set(false)">Cancel</button>
            <button class="btn primary" [disabled]="!create.name.trim()" (click)="submitCreate()">Register</button>
          </footer>
        </div>
      </div>
    }`,
  styles: [`
    .bad { color: var(--danger); font-weight: 600; }
    .mini-stats .stat { padding: 10px 12px; }
    .mini-stats .value { font-size: 20px; }
    .chip .x { border: 0; background: none; color: var(--muted); cursor: pointer; padding: 0; display: inline-flex; margin-left: 2px; }
    .chip .x:hover { color: var(--danger); }
  `],
})
export class ServicesPage implements OnInit {
  private readonly api = inject(ApiService);
  private readonly toast = inject(ToastService);
  private readonly route = inject(ActivatedRoute);
  protected readonly auth = inject(AuthService);

  protected readonly fmt = { compact, pct, timeAgo };
  protected readonly thresholds = THRESHOLDS;
  protected readonly criticalities: Criticality[] = ['LOW', 'MEDIUM', 'HIGH', 'CRITICAL'];
  protected readonly window = signal(15);
  protected readonly services = signal<Service[]>([]);
  protected readonly graph = signal<ServiceGraph | null>(null);
  protected readonly selected = signal<Service | null>(null);
  protected readonly saving = signal(false);
  protected readonly createOpen = signal(false);
  protected newDep = '';
  protected form = { ownerTeam: '', criticality: 'MEDIUM' as Criticality, description: '', enabled: true, thresholds: {} as Record<string, number | null> };
  protected create = { name: '', environment: 'prod', ownerTeam: '', criticality: 'MEDIUM' as Criticality, description: '' };

  protected readonly sorted = computed(() => {
    const rank: Record<string, number> = { CRITICAL: 0, DEGRADED: 1, HEALTHY: 2, IDLE: 3 };
    return [...this.services()].sort((a, b) => (rank[a.stats?.health ?? 'IDLE'] - rank[b.stats?.health ?? 'IDLE']) || a.name.localeCompare(b.name));
  });
  protected readonly candidates = computed(() => {
    const s = this.selected();
    if (!s) return [];
    return this.services().filter(o => o.id !== s.id && !s.dependsOn.some(d => d.id === o.id));
  });

  ngOnInit(): void {
    this.load(this.route.snapshot.queryParamMap.get('focus'));
  }

  protected setWindow(w: number): void {
    this.window.set(w);
    this.load();
  }

  private load(focus?: string | null): void {
    this.api.services(this.window()).subscribe({
      next: list => {
        this.services.set(list);
        const target = focus ? list.find(s => s.name === focus) : this.selected() ? list.find(s => s.id === this.selected()!.id) : null;
        if (target) this.select(target);
      },
      error: () => {},
    });
    this.api.serviceGraph().subscribe({ next: g => this.graph.set(g), error: () => {} });
  }

  protected selectNode(n: GraphNode): void {
    const s = this.services().find(x => x.id === n.id);
    if (s) this.select(s);
  }

  protected select(s: Service): void {
    const cfg = (s.detectionConfig ?? {}) as Record<string, unknown>;
    const thresholds: Record<string, number | null> = {};
    for (const t of THRESHOLDS) thresholds[t.key] = typeof cfg[t.key] === 'number' ? (cfg[t.key] as number) : null;
    this.form = { ownerTeam: s.ownerTeam ?? '', criticality: s.criticality, description: s.description ?? '', enabled: cfg['enabled'] !== false, thresholds };
    this.newDep = '';
    this.selected.set(s);
  }

  protected save(s: Service): void {
    const detectionConfig: Record<string, unknown> = {};
    for (const [k, v] of Object.entries(this.form.thresholds)) if (v !== null && v !== undefined && `${v}` !== '' && +v > 0) detectionConfig[k] = +v;
    if (!this.form.enabled) detectionConfig['enabled'] = false;
    this.saving.set(true);
    this.api.updateService(s.id, { ownerTeam: this.form.ownerTeam, criticality: this.form.criticality, description: this.form.description, detectionConfig })
      .subscribe({
        next: () => { this.saving.set(false); this.toast.show(`${s.name} updated.`, 'ok'); this.load(); },
        error: err => { this.saving.set(false); this.toast.show(apiError(err), 'danger'); },
      });
  }

  protected addDep(s: Service): void {
    this.api.addDependency(s.id, this.newDep).subscribe({
      next: () => { this.toast.show('Dependency added.', 'ok'); this.newDep = ''; this.load(); },
      error: err => this.toast.show(apiError(err), 'danger'),
    });
  }

  protected removeDep(s: Service, depId: string): void {
    this.api.removeDependency(s.id, depId).subscribe({ next: () => this.load(), error: err => this.toast.show(apiError(err), 'danger') });
  }

  protected submitCreate(): void {
    const c = this.create;
    this.api.createService({ name: c.name.trim(), environment: c.environment.trim(), ownerTeam: c.ownerTeam.trim() || undefined, criticality: c.criticality, description: c.description.trim() || undefined })
      .subscribe({
        next: s => { this.createOpen.set(false); this.toast.show(`${s.name} registered.`, 'ok'); this.create = { name: '', environment: 'prod', ownerTeam: '', criticality: 'MEDIUM', description: '' }; this.load(); },
        error: err => this.toast.show(apiError(err), 'danger'),
      });
  }

  protected critClass(c: Criticality): string {
    return c === 'CRITICAL' ? 'danger' : c === 'HIGH' ? 'warn' : c === 'MEDIUM' ? 'info' : '';
  }
}
