import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import {
  Analysis, AuditEvent, Comment, DemoStatus, Fingerprint, IncidentDetail, IncidentStats, IncidentStatus, IncidentSummary,
  IngestResult, KnowledgeDocument, KnowledgeHit, LogEvent, MetricsSummary, Page, Person, Quarantined, Role, Scenario,
  Service, ServiceGraph, Severity, Timeline, User,
} from './models';

type Params = Record<string, string | number | boolean | (string | number)[] | null | undefined>;

function params(p: Params): HttpParams {
  let hp = new HttpParams();
  for (const [k, v] of Object.entries(p)) {
    if (v === null || v === undefined || v === '') continue;
    if (Array.isArray(v)) v.forEach(x => (hp = hp.append(k, String(x))));
    else hp = hp.set(k, String(v));
  }
  return hp;
}

@Injectable({ providedIn: 'root' })
export class ApiService {
  private readonly http = inject(HttpClient);
  private readonly base = '/api/v1';

  // ---- incidents
  incidents(p: Params) { return this.http.get<Page<IncidentSummary>>(`${this.base}/incidents`, { params: params(p) }); }
  incidentStats() { return this.http.get<IncidentStats>(`${this.base}/incidents/stats`); }
  incident(id: string) { return this.http.get<IncidentDetail>(`${this.base}/incidents/${id}`); }
  timeline(id: string) { return this.http.get<Timeline>(`${this.base}/incidents/${id}/timeline`); }
  comments(id: string) { return this.http.get<Comment[]>(`${this.base}/incidents/${id}/comments`); }
  addComment(id: string, body: string) { return this.http.post<Comment>(`${this.base}/incidents/${id}/comments`, { body }); }
  changeStatus(id: string, body: { status: IncidentStatus; note?: string; resolutionSummary?: string; rootCause?: string }) {
    return this.http.patch<IncidentDetail>(`${this.base}/incidents/${id}/status`, body);
  }
  updateIncident(id: string, body: { title?: string; severity?: Severity; assigneeId?: string; unassign?: boolean }) {
    return this.http.patch<IncidentDetail>(`${this.base}/incidents/${id}`, body);
  }
  analyze(id: string) { return this.http.post<Analysis>(`${this.base}/incidents/${id}/analyze`, {}); }
  analyses(id: string) { return this.http.get<Analysis[]>(`${this.base}/incidents/${id}/analyses`); }
  decide(id: string, analysisId: string, index: number, approve: boolean, note?: string) {
    return this.http.post<Analysis>(`${this.base}/incidents/${id}/analyses/${analysisId}/recommendations/${index}/decision`, { approve, note });
  }

  // ---- logs
  logs(p: Params) { return this.http.get<Page<LogEvent>>(`${this.base}/logs`, { params: params(p) }); }
  log(id: string) { return this.http.get<LogEvent>(`${this.base}/logs/${id}`); }
  topFingerprints(hours = 24, limit = 8) { return this.http.get<Fingerprint[]>(`${this.base}/logs/fingerprints/top`, { params: params({ hours, limit }) }); }
  quarantine(page = 0) { return this.http.get<Page<Quarantined>>(`${this.base}/logs/quarantine`, { params: params({ page, size: 50 }) }); }
  ingestBatch(events: unknown[]) { return this.http.post<IngestResult>(`${this.base}/logs/batch`, events); }
  uploadLogs(file: File, service?: string, environment?: string) {
    const form = new FormData();
    form.append('file', file);
    if (service) form.append('service', service);
    if (environment) form.append('environment', environment);
    return this.http.post<IngestResult>(`${this.base}/logs/upload`, form);
  }

  // ---- services
  services(windowMinutes = 15) { return this.http.get<Service[]>(`${this.base}/services`, { params: params({ windowMinutes }) }); }
  service(id: string) { return this.http.get<Service>(`${this.base}/services/${id}`); }
  serviceGraph() { return this.http.get<ServiceGraph>(`${this.base}/services/graph`); }
  createService(body: { name: string; environment: string; ownerTeam?: string; criticality?: string; description?: string }) {
    return this.http.post<Service>(`${this.base}/services`, body);
  }
  updateService(id: string, body: Partial<Pick<Service, 'ownerTeam' | 'criticality' | 'description' | 'detectionConfig'>>) {
    return this.http.patch<Service>(`${this.base}/services/${id}`, body);
  }
  addDependency(id: string, dependsOnId: string) { return this.http.post<Service>(`${this.base}/services/${id}/dependencies`, { dependsOnId }); }
  removeDependency(id: string, dependsOnId: string) { return this.http.delete<void>(`${this.base}/services/${id}/dependencies/${dependsOnId}`); }

  // ---- knowledge
  documents() { return this.http.get<KnowledgeDocument[]>(`${this.base}/knowledge/documents`); }
  document(id: string) { return this.http.get<{ document: KnowledgeDocument; chunks: { id: string; content: string; embedded: boolean }[] }>(`${this.base}/knowledge/documents/${id}`); }
  uploadDocument(file: File, title?: string, sourceType?: string, tags?: string) {
    const form = new FormData();
    form.append('file', file);
    if (title) form.append('title', title);
    if (sourceType) form.append('sourceType', sourceType);
    if (tags) form.append('tags', tags);
    return this.http.post<{ document: KnowledgeDocument; created: boolean; unchanged: boolean }>(`${this.base}/knowledge/documents`, form);
  }
  deleteDocument(id: string) { return this.http.delete<void>(`${this.base}/knowledge/documents/${id}`); }
  searchKnowledge(q: string, topK = 6) { return this.http.get<KnowledgeHit[]>(`${this.base}/knowledge/search`, { params: params({ q, topK }) }); }

  // ---- metrics, audit, users, demo
  metrics(windowMinutes = 60) { return this.http.get<MetricsSummary>(`${this.base}/metrics/summary`, { params: params({ windowMinutes }) }); }
  health() { return this.http.get<{ status: string; components: Record<string, string> }>(`${this.base}/health`); }
  audit(p: Params) { return this.http.get<Page<AuditEvent>>(`${this.base}/audit`, { params: params(p) }); }
  users() { return this.http.get<User[]>(`${this.base}/users`); }
  directory() { return this.http.get<(Person & { email: string })[]>(`${this.base}/users/directory`); }
  createUser(body: { email: string; displayName: string; password: string; role: Role }) { return this.http.post<User>(`${this.base}/users`, body); }
  updateUser(id: string, body: { role?: Role; status?: 'ACTIVE' | 'DISABLED' }) { return this.http.patch<User>(`${this.base}/users/${id}`, body); }
  demo() { return this.http.get<DemoStatus>(`${this.base}/demo`); }
  setTraffic(enabled: boolean) { return this.http.put<DemoStatus>(`${this.base}/demo/traffic`, { enabled }); }
  startScenario(id: string) { return this.http.post<Scenario>(`${this.base}/demo/scenarios/${id}`, {}); }
}
