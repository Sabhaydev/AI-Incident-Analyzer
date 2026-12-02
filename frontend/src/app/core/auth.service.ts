import { HttpClient } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { Observable, tap } from 'rxjs';
import { LoginResponse, Role, User } from './models';

const STORAGE_KEY = 'ia.session';

interface Session { token: string; expiresAt: string; user: User; }

/**
 * Holds the short-lived access token. Stored in sessionStorage (cleared when the tab closes) rather than
 * localStorage, and never contains long-lived secrets.
 */
@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);
  private readonly session = signal<Session | null>(this.restore());

  readonly user = computed(() => this.session()?.user ?? null);
  readonly isAuthenticated = computed(() => !!this.session());
  readonly role = computed<Role | null>(() => this.session()?.user.role ?? null);
  readonly canWrite = computed(() => this.role() === 'ADMIN' || this.role() === 'ENGINEER');
  readonly isAdmin = computed(() => this.role() === 'ADMIN');

  token(): string | null {
    const s = this.session();
    if (!s) return null;
    if (new Date(s.expiresAt).getTime() <= Date.now()) {
      this.clear();
      return null;
    }
    return s.token;
  }

  login(email: string, password: string): Observable<LoginResponse> {
    return this.http.post<LoginResponse>('/api/v1/auth/login', { email, password }).pipe(
      tap(res => {
        const s: Session = { token: res.accessToken, expiresAt: res.expiresAt, user: res.user };
        sessionStorage.setItem(STORAGE_KEY, JSON.stringify(s));
        this.session.set(s);
      }),
    );
  }

  logout(redirect = true): void {
    this.clear();
    if (redirect) this.router.navigate(['/login']);
  }

  private clear(): void {
    sessionStorage.removeItem(STORAGE_KEY);
    this.session.set(null);
  }

  private restore(): Session | null {
    try {
      const raw = sessionStorage.getItem(STORAGE_KEY);
      if (!raw) return null;
      const s = JSON.parse(raw) as Session;
      return new Date(s.expiresAt).getTime() > Date.now() ? s : null;
    } catch {
      return null;
    }
  }
}
