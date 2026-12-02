import { ChangeDetectionStrategy, Component, DestroyRef, OnInit, computed, inject, input, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { debounceTime, filter } from 'rxjs';
import { ApiService } from '../../core/api.service';
import { AuthService } from '../../core/auth.service';
import {
  clock, dateTime, duration, pct, relationClass, relationLabel, shortException, timeAgo, titleCase,
} from '../../core/format';
import { apiError } from '../../core/http';
import { LiveService } from '../../core/live.service';
import {
  Activity, Analysis, Comment, IncidentDetail, IncidentStatus, LogEvent, Person, Recommendation, ScoreFactor,
  ServiceGraph, Severity, TimelineEvent,
} from '../../core/models';
import { ToastService } from '../../core/toast.service';
import { SeverityBadgeComponent, StatusBadgeComponent } from '../../shared/badges';
import { IconComponent } from '../../shared/icon.component';
import { ServiceGraphComponent } from '../../shared/service-graph.component';

interface Lane { service: string; events: { x: number; e: TimelineEvent }[]; first: string; }
interface Group { key: string; first: TimelineEvent; last: TimelineEvent; count: number; relation?: string; }

const ACTIONS: Partial<Record<IncidentStatus, { label: string; icon: string; cls: string }>> = {
  ACKNOWLEDGED: { label: 'Acknowledge', icon: 'check', cls: 'primary' },
  INVESTIGATING: { label: 'Investigate', icon: 'search', cls: '' },
  MITIGATED: { label: 'Mark mitigated', icon: 'shield', cls: '' },
  RESOLVED: { label: 'Resolve', icon: 'check', cls: 'success' },
  CLOSED: { label: 'Close', icon: 'lock', cls: '' },
};

@Component({
  selector: 'app-incident-detail',
  imports: [FormsModule, RouterLink, IconComponent, SeverityBadgeComponent, StatusBadgeComponent, ServiceGraphComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './incident-detail.page.html',
  styleUrl: './incident-detail.page.scss',
})
export class IncidentDetailPage implements OnInit {
  readonly id = input.required<string>();

  private readonly api = inject(ApiService);
  private readonly live = inject(LiveService);
  private readonly toast = inject(ToastService);
  private readonly router = inject(Router);
  private readonly destroyRef = inject(DestroyRef);
  protected readonly auth = inject(AuthService);

  protected readonly fmt = { clock, dateTime, duration, pct, relationClass, relationLabel, shortException, timeAgo, titleCase };
  protected readonly detail = signal<IncidentDetail | null>(null);
  protected readonly events = signal<TimelineEvent[]>([]);
  protected readonly activity = signal<Activity[]>([]);
  protected readonly comments = signal<Comment[]>([]);
  protected readonly analyses = signal<Analysis[]>([]);
  protected readonly graph = signal<ServiceGraph | null>(null);
  protected readonly people = signal<(Person & { email: string })[]>([]);
  protected readonly tab = signal<'timeline' | 'evidence' | 'activity'>('timeline');
  protected readonly relationFilter = signal<string>('');
  protected readonly selectedEvent = signal<LogEvent | null>(null);
  protected readonly highlightedEvent = signal<string | null>(null);
  protected readonly busy = signal(false);
  protected readonly notFound = signal(false);
  protected readonly analysisIndex = signal(0);

  // modals
  protected readonly transition = signal<IncidentStatus | null>(null);
  protected readonly decision = signal<{ index: number; approve: boolean; rec: Recommendation } | null>(null);
  protected note = '';
  protected resolutionSummary = '';
  protected rootCause = '';
  protected decisionNote = '';
  protected newComment = '';

  protected readonly incident = computed(() => this.detail()?.incident ?? null);
  protected readonly analysis = computed(() => this.analyses()[this.analysisIndex()] ?? this.detail()?.latestAnalysis ?? null);
  protected readonly signals = computed(() => this.detail()?.signals ?? {});
  protected readonly factors = computed(() => (this.signals()['scoreFactors'] as ScoreFactor[] | undefined) ?? []);
  protected readonly origin = computed(() => {
    const o = this.signals()['suspectedOrigin'] as { service?: string; reasons?: string[] } | undefined;
    return o?.service ? { service: o.service, reasons: o.reasons ?? [] } : null;
  });
  protected readonly actions = computed(() =>
    (this.detail()?.allowedTransitions ?? []).map(s => ({ status: s, ...(ACTIONS[s] ?? { label: 'Reopen', icon: 'refresh', cls: '' }) }))
      .map(a => this.incident()?.status && ['RESOLVED', 'CLOSED'].includes(this.incident()!.status) && a.status === 'INVESTIGATING'
        ? { ...a, label: 'Reopen', icon: 'refresh' } : a));

  protected readonly filteredEvents = computed(() => {
    const f = this.relationFilter();
    return f ? this.events().filter(e => e.relation === f) : this.events();
  });

  /** Swimlane geometry: one lane per service, ordered by first failure. */
  protected readonly lanes = computed(() => {
    const evs = this.events();
    if (!evs.length) return { lanes: [] as Lane[], start: 0, end: 0, ticks: [] as { x: number; label: string }[] };
    const times = evs.map(e => new Date(e.timestamp).getTime());
    const start = Math.min(...times);
    const end = Math.max(...times, start + 1000);
    const span = end - start;
    const byService = new Map<string, TimelineEvent[]>();
    for (const e of evs) byService.set(e.service, [...(byService.get(e.service) ?? []), e]);
    const lanes: Lane[] = [...byService.entries()].map(([service, list]) => ({
      service,
      first: list[0].timestamp,
      events: list.map(e => ({ x: ((new Date(e.timestamp).getTime() - start) / span) * 100, e })),
    })).sort((a, b) => a.first.localeCompare(b.first));
    const ticks = [0, 0.25, 0.5, 0.75, 1].map(f => ({ x: f * 100, label: clock(new Date(start + f * span).toISOString()) }));
    return { lanes, start, end, ticks };
  });

  /** Collapses repeated errors (same service + fingerprint) into one row with a count. */
  protected readonly groups = computed(() => {
    const out: Group[] = [];
    const index = new Map<string, Group>();
    for (const e of this.filteredEvents()) {
      const key = e.service + '|' + e.fingerprint;
      const g = index.get(key);
      if (g) {
        g.count++;
        g.last = e;
        if (e.relation === 'ROOT_CAUSE_CANDIDATE') g.relation = e.relation;
      } else {
        const ng: Group = { key, first: e, last: e, count: 1, relation: e.relation };
        index.set(key, ng);
        out.push(ng);
      }
    }
    return out;
  });

  protected readonly relationCounts = computed(() => Object.entries(this.detail()?.relationCounts ?? {}));
  /** Only the services this incident touches, so the cascade stays readable on large topologies. */
  protected readonly affectedGraph = computed(() => {
    const g = this.graph();
    const affected = new Set(this.incident()?.affectedServices ?? []);
    if (!g || !affected.size) return g;
    const keep = new Set(g.nodes.filter(n => affected.has(n.name)).map(n => n.id));
    return { nodes: g.nodes.filter(n => keep.has(n.id)), edges: g.edges.filter(e => keep.has(e.from) && keep.has(e.to)) };
  });

  ngOnInit(): void {
    this.load();
    this.api.serviceGraph().subscribe({ next: g => this.graph.set(g), error: () => {} });
    if (this.auth.canWrite()) this.api.directory().subscribe({ next: p => this.people.set(p), error: () => {} });

    this.live.on('incident').pipe(filter(e => e?.incidentId === this.id()), debounceTime(1200), takeUntilDestroyed(this.destroyRef))
      .subscribe(() => this.load(true));
    this.live.on('analysis').pipe(filter(e => e?.incidentId === this.id()), debounceTime(400), takeUntilDestroyed(this.destroyRef))
      .subscribe(e => {
        this.loadAnalyses();
        if (e?.status === 'COMPLETED') this.toast.show('AI analysis is ready.', 'accent');
      });
  }

  private load(silent = false): void {
    const id = this.id();
    this.api.incident(id).subscribe({
      next: d => {
        this.detail.set(d);
        if (!silent) this.rootCause = d.latestAnalysis?.probableRootCause ?? d.rootCause ?? '';
      },
      error: err => { if (err.status === 404) this.notFound.set(true); },
    });
    this.api.timeline(id).subscribe({ next: t => { this.events.set(t.events); this.activity.set([...t.activity].reverse()); }, error: () => {} });
    this.api.comments(id).subscribe({ next: c => this.comments.set(c), error: () => {} });
    this.loadAnalyses();
  }

  private loadAnalyses(): void {
    this.api.analyses(this.id()).subscribe({ next: a => { this.analyses.set(a); this.analysisIndex.set(0); }, error: () => {} });
  }

  // ------------------------------------------------------------------ actions

  protected startTransition(status: IncidentStatus): void {
    if (status === 'ACKNOWLEDGED' || status === 'INVESTIGATING') {
      this.applyTransition(status);
      return;
    }
    this.note = '';
    this.resolutionSummary = this.detail()?.resolutionSummary ?? '';
    this.rootCause = this.analysis()?.probableRootCause ?? this.detail()?.rootCause ?? '';
    this.transition.set(status);
  }

  protected applyTransition(status: IncidentStatus): void {
    this.busy.set(true);
    this.api.changeStatus(this.id(), {
      status,
      note: this.note.trim() || undefined,
      resolutionSummary: status === 'RESOLVED' ? this.resolutionSummary.trim() : undefined,
      rootCause: status === 'RESOLVED' ? this.rootCause.trim() : undefined,
    }).subscribe({
      next: d => {
        this.detail.set(d);
        this.transition.set(null);
        this.busy.set(false);
        this.toast.show(`${d.incident.key} is now ${titleCase(status)}.`, 'ok');
        this.load(true);
      },
      error: err => { this.busy.set(false); this.toast.show(apiError(err, 'Status change failed'), 'danger'); },
    });
  }

  protected setSeverity(sev: Severity): void {
    this.api.updateIncident(this.id(), { severity: sev }).subscribe({
      next: d => { this.detail.set(d); this.toast.show(`Severity set to ${sev}.`, 'ok'); this.load(true); },
      error: err => this.toast.show(apiError(err), 'danger'),
    });
  }

  protected assign(userId: string): void {
    const body = userId ? { assigneeId: userId } : { unassign: true };
    this.api.updateIncident(this.id(), body).subscribe({
      next: d => { this.detail.set(d); this.load(true); },
      error: err => this.toast.show(apiError(err), 'danger'),
    });
  }

  protected assignToMe(): void {
    const me = this.auth.user();
    if (me) this.assign(me.id);
  }

  protected reanalyze(): void {
    this.busy.set(true);
    this.api.analyze(this.id()).subscribe({
      next: () => { this.busy.set(false); this.toast.show('Analysis requested — results stream in when ready.', 'accent'); this.loadAnalyses(); },
      error: err => { this.busy.set(false); this.toast.show(apiError(err, 'Could not request analysis'), 'danger'); },
    });
  }

  protected openDecision(index: number, approve: boolean, rec: Recommendation): void {
    this.decisionNote = '';
    this.decision.set({ index, approve, rec });
  }

  protected confirmDecision(): void {
    const d = this.decision();
    const a = this.analysis();
    if (!d || !a) return;
    this.busy.set(true);
    this.api.decide(this.id(), a.id, d.index, d.approve, this.decisionNote.trim() || undefined).subscribe({
      next: updated => {
        this.analyses.update(list => list.map(x => x.id === updated.id ? updated : x));
        this.decision.set(null);
        this.busy.set(false);
        this.toast.show(d.approve ? 'Approval recorded in the audit trail. Execute the action manually.' : 'Recommendation rejected.', 'ok');
        this.load(true);
      },
      error: err => { this.busy.set(false); this.toast.show(apiError(err), 'danger'); },
    });
  }

  protected addComment(): void {
    const body = this.newComment.trim();
    if (!body) return;
    this.api.addComment(this.id(), body).subscribe({
      next: c => { this.comments.update(list => [...list, c]); this.newComment = ''; this.load(true); },
      error: err => this.toast.show(apiError(err), 'danger'),
    });
  }

  protected openEvent(id: string): void {
    this.api.log(id).subscribe({ next: e => this.selectedEvent.set(e), error: () => {} });
  }

  protected focusEvidence(eventId: string): void {
    this.highlightedEvent.set(eventId);
    this.openEvent(eventId);
  }

  protected viewTrace(traceId: string): void {
    this.router.navigate(['/logs'], { queryParams: { traceId } });
  }

  protected sourceTitle(id: string): string {
    return this.analysis()?.sources?.find(s => s.sourceId === id)?.title ?? 'Knowledge source';
  }

  protected riskClass(risk: string): string {
    return risk === 'HIGH' ? 'danger' : risk === 'MEDIUM' ? 'warn' : 'ok';
  }

  protected confidenceLabel(c?: number): string {
    if (c === undefined || c === null) return '—';
    return c >= 0.75 ? 'High' : c >= 0.5 ? 'Moderate' : 'Low';
  }

  protected signalNum(key: string): number {
    const v = this.signals()[key];
    return typeof v === 'number' ? v : 0;
  }

  protected activityIcon(type: string): string {
    switch (type) {
      case 'CREATED': return 'alert';
      case 'STATUS_CHANGED': return 'refresh';
      case 'SEVERITY_CHANGED': return 'zap';
      case 'ASSIGNED': return 'user';
      case 'COMMENT': return 'message';
      case 'EVENTS_CORRELATED': return 'git';
      case 'RECOMMENDATION_APPROVED': return 'check';
      case 'RECOMMENDATION_REJECTED': return 'x';
      default: return 'sparkles';
    }
  }

  protected copyLink(): void {
    navigator.clipboard?.writeText(location.href).then(() => this.toast.show('Link copied.', 'ok'));
  }

  protected readonly severities: Severity[] = ['SEV1', 'SEV2', 'SEV3', 'SEV4'];

  protected metaEntries(meta?: Record<string, unknown>): [string, string][] {
    return Object.entries(meta ?? {}).map(([k, v]) => [k, typeof v === 'object' ? JSON.stringify(v) : String(v)]);
  }
}
