import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { catchError, throwError } from 'rxjs';
import { AuthService } from './auth.service';
import { Role } from './models';
import { ToastService } from './toast.service';

/** Adds the bearer token and handles session expiry / generic API errors in one place. */
export const authInterceptor: HttpInterceptorFn = (req, next) => {
  const auth = inject(AuthService);
  const toast = inject(ToastService);
  const token = auth.token();
  const request = token && req.url.startsWith('/api/') ? req.clone({ setHeaders: { Authorization: `Bearer ${token}` } }) : req;
  return next(request).pipe(
    catchError((err: HttpErrorResponse) => {
      if (err.status === 401 && !req.url.endsWith('/auth/login')) {
        auth.logout();
        toast.show('Your session has expired. Please sign in again.', 'warn');
      } else if (err.status === 403) {
        toast.show('You do not have permission to do that.', 'danger');
      } else if (err.status === 429) {
        toast.show('Too many requests — please slow down and retry shortly.', 'warn');
      } else if (err.status === 0) {
        toast.show('Cannot reach the API. Is the backend running?', 'danger');
      } else if (err.status >= 500) {
        toast.show('The server hit an unexpected error.', 'danger');
      }
      return throwError(() => err);
    }),
  );
};

export function apiError(err: unknown, fallback = 'Something went wrong'): string {
  if (err instanceof HttpErrorResponse) {
    const body = err.error as { detail?: string; errors?: Record<string, string> } | null;
    if (body?.errors) return Object.entries(body.errors).map(([k, v]) => `${k}: ${v}`).join(', ');
    if (body?.detail) return body.detail;
  }
  return fallback;
}

export const authGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  return auth.token() ? true : inject(Router).createUrlTree(['/login']);
};

export const roleGuard = (...roles: Role[]): CanActivateFn => () => {
  const auth = inject(AuthService);
  const role = auth.role();
  return role && roles.includes(role) ? true : inject(Router).createUrlTree(['/']);
};
