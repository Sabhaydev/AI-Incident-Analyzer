import { Injectable, inject, signal } from '@angular/core';
import { Observable, Subject, filter, map } from 'rxjs';
import { AuthService } from './auth.service';

export interface LiveEvent { type: string; data: any; }

/**
 * Server-Sent Events over fetch() so the bearer token travels in a header (EventSource cannot set headers and
 * tokens must not go in URLs). Reconnects with exponential back-off.
 */
@Injectable({ providedIn: 'root' })
export class LiveService {
  private readonly auth = inject(AuthService);
  private readonly events$ = new Subject<LiveEvent>();
  private controller: AbortController | null = null;
  private retry = 0;
  private stopped = true;

  readonly connected = signal(false);

  on(type: string): Observable<any> {
    return this.events$.pipe(filter(e => e.type === type), map(e => e.data));
  }

  start(): void {
    if (!this.stopped) return;
    this.stopped = false;
    this.connect();
  }

  stop(): void {
    this.stopped = true;
    this.controller?.abort();
    this.connected.set(false);
  }

  private async connect(): Promise<void> {
    const token = this.auth.token();
    if (!token || this.stopped) return;
    this.controller = new AbortController();
    try {
      const res = await fetch('/api/v1/stream', {
        headers: { Authorization: `Bearer ${token}`, Accept: 'text/event-stream' },
        signal: this.controller.signal,
        cache: 'no-store',
      });
      if (!res.ok || !res.body) throw new Error(`stream ${res.status}`);
      this.connected.set(true);
      this.retry = 0;
      const reader = res.body.pipeThrough(new TextDecoderStream()).getReader();
      let buffer = '';
      for (;;) {
        const { value, done } = await reader.read();
        if (done) break;
        buffer += value;
        let idx: number;
        while ((idx = buffer.indexOf('\n\n')) >= 0) {
          this.dispatch(buffer.slice(0, idx));
          buffer = buffer.slice(idx + 2);
        }
      }
    } catch {
      // network error or abort; handled below
    }
    this.connected.set(false);
    if (!this.stopped) {
      const delay = Math.min(30_000, 1000 * 2 ** this.retry++);
      setTimeout(() => this.connect(), delay);
    }
  }

  private dispatch(block: string): void {
    let type = 'message';
    const data: string[] = [];
    for (const line of block.split(/\r?\n/)) {
      if (line.startsWith('event:')) type = line.slice(6).trim();
      else if (line.startsWith('data:')) data.push(line.slice(5).trimStart());
    }
    if (!data.length) return;
    try {
      this.events$.next({ type, data: JSON.parse(data.join('\n')) });
    } catch {
      this.events$.next({ type, data: data.join('\n') });
    }
  }
}
