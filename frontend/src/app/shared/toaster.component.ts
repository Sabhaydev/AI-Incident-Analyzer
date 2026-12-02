import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { ToastService } from '../core/toast.service';
import { IconComponent } from './icon.component';

@Component({
  selector: 'app-toaster',
  imports: [RouterLink, IconComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="toaster" role="status" aria-live="polite">
      @for (t of toasts.toasts(); track t.id) {
        <div class="toast" [class]="'toast ' + t.kind">
          <app-icon [name]="t.kind === 'ok' ? 'check' : t.kind === 'danger' ? 'alert' : t.kind === 'accent' ? 'zap' : 'info'" />
          <div class="grow">
            {{ t.message }}
            @if (t.link) { <a [routerLink]="t.link" (click)="toasts.dismiss(t.id)">{{ t.linkLabel ?? 'Open' }}</a> }
          </div>
          <button class="btn ghost sm icon" (click)="toasts.dismiss(t.id)" aria-label="Dismiss"><app-icon name="x" [size]="14" /></button>
        </div>
      }
    </div>`,
  styles: [`
    .toaster { position: fixed; right: 20px; bottom: 20px; display: flex; flex-direction: column; gap: 8px; z-index: 200; width: min(380px, calc(100vw - 40px)); }
    .toast { display: flex; gap: 10px; align-items: flex-start; padding: 10px 10px 10px 14px; border-radius: 10px; background: var(--panel-2);
      border: 1px solid var(--border-strong); box-shadow: 0 12px 32px rgba(0,0,0,.35); animation: rise .2s ease-out; font-size: 13px; line-height: 1.4; }
    .toast app-icon { margin-top: 2px; }
    .toast a { margin-left: 6px; font-weight: 600; }
    .toast.ok app-icon { color: var(--ok); } .toast.warn app-icon { color: var(--warn); } .toast.danger app-icon { color: var(--danger); }
    .toast.accent { border-color: rgba(34, 211, 238, .45); } .toast.accent app-icon { color: var(--accent); }
    .toast.danger { border-color: rgba(244, 63, 94, .45); }
  `],
})
export class ToasterComponent {
  protected readonly toasts = inject(ToastService);
}
