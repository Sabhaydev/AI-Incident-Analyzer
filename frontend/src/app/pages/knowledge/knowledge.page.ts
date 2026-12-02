import { ChangeDetectionStrategy, Component, OnInit, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';
import { ApiService } from '../../core/api.service';
import { AuthService } from '../../core/auth.service';
import { timeAgo, titleCase } from '../../core/format';
import { apiError } from '../../core/http';
import { KnowledgeDocument, KnowledgeHit } from '../../core/models';
import { ToastService } from '../../core/toast.service';
import { IconComponent } from '../../shared/icon.component';

@Component({
  selector: 'app-knowledge',
  imports: [FormsModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="page">
      <div class="page-header">
        <div>
          <h1>Knowledge base</h1>
          <p class="subtitle">Runbooks, postmortems and architecture notes used to ground AI analysis (hybrid vector + keyword retrieval).</p>
        </div>
        @if (auth.canWrite()) {
          <div class="actions"><button class="btn primary" (click)="uploadOpen.set(true)"><app-icon name="upload" [size]="14" /> Add document</button></div>
        }
      </div>

      <div class="layout">
        <div class="card">
          <div class="card-header"><h2><app-icon name="search" /> Try retrieval</h2><span class="hint">This is what the analysis pipeline sees</span></div>
          <div class="card-body">
            <form class="row" (ngSubmit)="search()">
              <input class="input grow" name="q" [(ngModel)]="query" placeholder="e.g. HikariPool connection is not available timeout" aria-label="Knowledge query" />
              <button class="btn primary" type="submit" [disabled]="!query.trim() || searching()">@if (searching()) { <span class="spinner"></span> } Search</button>
            </form>
            <div class="row wrap mt-8 tiny">
              <span class="muted">Try:</span>
              @for (s of suggestions; track s) { <button class="chip clickable" (click)="query = s; search()">{{ s }}</button> }
            </div>
            <div class="stack mt-16">
              @for (h of hits(); track h.chunkId; let i = $index) {
                <div class="hit">
                  <div class="row between">
                    <span class="strong small"><span class="rank">{{ i + 1 }}</span> {{ h.title }}</span>
                    <span class="badge accent">{{ (h.score * 100).toFixed(0) }}%</span>
                  </div>
                  <div class="scores tiny muted">
                    <span>vector {{ h.vectorScore.toFixed(2) }}</span><div class="progress"><span [style.width.%]="h.vectorScore * 100"></span></div>
                    <span>keyword {{ h.keywordScore.toFixed(2) }}</span><div class="progress kw"><span [style.width.%]="h.keywordScore * 100"></span></div>
                  </div>
                  <pre class="code chunk">{{ h.content }}</pre>
                </div>
              } @empty {
                @if (searched()) { <div class="empty">No relevant passages found.</div> }
              }
            </div>
          </div>
        </div>

        <div class="card flush">
          <div class="card-header"><h2><app-icon name="book" /> Documents <span class="muted small">({{ docs().length }})</span></h2></div>
          <div class="card-body mt-8">
            @for (d of docs(); track d.id) {
              <div class="doc" (click)="open(d)">
                <div class="doc-icon" [class]="'doc-icon ' + d.sourceType.toLowerCase()"><app-icon [name]="icon(d.sourceType)" [size]="16" /></div>
                <div class="grow">
                  <div class="strong small ellipsis">{{ d.title }}</div>
                  <div class="tiny muted">{{ fmt.titleCase(d.sourceType) }} · v{{ d.version }} · {{ d.chunkCount }} chunks · updated {{ fmt.timeAgo(d.updatedAt) }}</div>
                  @if (d.warning) { <div class="tiny warn-text">{{ d.warning }}</div> }
                </div>
                <span [class]="'badge ' + (d.embeddedChunks === d.chunkCount && d.chunkCount ? 'ok' : 'warn')" [title]="d.embeddedChunks + ' of ' + d.chunkCount + ' chunks embedded'">
                  {{ d.embeddedChunks === d.chunkCount && d.chunkCount ? 'embedded' : 'keyword only' }}
                </span>
              </div>
            } @empty {
              <div class="empty">No documents yet.</div>
            }
          </div>
        </div>
      </div>
    </div>

    @if (selected(); as s) {
      <div class="drawer-backdrop" (click)="selected.set(null)"></div>
      <aside class="drawer" role="dialog" [attr.aria-label]="s.document.title">
        <header>
          <div>
            <h2>{{ s.document.title }}</h2>
            <div class="tiny muted mt-8">{{ s.document.fileName }} · v{{ s.document.version }} · uploaded by {{ s.document.uploadedBy ?? 'seed' }}</div>
          </div>
          <div class="row">
            @if (auth.canWrite()) { <button class="btn danger sm" (click)="remove(s.document)"><app-icon name="trash" [size]="13" /> Delete</button> }
            <button class="btn ghost icon" (click)="selected.set(null)" aria-label="Close"><app-icon name="x" /></button>
          </div>
        </header>
        <div class="body stack">
          <p class="small muted">Documents are split into section-aware chunks; each chunk is embedded and retrieved independently. Upload a file with the same title to publish a new version.</p>
          @for (c of s.chunks; track c.id; let i = $index) {
            <div>
              <div class="row between tiny muted mb-8"><span>Chunk {{ i + 1 }}</span><span>{{ c.embedded ? 'embedded' : 'not embedded' }}</span></div>
              <pre class="code chunk">{{ c.content }}</pre>
            </div>
          }
        </div>
      </aside>
    }

    @if (uploadOpen()) {
      <div class="modal-backdrop" (click)="uploadOpen.set(false)">
        <div class="modal" (click)="$event.stopPropagation()" role="dialog">
          <header><h2>Add knowledge document</h2></header>
          <div class="body">
            <label class="dropzone">
              <input type="file" accept=".md,.markdown,.txt,.pdf,.docx" (change)="file = $any($event.target).files?.[0] ?? null" />
              <app-icon name="upload" [size]="22" />
              <span class="strong">{{ file?.name ?? 'Choose a Markdown, text, PDF or DOCX file' }}</span>
              <span class="tiny muted">Up to 15 MB. Secrets and personal data are redacted before indexing.</span>
            </label>
            <div class="field"><label>Title (optional)</label><input class="input" [(ngModel)]="title" placeholder="Defaults to the file name" /></div>
            <div class="grid grid-2">
              <div class="field"><label>Type</label>
                <select class="select" [(ngModel)]="sourceType">
                  @for (t of types; track t) { <option [value]="t">{{ fmt.titleCase(t) }}</option> }
                </select>
              </div>
              <div class="field"><label>Tags</label><input class="input" [(ngModel)]="tags" placeholder="payments, database" /></div>
            </div>
          </div>
          <footer>
            <button class="btn" (click)="uploadOpen.set(false)">Cancel</button>
            <button class="btn primary" [disabled]="!file || uploading()" (click)="upload()">@if (uploading()) { <span class="spinner"></span> } Upload &amp; index</button>
          </footer>
        </div>
      </div>
    }`,
  styles: [`
    .layout { display: grid; grid-template-columns: minmax(0, 1.4fr) minmax(320px, 1fr); gap: 16px; align-items: start; }
    @media (max-width: 1100px) { .layout { grid-template-columns: minmax(0, 1fr); } }
    .hit { padding: 12px; border: 1px solid var(--border); border-radius: 8px; background: var(--panel-2); }
    .rank { display: inline-flex; width: 20px; height: 20px; border-radius: 50%; background: var(--accent-soft); color: var(--accent); font-size: 11px; align-items: center; justify-content: center; margin-right: 4px; }
    .scores { display: grid; grid-template-columns: auto 80px auto 80px; gap: 6px 8px; align-items: center; margin: 8px 0; width: max-content; }
    .progress.kw > span { background: linear-gradient(90deg, var(--violet), var(--info)); }
    .chunk { max-height: 220px; font-size: 11.5px; }
    .doc { display: flex; gap: 12px; align-items: center; padding: 10px 8px; border-bottom: 1px solid var(--border); cursor: pointer; border-radius: 6px; }
    .doc:hover { background: var(--panel-hover); }
    .doc:last-child { border-bottom: 0; }
    .doc-icon { width: 34px; height: 34px; border-radius: 8px; display: flex; align-items: center; justify-content: center; background: var(--accent-soft); color: var(--accent); flex-shrink: 0; }
    .doc-icon.postmortem { background: var(--danger-soft); color: var(--danger); }
    .doc-icon.architecture { background: var(--violet-soft); color: var(--violet); }
    .doc-icon.troubleshooting { background: var(--warn-soft); color: var(--warn); }
    .warn-text { color: var(--warn); }
    .dropzone { display: flex; flex-direction: column; align-items: center; gap: 6px; padding: 24px 16px; border: 1.5px dashed var(--border-strong); border-radius: 10px; cursor: pointer; text-align: center; color: var(--muted); }
    .dropzone:hover { border-color: var(--accent); background: var(--accent-soft); }
    .dropzone input { display: none; }
  `],
})
export class KnowledgePage implements OnInit {
  private readonly api = inject(ApiService);
  private readonly toast = inject(ToastService);
  private readonly route = inject(ActivatedRoute);
  protected readonly auth = inject(AuthService);

  protected readonly fmt = { timeAgo, titleCase };
  protected readonly types = ['RUNBOOK', 'POSTMORTEM', 'ARCHITECTURE', 'TROUBLESHOOTING', 'OTHER'];
  protected readonly suggestions = ['connection pool exhausted payments', 'OutOfMemoryError heap', 'redis session timeout login latency', 'NullPointerException after deployment'];
  protected readonly docs = signal<KnowledgeDocument[]>([]);
  protected readonly hits = signal<KnowledgeHit[]>([]);
  protected readonly searching = signal(false);
  protected readonly searched = signal(false);
  protected readonly selected = signal<{ document: KnowledgeDocument; chunks: { id: string; content: string; embedded: boolean }[] } | null>(null);
  protected readonly uploadOpen = signal(false);
  protected readonly uploading = signal(false);
  protected query = '';
  protected file: File | null = null;
  protected title = '';
  protected sourceType = 'RUNBOOK';
  protected tags = '';

  ngOnInit(): void {
    this.load();
    const q = this.route.snapshot.queryParamMap.get('q');
    if (q) { this.query = q; this.search(); }
  }

  private load(): void {
    this.api.documents().subscribe({ next: d => this.docs.set(d), error: () => {} });
  }

  protected search(): void {
    const q = this.query.trim();
    if (!q) return;
    this.searching.set(true);
    this.api.searchKnowledge(q, 6).subscribe({
      next: h => { this.hits.set(h); this.searching.set(false); this.searched.set(true); },
      error: () => this.searching.set(false),
    });
  }

  protected open(d: KnowledgeDocument): void {
    this.api.document(d.id).subscribe({ next: s => this.selected.set(s), error: () => {} });
  }

  protected upload(): void {
    if (!this.file) return;
    this.uploading.set(true);
    this.api.uploadDocument(this.file, this.title.trim() || undefined, this.sourceType, this.tags.trim() || undefined).subscribe({
      next: r => {
        this.uploading.set(false);
        this.uploadOpen.set(false);
        this.file = null;
        this.title = this.tags = '';
        this.toast.show(r.unchanged ? 'This exact document is already indexed.' : r.created ? `Indexed "${r.document.title}" (${r.document.chunkCount} chunks).` : `Published v${r.document.version} of "${r.document.title}".`, 'ok');
        this.load();
      },
      error: err => { this.uploading.set(false); this.toast.show(apiError(err, 'Upload failed'), 'danger'); },
    });
  }

  protected remove(d: KnowledgeDocument): void {
    if (!confirm(`Delete "${d.title}" from the knowledge base?`)) return;
    this.api.deleteDocument(d.id).subscribe({
      next: () => { this.selected.set(null); this.toast.show('Document deleted.', 'ok'); this.load(); },
      error: err => this.toast.show(apiError(err), 'danger'),
    });
  }

  protected icon(type: string): string {
    return type === 'POSTMORTEM' ? 'alert' : type === 'ARCHITECTURE' ? 'layers' : type === 'TROUBLESHOOTING' ? 'search' : 'book';
  }
}
