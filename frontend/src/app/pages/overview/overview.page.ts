import { ChangeDetectionStrategy, Component, DestroyRef, OnInit, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Router, RouterLink } from '@angular/router';
import { debounceTime, merge } from 'rxjs';
import { ApiService } from '../../core/api.service';
import { AuthService } from '../../core/auth.service';
import { compact, duration, pct, shortException, timeAgo } from '../../core/format';
import { apiError } from '../../core/http';
import { LiveService } from '../../core/live.service';
import { DemoStatus, Fingerprint, IncidentStats, IncidentSummary, MetricsSummary, Service, Severity } from '../../core/models';
import { ToastService } from '../../core/toast.service';
import { AreaChartComponent } from '../../shared/area-chart.component';
import { HealthBadgeComponent, SeverityBadgeComponent, StatusBadgeComponent } from '../../shared/badges';
import { IconComponent } from '../../shared/icon.component';

@Component({
  selector: 'app-overview',
  imports: [RouterLink, IconComponent, AreaChartComponent, SeverityBadgeComponent, StatusBadgeComponent, HealthBadgeComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './overview.page.html',
  styleUrl: './overview.page.scss',
})
export class OverviewPage implements OnInit {
  private readonly api = inject(ApiService);
  private readonly live = inject(LiveService);
  private readonly toast = inject(ToastService);
  private readonly router = inject(Router);
  private readonly destroyRef = inject(DestroyRef);
  protected readonly auth = inject(AuthService);

  protected readonly fmt = { compact, duration, pct, timeAgo, shortException };
  protected readonly windows = [15, 60, 360, 1440];
  protected readonly severities: Severity[] = ['SEV1', 'SEV2', 'SEV3', 'SEV4'];
  protected readonly window = signal(60);
  protected readonly metrics = signal<MetricsSummary | null>(null);
  protected readonly stats = signal<IncidentStats | null>(null);
  protected readonly active = signal<IncidentSummary[]>([]);
  protected readonly services = signal<Service[]>([]);
  protected readonly fingerprints = signal<Fingerprint[]>([]);
  protected readonly demo = signal<DemoStatus | null>(null);
  protected readonly starting = signal<string | null>(null);
  protected readonly loaded = signal(false);

  protected readonly unhealthy = computed(() => this.services().filter(s => s.stats && (s.stats.health === 'CRITICAL' || s.stats.health === 'DEGRADED')).length);
  protected readonly sortedServices = computed(() => {
    const rank: Record<string, number> = { CRITICAL: 0, DEGRADED: 1, HEALTHY: 2, IDLE: 3 };
    return [...this.services()].sort((a, b) => (rank[a.stats?.health ?? 'IDLE'] - rank[b.stats?.health ?? 'IDLE']) || a.name.localeCompare(b.name));
  });

  ngOnInit(): void {
    this.refreshAll();
    const timer = setInterval(() => this.refreshMetrics(), 15_000);
    this.destroyRef.onDestroy(() => clearInterval(timer));
    this.live.on('logs').pipe(debounceTime(2500), takeUntilDestroyed(this.destroyRef)).subscribe(() => this.refreshMetrics());
    merge(this.live.on('incident'), this.live.on('analysis')).pipe(debounceTime(800), takeUntilDestroyed(this.destroyRef))
      .subscribe(() => this.refreshIncidents());
    this.live.on('demo').pipe(takeUntilDestroyed(this.destroyRef)).subscribe(() => this.api.demo().subscribe(d => this.demo.set(d)));
  }

  protected windowLabel(w: number): string {
    return w < 60 ? `${w}m` : `${w / 60}h`;
  }

  protected setWindow(w: number): void {
    this.window.set(w);
    this.refreshMetrics();
  }

  private refreshAll(): void {
    this.refreshMetrics();
    this.refreshIncidents();
    this.api.demo().subscribe({ next: d => this.demo.set(d), error: () => {} });
  }

  private refreshMetrics(): void {
    this.api.metrics(this.window()).subscribe({ next: m => { this.metrics.set(m); this.loaded.set(true); }, error: () => {} });
    this.api.services(15).subscribe({ next: s => this.services.set(s), error: () => {} });
    this.api.topFingerprints(24, 6).subscribe({ next: f => this.fingerprints.set(f), error: () => {} });
  }

  private refreshIncidents(): void {
    this.api.incidentStats().subscribe({ next: s => this.stats.set(s), error: () => {} });
    this.api.incidents({ active: true, sort: 'severity', size: 6 }).subscribe({ next: p => this.active.set(p.items), error: () => {} });
  }

  protected runScenario(id: string): void {
    this.starting.set(id);
    this.api.startScenario(id).subscribe({
      next: s => {
        this.starting.set(null);
        this.demo.update(d => d ? { ...d, runningScenario: id } : d);
        this.toast.show(`Scenario "${s.name}" started — watch detection pick it up live.`, 'accent');
      },
      error: err => { this.starting.set(null); this.toast.show(apiError(err, 'Could not start scenario'), 'danger'); },
    });
  }

  protected toggleTraffic(enabled: boolean): void {
    this.api.setTraffic(enabled).subscribe({ next: d => this.demo.set(d), error: () => {} });
  }

  protected open(i: IncidentSummary): void {
    this.router.navigate(['/incidents', i.id]);
  }

  protected openLogsFor(fp: Fingerprint): void {
    this.router.navigate(['/logs'], { queryParams: { fingerprint: fp.fingerprint } });
  }

  protected barClass(v?: number): string {
    if (v === undefined || v === null) return '';
    return v > 0.85 ? 'danger' : v > 0.65 ? 'warn' : '';
  }
}
