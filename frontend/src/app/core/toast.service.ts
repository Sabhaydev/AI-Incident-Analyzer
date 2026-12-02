import { Injectable, signal } from '@angular/core';

export type ToastKind = 'info' | 'ok' | 'warn' | 'danger' | 'accent';
export interface Toast { id: number; message: string; kind: ToastKind; link?: string; linkLabel?: string; }

@Injectable({ providedIn: 'root' })
export class ToastService {
  readonly toasts = signal<Toast[]>([]);
  private seq = 0;
  private lastMessage = '';
  private lastAt = 0;

  show(message: string, kind: ToastKind = 'info', link?: string, linkLabel?: string, ttl = 5000): void {
    // De-duplicate bursts of the same message (e.g. several failing requests at once).
    if (message === this.lastMessage && Date.now() - this.lastAt < 2000) return;
    this.lastMessage = message;
    this.lastAt = Date.now();
    const toast: Toast = { id: ++this.seq, message, kind, link, linkLabel };
    this.toasts.update(t => [...t.slice(-3), toast]);
    setTimeout(() => this.dismiss(toast.id), ttl);
  }

  dismiss(id: number): void {
    this.toasts.update(t => t.filter(x => x.id !== id));
  }
}
