import { ChangeDetectionStrategy, Component, OnInit, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { ApiService } from '../../core/api.service';
import { AuthService } from '../../core/auth.service';
import { apiError } from '../../core/http';
import { IconComponent } from '../../shared/icon.component';

@Component({
  selector: 'app-login',
  imports: [FormsModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="login">
      <section class="hero">
        <div class="rings" aria-hidden="true"><span></span><span></span><span></span></div>
        <div class="hero-content">
          <div class="brand"><app-icon name="target" [size]="22" /> Incident Analyzer</div>
          <h1>Understand production incidents in minutes, not hours.</h1>
          <ul>
            <li><app-icon name="activity" /> Streaming detection of error spikes, baseline deviations and latency regressions</li>
            <li><app-icon name="git" /> Correlation across services using traces, fingerprints and the dependency graph</li>
            <li><app-icon name="brain" /> Grounded AI analysis with evidence links and runbook citations</li>
            <li><app-icon name="shield" /> Guardrails: redaction, schema validation and human approval for every change</li>
          </ul>
        </div>
      </section>

      <section class="panel">
        <form class="form card" (ngSubmit)="submit()">
          <div>
            <h2>Sign in</h2>
            <p class="muted small mt-8">Use your team account to access the console.</p>
          </div>
          <div class="field">
            <label for="email">Email</label>
            <input id="email" class="input" name="email" type="email" autocomplete="username" [(ngModel)]="email" required />
          </div>
          <div class="field">
            <label for="password">Password</label>
            <input id="password" class="input" name="password" type="password" autocomplete="current-password" [(ngModel)]="password" required />
          </div>
          @if (error()) { <div class="banner danger"><app-icon name="alert" /> {{ error() }}</div> }
          <button class="btn primary" type="submit" [disabled]="loading() || !email || !password">
            @if (loading()) { <span class="spinner"></span> } Sign in
          </button>

          <div class="divider"></div>
          <div class="section-title">Demo accounts (local seed data)</div>
          <div class="demo">
            @for (d of demoAccounts; track d.email) {
              <button type="button" class="btn sm" (click)="fill(d.email, d.password)">
                <app-icon [name]="d.icon" [size]="14" /> {{ d.label }}
              </button>
            }
          </div>
          <div class="api-status small">
            <span class="led" [class.on]="apiUp() === true" [class.off]="apiUp() === false"></span>
            {{ apiUp() === null ? 'Checking API…' : apiUp() ? 'API online' : 'API unreachable — start the backend on :8080' }}
          </div>
        </form>
      </section>
    </div>`,
  styles: [`
    .login { min-height: 100vh; display: grid; grid-template-columns: 1.1fr 1fr; }
    .hero { position: relative; overflow: hidden; background: radial-gradient(1200px 600px at 20% 30%, rgba(34, 211, 238, .14), transparent 60%),
      radial-gradient(800px 500px at 80% 90%, rgba(167, 139, 250, .12), transparent 60%), var(--bg-elev); border-right: 1px solid var(--border);
      display: flex; align-items: center; padding: 64px; }
    .hero-content { position: relative; max-width: 560px; }
    .brand { display: flex; align-items: center; gap: 10px; color: var(--accent); font-weight: 700; letter-spacing: .02em; margin-bottom: 28px; }
    .hero h1 { font-size: 34px; line-height: 1.15; letter-spacing: -.02em; }
    .hero ul { list-style: none; padding: 0; margin: 28px 0 0; display: flex; flex-direction: column; gap: 14px; color: var(--muted); }
    .hero li { display: flex; gap: 12px; align-items: flex-start; }
    .hero li app-icon { color: var(--accent); margin-top: 3px; }
    .rings { position: absolute; right: -180px; top: 50%; width: 560px; height: 560px; transform: translateY(-50%); }
    .rings span { position: absolute; inset: 0; border-radius: 50%; border: 1px solid rgba(34, 211, 238, .18); animation: spin 40s linear infinite; }
    .rings span:nth-child(2) { inset: 70px; border-style: dashed; border-color: rgba(34, 211, 238, .28); animation-duration: 26s; animation-direction: reverse; }
    .rings span:nth-child(3) { inset: 150px; border-color: rgba(167, 139, 250, .3); animation-duration: 18s; }
    .panel { display: flex; align-items: center; justify-content: center; padding: 32px; }
    .form { width: 100%; max-width: 400px; padding: 28px; display: flex; flex-direction: column; gap: 16px; }
    .demo { display: flex; gap: 8px; flex-wrap: wrap; }
    .api-status { display: flex; align-items: center; gap: 8px; color: var(--muted); }
    .led { width: 8px; height: 8px; border-radius: 50%; background: var(--faint); }
    .led.on { background: var(--ok); box-shadow: 0 0 8px var(--ok); }
    .led.off { background: var(--danger); }
    @media (max-width: 900px) { .login { grid-template-columns: 1fr; } .hero { display: none; } }
  `],
})
export class LoginPage implements OnInit {
  private readonly auth = inject(AuthService);
  private readonly api = inject(ApiService);
  private readonly router = inject(Router);

  protected email = '';
  protected password = '';
  protected readonly loading = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly apiUp = signal<boolean | null>(null);

  protected readonly demoAccounts = [
    { label: 'Engineer', email: 'engineer@incident-analyzer.dev', password: 'Engineer#2026', icon: 'user' },
    { label: 'Admin', email: 'admin@incident-analyzer.dev', password: 'Admin#2026', icon: 'shield' },
    { label: 'Viewer', email: 'viewer@incident-analyzer.dev', password: 'Viewer#2026', icon: 'eye' },
  ];

  ngOnInit(): void {
    if (this.auth.token()) this.router.navigate(['/']);
    this.api.health().subscribe({ next: () => this.apiUp.set(true), error: () => this.apiUp.set(false) });
  }

  protected fill(email: string, password: string): void {
    this.email = email;
    this.password = password;
    this.submit();
  }

  protected submit(): void {
    if (!this.email || !this.password) return;
    this.loading.set(true);
    this.error.set(null);
    this.auth.login(this.email.trim(), this.password).subscribe({
      next: () => this.router.navigate(['/']),
      error: err => {
        this.loading.set(false);
        this.error.set(err.status === 401 ? 'Invalid email or password.' : apiError(err, 'Sign-in failed. Is the API running?'));
      },
    });
  }
}
