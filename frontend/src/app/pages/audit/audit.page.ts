import { ChangeDetectionStrategy, Component, OnInit, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/api.service';
import { dateTime, timeAgo, titleCase } from '../../core/format';
import { AuditEvent, Page } from '../../core/models';
import { IconComponent } from '../../shared/icon.component';

@Component({
  selector: 'app-audit',
  imports: [FormsModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="page">
      <div class="page-header">
        <div>
          <h1>Audit trail</h1>
          <p class="subtitle">Append-only record of authentication, configuration, incident actions and AI analysis provenance.</p>
        </div>
      </div>
      <div class="card flush">
        <div class="toolbar">
          <select class="select" [(ngModel)]="action" (ngModelChange)="load(0)" aria-label="Action">
            <option value="">All actions</option>
            @for (a of actions; track a) { <option [value]="a">{{ fmt.titleCase(a) }}</option> }
          </select>
          <input class="input" [(ngModel)]="actor" (keyup.enter)="load(0)" placeholder="Filter by actor email" aria-label="Actor" />
          <button class="btn" (click)="load(0)"><app-icon name="refresh" [size]="14" /> Refresh</button>
        </div>
        <div class="table-wrap">
          <table class="table">
            <thead><tr><th>When</th><th>Actor</th><th>Action</th><th>Resource</th><th>Outcome</th><th>Details</th></tr></thead>
            <tbody>
              @for (e of page()?.items ?? []; track e.id) {
                <tr>
                  <td class="small nowrap" [title]="fmt.dateTime(e.timestamp)">{{ fmt.timeAgo(e.timestamp) }}</td>
                  <td class="small">{{ e.actor ?? 'system' }}@if (e.ip) { <div class="tiny faint mono">{{ e.ip }}</div> }</td>
                  <td><span [class]="'badge ' + actionClass(e.action)">{{ fmt.titleCase(e.action) }}</span></td>
                  <td class="small">{{ e.resourceType }} @if (e.resourceId) { <div class="tiny muted mono ellipsis res">{{ e.resourceId }}</div> }</td>
                  <td><span [class]="'badge ' + (e.outcome === 'SUCCESS' ? 'ok' : 'danger')">{{ e.outcome }}</span></td>
                  <td class="tiny mono details"><div class="ellipsis" [title]="json(e.metadata)">{{ json(e.metadata) }}</div></td>
                </tr>
              } @empty {
                <tr><td colspan="6"><div class="empty">No audit events.</div></td></tr>
              }
            </tbody>
          </table>
        </div>
        @if ((page()?.totalPages ?? 0) > 1) {
          <div class="pager">
            <span class="small muted">{{ page()!.totalItems }} events</span>
            <div class="row">
              <button class="btn sm" [disabled]="page()!.page === 0" (click)="load(page()!.page - 1)"><app-icon name="chevron-left" [size]="14" /></button>
              <span class="small">Page {{ page()!.page + 1 }} of {{ page()!.totalPages }}</span>
              <button class="btn sm" [disabled]="page()!.page + 1 >= page()!.totalPages" (click)="load(page()!.page + 1)"><app-icon name="chevron-right" [size]="14" /></button>
            </div>
          </div>
        }
      </div>
    </div>`,
  styles: [`
    .details { max-width: 420px; color: var(--muted); }
    .res { max-width: 200px; }
    .pager { display: flex; justify-content: space-between; align-items: center; padding: 12px 16px; border-top: 1px solid var(--border); }
  `],
})
export class AuditPage implements OnInit {
  private readonly api = inject(ApiService);
  protected readonly fmt = { dateTime, timeAgo, titleCase };
  protected readonly page = signal<Page<AuditEvent> | null>(null);
  protected readonly actions = [
    'LOGIN_SUCCEEDED', 'LOGIN_FAILED', 'INCIDENT_CREATED', 'INCIDENT_STATUS_CHANGED', 'INCIDENT_UPDATED', 'INCIDENT_COMMENTED',
    'AI_ANALYSIS_REQUESTED', 'AI_ANALYSIS_COMPLETED', 'AI_RECOMMENDATION_APPROVED', 'AI_RECOMMENDATION_REJECTED',
    'KNOWLEDGE_DOCUMENT_UPLOADED', 'KNOWLEDGE_DOCUMENT_REINDEXED', 'KNOWLEDGE_DOCUMENT_DELETED', 'LOG_FILE_UPLOADED',
    'SERVICE_CREATED', 'SERVICE_UPDATED', 'SERVICE_DEPENDENCY_ADDED', 'SERVICE_DEPENDENCY_REMOVED', 'USER_CREATED', 'USER_UPDATED',
    'DEMO_SCENARIO_STARTED', 'DEMO_TRAFFIC_TOGGLED', 'LOG_RETENTION_PURGE',
  ];
  protected action = '';
  protected actor = '';

  ngOnInit(): void {
    this.load(0);
  }

  protected load(p: number): void {
    this.api.audit({ action: this.action || null, actor: this.actor.trim() || null, page: p, size: 50 })
      .subscribe({ next: r => this.page.set(r), error: () => {} });
  }

  protected json(m?: Record<string, unknown>): string {
    return m ? JSON.stringify(m) : '';
  }

  protected actionClass(a: string): string {
    if (a.includes('FAILED') || a.includes('REJECTED') || a.includes('DELETED')) return 'danger';
    if (a.startsWith('AI_')) return 'violet';
    if (a.startsWith('INCIDENT')) return 'warn';
    if (a.startsWith('LOGIN')) return 'info';
    return 'accent';
  }
}
