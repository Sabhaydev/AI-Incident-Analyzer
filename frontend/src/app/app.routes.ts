import { Routes } from '@angular/router';
import { authGuard, roleGuard } from './core/http';
import { ShellComponent } from './layout/shell.component';

export const routes: Routes = [
  { path: 'login', loadComponent: () => import('./pages/login/login.page').then(m => m.LoginPage), title: 'Sign in · Incident Analyzer' },
  {
    path: '',
    component: ShellComponent,
    canActivate: [authGuard],
    children: [
      { path: '', loadComponent: () => import('./pages/overview/overview.page').then(m => m.OverviewPage), title: 'Overview · Incident Analyzer' },
      { path: 'incidents', loadComponent: () => import('./pages/incidents/incidents.page').then(m => m.IncidentsPage), title: 'Incidents · Incident Analyzer' },
      { path: 'incidents/:id', loadComponent: () => import('./pages/incident-detail/incident-detail.page').then(m => m.IncidentDetailPage), title: 'Incident · Incident Analyzer' },
      { path: 'logs', loadComponent: () => import('./pages/logs/logs.page').then(m => m.LogsPage), title: 'Logs · Incident Analyzer' },
      { path: 'services', loadComponent: () => import('./pages/services/services.page').then(m => m.ServicesPage), title: 'Services · Incident Analyzer' },
      { path: 'knowledge', loadComponent: () => import('./pages/knowledge/knowledge.page').then(m => m.KnowledgePage), title: 'Knowledge · Incident Analyzer' },
      { path: 'audit', canActivate: [roleGuard('ADMIN')], loadComponent: () => import('./pages/audit/audit.page').then(m => m.AuditPage), title: 'Audit · Incident Analyzer' },
      { path: 'admin/users', canActivate: [roleGuard('ADMIN')], loadComponent: () => import('./pages/users/users.page').then(m => m.UsersPage), title: 'Users · Incident Analyzer' },
    ],
  },
  { path: '**', redirectTo: '' },
];
