import { ChangeDetectionStrategy, Component, OnInit, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/api.service';
import { AuthService } from '../../core/auth.service';
import { timeAgo } from '../../core/format';
import { apiError } from '../../core/http';
import { Role, User } from '../../core/models';
import { ToastService } from '../../core/toast.service';
import { IconComponent } from '../../shared/icon.component';

@Component({
  selector: 'app-users',
  imports: [FormsModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="page">
      <div class="page-header">
        <div>
          <h1>Users &amp; roles</h1>
          <p class="subtitle">ADMIN manages users and configuration · ENGINEER responds to incidents · VIEWER has read-only access.</p>
        </div>
        <div class="actions"><button class="btn primary" (click)="open.set(true)"><app-icon name="plus" [size]="14" /> Invite user</button></div>
      </div>
      <div class="card flush">
        <table class="table">
          <thead><tr><th>User</th><th>Role</th><th>Status</th><th>Last sign-in</th><th>Created</th></tr></thead>
          <tbody>
            @for (u of users(); track u.id) {
              <tr>
                <td><div class="strong">{{ u.displayName }}</div><div class="tiny muted">{{ u.email }}</div></td>
                <td>
                  <select class="select" [ngModel]="u.role" (ngModelChange)="setRole(u, $event)" [disabled]="u.id === auth.user()?.id" aria-label="Role">
                    @for (r of roles; track r) { <option [value]="r">{{ r }}</option> }
                  </select>
                </td>
                <td>
                  <label class="switch" [title]="u.id === auth.user()?.id ? 'You cannot disable yourself' : ''">
                    <input type="checkbox" [checked]="u.status === 'ACTIVE'" [disabled]="u.id === auth.user()?.id" (change)="setStatus(u, $any($event.target).checked)" />
                    <span class="track"></span> {{ u.status === 'ACTIVE' ? 'Active' : 'Disabled' }}
                  </label>
                </td>
                <td class="small muted">{{ fmt.timeAgo(u.lastLoginAt) }}</td>
                <td class="small muted">{{ fmt.timeAgo(u.createdAt) }}</td>
              </tr>
            }
          </tbody>
        </table>
      </div>
    </div>

    @if (open()) {
      <div class="modal-backdrop" (click)="open.set(false)">
        <div class="modal" (click)="$event.stopPropagation()" role="dialog">
          <header><h2>Invite user</h2></header>
          <div class="body">
            <div class="field"><label>Name</label><input class="input" [(ngModel)]="form.displayName" /></div>
            <div class="field"><label>Email</label><input class="input" type="email" [(ngModel)]="form.email" /></div>
            <div class="field"><label>Initial password (min 10 characters)</label><input class="input" type="password" autocomplete="new-password" [(ngModel)]="form.password" /></div>
            <div class="field"><label>Role</label>
              <select class="select" [(ngModel)]="form.role">@for (r of roles; track r) { <option [value]="r">{{ r }}</option> }</select>
            </div>
          </div>
          <footer>
            <button class="btn" (click)="open.set(false)">Cancel</button>
            <button class="btn primary" [disabled]="!form.email || !form.displayName || form.password.length < 10" (click)="create()">Create user</button>
          </footer>
        </div>
      </div>
    }`,
})
export class UsersPage implements OnInit {
  private readonly api = inject(ApiService);
  private readonly toast = inject(ToastService);
  protected readonly auth = inject(AuthService);
  protected readonly fmt = { timeAgo };
  protected readonly roles: Role[] = ['ADMIN', 'ENGINEER', 'VIEWER'];
  protected readonly users = signal<User[]>([]);
  protected readonly open = signal(false);
  protected form = { displayName: '', email: '', password: '', role: 'ENGINEER' as Role };

  ngOnInit(): void {
    this.load();
  }

  private load(): void {
    this.api.users().subscribe({ next: u => this.users.set(u), error: () => {} });
  }

  protected setRole(u: User, role: Role): void {
    this.api.updateUser(u.id, { role }).subscribe({
      next: () => { this.toast.show(`${u.displayName} is now ${role}.`, 'ok'); this.load(); },
      error: err => { this.toast.show(apiError(err), 'danger'); this.load(); },
    });
  }

  protected setStatus(u: User, active: boolean): void {
    this.api.updateUser(u.id, { status: active ? 'ACTIVE' : 'DISABLED' }).subscribe({
      next: () => this.load(),
      error: err => { this.toast.show(apiError(err), 'danger'); this.load(); },
    });
  }

  protected create(): void {
    this.api.createUser({ ...this.form, email: this.form.email.trim(), displayName: this.form.displayName.trim() }).subscribe({
      next: u => { this.open.set(false); this.toast.show(`${u.displayName} created.`, 'ok'); this.form = { displayName: '', email: '', password: '', role: 'ENGINEER' }; this.load(); },
      error: err => this.toast.show(apiError(err), 'danger'),
    });
  }
}
