import { ChangeDetectionStrategy, Component, DestroyRef, OnInit, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';
import { debounceTime } from 'rxjs';
import { ApiService } from '../../core/api.service';
import { duration, pct, timeAgo } from '../../core/format';
import { LiveService } from '../../core/live.service';
import { IncidentSummary, Page, Service, Severity } from '../../core/models';
import { SeverityBadgeComponent, StatusBadgeComponent } from '../../shared/badges';
import { IconComponent } from '../../shared/icon.component';

type Scope = 'active' | 'resolved' | 'all';

@Component({
  selector: 'app-incidents',
  imports: [FormsModule, IconComponent, SeverityBadgeComponent, StatusBadgeComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="page">
      <div class="page-header">
        <div>
          <h1>Incidents</h1>
          <p class="subtitle">Raised automatically by the detection engine and enriched by correlation and AI analysis.</p>
        </div>
      </div>

      <div class="card flush">
        <div class="toolbar">
          <div class="segmented">
            @for (s of scopes; track s.id) {
              <button [class.active]="scope() === s.id" (click)="setScope(s.id)">{{ s.label }}</button>
            }
          </div>
          <div class="row sev-filter">
            @for (s of severities; track s) {
              <label class="checkbox"><input type="checkbox" [checked]="selectedSev().includes(s)" (change)="toggleSev(s)" />{{ s }}</label>
            }
          </div>
          <select class="select" [(ngModel)]="serviceId" (ngModelChange)="reload(0)" aria-label="Service">
            <option value="">All services</option>
            @for (s of services(); track s.id) { <option [value]="s.id">{{ s.name }}</option> }
          </select>
          <select class="select" [(ngModel)]="sort" (ngModelChange)="reload(0)" aria-label="Sort">
            <option value="startedAt">Newest first</option>
            <option value="severity">Severity</option>
            <option value="lastEventAt">Recent activity</option>
            <option value="score">Impact score</option>
          </select>
          <div class="grow"></div>
          <input class="input search" placeholder="Search title or INC-…" [(ngModel)]="q" (keyup.enter)="reload(0)" aria-label="Search incidents" />
        </div>

        <div class="table-wrap">
          <table class="table">
            <thead>
              <tr>
                <th>Severity</th><th>Incident</th><th>Status</th><th>Services</th><th>Started</th>
                <th>Duration</th><th class="right">Events</th><th>Confidence</th><th>Owner</th>
              </tr>
            </thead>
            <tbody>
              @for (i of page()?.items ?? []; track i.id) {
                <tr class="clickable" (click)="open(i)">
                  <td><app-sev [value]="i.severity" /></td>
                  <td class="title-cell">
                    <div class="strong ellipsis">{{ i.title }}</div>
                    <div class="tiny muted">{{ i.key }} · {{ i.ruleLabel }}</div>
                  </td>
                  <td><app-status [value]="i.status" /></td>
                  <td>
                    <div class="row wrap svc-chips">
                      @for (s of i.affectedServices.slice(0, 3); track s) { <span class="chip">{{ s }}</span> }
                      @if (i.affectedServices.length > 3) { <span class="chip faint">+{{ i.affectedServices.length - 3 }}</span> }
                    </div>
                  </td>
                  <td class="nowrap small" [title]="i.startedAt">{{ fmt.timeAgo(i.startedAt) }}</td>
                  <td class="nowrap small">{{ fmt.duration(i.durationSeconds) }}</td>
                  <td class="right strong">{{ i.eventCount }}</td>
                  <td>
                    <div class="conf">
                      <div class="progress"><span [style.width.%]="(i.confidence ?? 0) * 100"></span></div>
                      <span class="tiny muted">{{ fmt.pct(i.confidence, 0) }}</span>
                    </div>
                  </td>
                  <td class="small">{{ i.assignee?.displayName ?? '—' }}</td>
                </tr>
              } @empty {
                <tr><td colspan="9">
                  <div class="empty">
                    <span class="icon">◎</span>
                    @if (loading()) { <span>Loading incidents…</span> } @else { <span>No incidents match these filters.</span> }
                  </div>
                </td></tr>
              }
            </tbody>
          </table>
        </div>

        @if ((page()?.totalPages ?? 0) > 1) {
          <div class="pager">
            <span class="small muted">{{ page()!.totalItems }} incidents</span>
            <div class="row">
              <button class="btn sm" [disabled]="page()!.page === 0" (click)="reload(page()!.page - 1)"><app-icon name="chevron-left" [size]="14" /></button>
              <span class="small">Page {{ page()!.page + 1 }} of {{ page()!.totalPages }}</span>
              <button class="btn sm" [disabled]="page()!.page + 1 >= page()!.totalPages" (click)="reload(page()!.page + 1)"><app-icon name="chevron-right" [size]="14" /></button>
            </div>
          </div>
        }
      </div>
    </div>`,
  styles: [`
    .search { width: 240px; }
    .sev-filter { gap: 12px; padding: 0 4px; }
    .title-cell { max-width: 420px; }
    .svc-chips { gap: 4px; max-width: 280px; }
    .conf { display: flex; align-items: center; gap: 8px; width: 110px; }
    .conf .progress { flex: 1; }
    .pager { display: flex; justify-content: space-between; align-items: center; padding: 12px 16px; border-top: 1px solid var(--border); }
  `],
})
export class IncidentsPage implements OnInit {
  private readonly api = inject(ApiService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly live = inject(LiveService);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly fmt = { duration, pct, timeAgo };
  protected readonly scopes: { id: Scope; label: string }[] = [
    { id: 'active', label: 'Active' }, { id: 'resolved', label: 'Resolved' }, { id: 'all', label: 'All' },
  ];
  protected readonly severities: Severity[] = ['SEV1', 'SEV2', 'SEV3', 'SEV4'];
  protected readonly scope = signal<Scope>('active');
  protected readonly selectedSev = signal<Severity[]>([]);
  protected readonly page = signal<Page<IncidentSummary> | null>(null);
  protected readonly services = signal<Service[]>([]);
  protected readonly loading = signal(true);
  protected q = '';
  protected serviceId = '';
  protected sort = 'startedAt';

  ngOnInit(): void {
    const qp = this.route.snapshot.queryParamMap;
    this.q = qp.get('q') ?? '';
    if (this.q) this.scope.set('all');
    this.api.services().subscribe({ next: s => this.services.set(s), error: () => {} });
    this.reload(0);
    this.live.on('incident').pipe(debounceTime(1000), takeUntilDestroyed(this.destroyRef))
      .subscribe(() => this.reload(this.page()?.page ?? 0, true));
  }

  protected setScope(s: Scope): void {
    this.scope.set(s);
    this.reload(0);
  }

  protected toggleSev(s: Severity): void {
    this.selectedSev.update(list => list.includes(s) ? list.filter(x => x !== s) : [...list, s]);
    this.reload(0);
  }

  protected reload(pageNo: number, silent = false): void {
    if (!silent) this.loading.set(true);
    const scope = this.scope();
    this.api.incidents({
      active: scope === 'active' ? true : scope === 'resolved' ? false : null,
      severity: this.selectedSev(),
      serviceId: this.serviceId || null,
      q: this.q.trim() || null,
      sort: this.sort,
      page: pageNo,
      size: 25,
    }).subscribe({
      next: p => { this.page.set(p); this.loading.set(false); },
      error: () => this.loading.set(false),
    });
  }

  protected open(i: IncidentSummary): void {
    this.router.navigate(['/incidents', i.id]);
  }
}
