import { ChangeDetectionStrategy, Component, DestroyRef, OnInit, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';
import { debounceTime } from 'rxjs';
import { ApiService } from '../../core/api.service';
import { AuthService } from '../../core/auth.service';
import { clock, dateTime, shortException, timeAgo } from '../../core/format';
import { apiError } from '../../core/http';
import { LiveService } from '../../core/live.service';
import { IngestResult, Level, LogEvent, Page, Quarantined, Service } from '../../core/models';
import { ToastService } from '../../core/toast.service';
import { IconComponent } from '../../shared/icon.component';

const RANGES = [
  { id: '15m', label: '15m', minutes: 15 }, { id: '1h', label: '1h', minutes: 60 }, { id: '24h', label: '24h', minutes: 1440 },
  { id: '7d', label: '7d', minutes: 10080 }, { id: 'all', label: 'All', minutes: 0 },
];

@Component({
  selector: 'app-logs',
  imports: [FormsModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './logs.page.html',
  styleUrl: './logs.page.scss',
})
export class LogsPage implements OnInit {
  private readonly api = inject(ApiService);
  private readonly live = inject(LiveService);
  private readonly toast = inject(ToastService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly destroyRef = inject(DestroyRef);
  protected readonly auth = inject(AuthService);

  protected readonly fmt = { clock, dateTime, shortException, timeAgo };
  protected readonly ranges = RANGES;
  protected readonly levels: Level[] = ['FATAL', 'ERROR', 'WARN', 'INFO', 'DEBUG'];
  protected readonly tab = signal<'events' | 'quarantine'>('events');
  protected readonly page = signal<Page<LogEvent> | null>(null);
  protected readonly quarantine = signal<Page<Quarantined> | null>(null);
  protected readonly services = signal<Service[]>([]);
  protected readonly selected = signal<LogEvent | null>(null);
  protected readonly selectedLevels = signal<Level[]>([]);
  protected readonly range = signal('1h');
  protected readonly tail = signal(true);
  protected readonly loading = signal(false);
  protected readonly freshIds = signal<Set<string>>(new Set());

  // upload
  protected readonly uploadOpen = signal(false);
  protected readonly uploading = signal(false);
  protected readonly uploadResult = signal<IngestResult | null>(null);
  protected uploadMode: 'file' | 'json' = 'file';
  protected uploadFile: File | null = null;
  protected uploadService = '';
  protected uploadEnv = 'prod';
  protected jsonText = '';

  protected q = '';
  protected serviceId = '';
  protected traceId = '';
  protected fingerprint = '';
  protected only5xx = false;

  ngOnInit(): void {
    const qp = this.route.snapshot.queryParamMap;
    this.q = qp.get('q') ?? '';
    this.traceId = qp.get('traceId') ?? '';
    this.fingerprint = qp.get('fingerprint') ?? '';
    if (this.traceId || this.fingerprint) this.range.set('all');
    this.api.services().subscribe({ next: s => this.services.set(s), error: () => {} });
    this.search(0);
    this.live.on('logs').pipe(debounceTime(1500), takeUntilDestroyed(this.destroyRef)).subscribe(() => {
      if (this.tail() && this.tab() === 'events' && (this.page()?.page ?? 0) === 0 && !this.selected()) this.search(0, true);
    });
  }

  protected toggleLevel(l: Level): void {
    this.selectedLevels.update(list => list.includes(l) ? list.filter(x => x !== l) : [...list, l]);
    this.search(0);
  }

  protected setRange(id: string): void {
    this.range.set(id);
    this.search(0);
  }

  protected clearFilters(): void {
    this.q = this.traceId = this.fingerprint = this.serviceId = '';
    this.only5xx = false;
    this.selectedLevels.set([]);
    this.range.set('1h');
    this.router.navigate([], { queryParams: {} });
    this.search(0);
  }

  protected search(pageNo: number, silent = false): void {
    if (!silent) this.loading.set(true);
    const r = RANGES.find(x => x.id === this.range())!;
    const before = new Set(this.page()?.items.map(i => i.id) ?? []);
    this.api.logs({
      q: this.q.trim() || null,
      serviceId: this.serviceId || null,
      level: this.selectedLevels(),
      traceId: this.traceId.trim() || null,
      fingerprint: this.fingerprint.trim() || null,
      minStatus: this.only5xx ? 500 : null,
      from: r.minutes ? new Date(Date.now() - r.minutes * 60_000).toISOString() : null,
      page: pageNo,
      size: 50,
    }).subscribe({
      next: p => {
        if (silent && before.size) this.freshIds.set(new Set(p.items.filter(i => !before.has(i.id)).map(i => i.id)));
        else this.freshIds.set(new Set());
        this.page.set(p);
        this.loading.set(false);
      },
      error: () => this.loading.set(false),
    });
  }

  protected loadQuarantine(pageNo = 0): void {
    this.tab.set('quarantine');
    this.api.quarantine(pageNo).subscribe({ next: q => this.quarantine.set(q), error: () => {} });
  }

  protected filterTrace(traceId: string, ev?: Event): void {
    ev?.stopPropagation();
    this.traceId = traceId;
    this.range.set('all');
    this.selected.set(null);
    this.search(0);
  }

  protected filterFingerprint(fp: string): void {
    this.fingerprint = fp;
    this.range.set('all');
    this.selected.set(null);
    this.search(0);
  }

  // ------------------------------------------------------------------ upload

  protected openUpload(): void {
    this.uploadResult.set(null);
    this.uploadFile = null;
    this.jsonText = this.jsonText || JSON.stringify([
      { timestamp: new Date().toISOString(), service: 'checkout-api', level: 'ERROR', message: 'Timeout calling payment-service after 5000ms', httpStatus: 504, traceId: 'demo-trace-1' },
    ], null, 2);
    this.uploadOpen.set(true);
  }

  protected onFile(ev: Event): void {
    this.uploadFile = (ev.target as HTMLInputElement).files?.[0] ?? null;
  }

  protected submitUpload(): void {
    this.uploading.set(true);
    const done = (r: IngestResult) => {
      this.uploading.set(false);
      this.uploadResult.set(r);
      this.toast.show(`Ingested ${r.accepted} events (${r.rejected} quarantined, ${r.duplicates} duplicates).`, r.rejected ? 'warn' : 'ok');
      this.search(0);
    };
    const fail = (err: unknown) => { this.uploading.set(false); this.toast.show(apiError(err, 'Upload failed'), 'danger'); };
    if (this.uploadMode === 'file') {
      if (!this.uploadFile) return;
      this.api.uploadLogs(this.uploadFile, this.uploadService.trim() || undefined, this.uploadEnv.trim() || undefined).subscribe({ next: done, error: fail });
    } else {
      let parsed: unknown;
      try {
        parsed = JSON.parse(this.jsonText);
      } catch {
        this.uploading.set(false);
        this.toast.show('That is not valid JSON.', 'danger');
        return;
      }
      this.api.ingestBatch(Array.isArray(parsed) ? parsed : [parsed]).subscribe({ next: done, error: fail });
    }
  }

  protected metaEntries(meta?: Record<string, unknown>): [string, string][] {
    return Object.entries(meta ?? {}).map(([k, v]) => [k, typeof v === 'object' ? JSON.stringify(v) : String(v)]);
  }

  protected copy(text: string): void {
    navigator.clipboard?.writeText(text).then(() => this.toast.show('Copied.', 'ok'));
  }
}
