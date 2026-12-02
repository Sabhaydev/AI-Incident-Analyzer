import { ChangeDetectionStrategy, Component, DestroyRef, OnInit, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { ApiService } from '../core/api.service';
import { AuthService } from '../core/auth.service';
import { LiveService } from '../core/live.service';
import { ToastService } from '../core/toast.service';
import { IconComponent } from '../shared/icon.component';
import { ToasterComponent } from '../shared/toaster.component';

interface NavItem { path: string; label: string; icon: string; exact?: boolean; admin?: boolean; }

@Component({
  selector: 'app-shell',
  imports: [RouterOutlet, RouterLink, RouterLinkActive, FormsModule, IconComponent, ToasterComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './shell.component.html',
  styleUrl: './shell.component.scss',
})
export class ShellComponent implements OnInit {
  protected readonly auth = inject(AuthService);
  protected readonly live = inject(LiveService);
  private readonly api = inject(ApiService);
  private readonly toast = inject(ToastService);
  private readonly router = inject(Router);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly nav: NavItem[] = [
    { path: '/', label: 'Overview', icon: 'dashboard', exact: true },
    { path: '/incidents', label: 'Incidents', icon: 'alert' },
    { path: '/logs', label: 'Logs', icon: 'logs' },
    { path: '/services', label: 'Services', icon: 'server' },
    { path: '/knowledge', label: 'Knowledge', icon: 'book' },
    { path: '/audit', label: 'Audit trail', icon: 'shield', admin: true },
    { path: '/admin/users', label: 'Users', icon: 'users', admin: true },
  ];

  protected readonly theme = signal<'dark' | 'light'>((localStorage.getItem('ia.theme') as 'dark' | 'light') ?? 'dark');
  protected readonly menuOpen = signal(false);
  protected readonly navOpen = signal(false);
  protected readonly activeCount = signal(0);
  protected readonly aiStatus = signal<string>('…');
  protected search = '';

  ngOnInit(): void {
    document.documentElement.dataset['theme'] = this.theme();
    this.live.start();
    this.destroyRef.onDestroy(() => this.live.stop());
    this.refreshCounts();
    const timer = setInterval(() => this.refreshCounts(), 30_000);
    this.destroyRef.onDestroy(() => clearInterval(timer));

    this.live.on('incident').pipe(takeUntilDestroyed(this.destroyRef)).subscribe(e => {
      if (e?.type === 'created') {
        this.toast.show(`New ${e.severity} incident ${e.key} detected`, 'danger', `/incidents/${e.incidentId}`, 'Investigate', 9000);
      }
      this.refreshCounts();
    });
  }

  private refreshCounts(): void {
    this.api.incidentStats().subscribe({ next: s => this.activeCount.set(s.active), error: () => {} });
    this.api.health().subscribe({ next: h => this.aiStatus.set(h.components['aiService'] ?? 'UNKNOWN'), error: () => this.aiStatus.set('DOWN') });
  }

  protected toggleTheme(): void {
    const next = this.theme() === 'dark' ? 'light' : 'dark';
    this.theme.set(next);
    document.documentElement.dataset['theme'] = next;
    localStorage.setItem('ia.theme', next);
  }

  protected submitSearch(): void {
    const q = this.search.trim();
    if (!q) return;
    if (/^inc-\d+$/i.test(q)) this.router.navigate(['/incidents'], { queryParams: { q: q.toUpperCase() } });
    else if (/^[0-9a-f]{16,32}$/i.test(q)) this.router.navigate(['/logs'], { queryParams: { traceId: q } });
    else this.router.navigate(['/logs'], { queryParams: { q } });
    this.search = '';
  }

  protected initials(name?: string | null): string {
    return (name ?? '?').split(/\s+/).map(p => p[0]).slice(0, 2).join('').toUpperCase();
  }

  protected logout(): void {
    this.live.stop();
    this.auth.logout();
  }
}
