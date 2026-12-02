// API contracts (mirrors backend DTOs).

export type Role = 'ADMIN' | 'ENGINEER' | 'VIEWER';
export type Severity = 'SEV1' | 'SEV2' | 'SEV3' | 'SEV4';
export type IncidentStatus = 'OPEN' | 'ACKNOWLEDGED' | 'INVESTIGATING' | 'MITIGATED' | 'RESOLVED' | 'CLOSED';
export type Level = 'TRACE' | 'DEBUG' | 'INFO' | 'WARN' | 'ERROR' | 'FATAL';
export type Health = 'HEALTHY' | 'DEGRADED' | 'CRITICAL' | 'IDLE';
export type Criticality = 'LOW' | 'MEDIUM' | 'HIGH' | 'CRITICAL';
export type Relation = 'TRIGGER' | 'ROOT_CAUSE_CANDIDATE' | 'SAME_TRACE' | 'SAME_FINGERPRINT' | 'DEPENDENCY' | 'CONTINUATION';

export interface Page<T> { items: T[]; page: number; size: number; totalItems: number; totalPages: number; }

export interface User {
  id: string; email: string; displayName: string; role: Role; status: 'ACTIVE' | 'DISABLED';
  createdAt: string; lastLoginAt?: string;
}
export interface LoginResponse { accessToken: string; tokenType: string; expiresAt: string; user: User; }
export interface Person { id: string; displayName: string; }

export interface IncidentSummary {
  id: string; key: string; title: string; severity: Severity; status: IncidentStatus;
  primaryService?: string; affectedServices: string[]; startedAt: string; lastEventAt: string; resolvedAt?: string;
  eventCount: number; score: number; confidence?: number; assignee?: Person; detectionRule: string; ruleLabel: string;
  durationSeconds: number;
}

export interface Recommendation {
  action: string; rationale?: string; risk: 'LOW' | 'MEDIUM' | 'HIGH'; requiresApproval: boolean; sourceIds?: string[];
  approval?: { status: 'PENDING' | 'APPROVED' | 'REJECTED' | 'NOT_REQUIRED'; by?: string; at?: string; note?: string };
}
export interface EvidenceItem {
  eventId: string; reason: string; service?: string; timestamp?: string; level?: Level; message?: string; exceptionType?: string;
}
export interface SourceItem { sourceId: string; title: string; reason?: string; }

export interface Analysis {
  id: string; status: 'PENDING' | 'COMPLETED' | 'FAILED'; summary?: string; probableRootCause?: string; severity?: Severity;
  confidence?: number; affectedServices?: string[]; evidence?: EvidenceItem[]; alternativeHypotheses?: string[];
  recommendations?: Recommendation[]; sources?: SourceItem[]; provider?: string; model?: string; promptVersion?: string;
  degraded: boolean; error?: string; latencyMs?: number; inputTokens?: number; outputTokens?: number; requestedBy?: string;
  createdAt: string;
}

export interface ScoreFactor { name: string; detail: string; points: number; }

export interface IncidentDetail {
  incident: IncidentSummary; rootCause?: string; resolutionSummary?: string; team?: string;
  signals: Record<string, unknown>; acknowledgedAt?: string; mitigatedAt?: string; closedAt?: string;
  allowedTransitions: IncidentStatus[]; relationCounts: Record<string, number>; latestAnalysis?: Analysis;
  commentCount: number; similarIncidents: IncidentSummary[];
}

export interface TimelineEvent {
  id: string; timestamp: string; service: string; level: Level; message: string; exceptionType?: string;
  httpStatus?: number; endpoint?: string; traceId?: string; fingerprint: string; relation?: Relation; score: number;
}
export interface Activity { id: string; type: string; actor?: string; from?: string; to?: string; message?: string; at: string; }
export interface Timeline { events: TimelineEvent[]; activity: Activity[]; }
export interface Comment { id: string; author?: Person; body: string; createdAt: string; }

export interface LogEvent {
  id: string; eventId: string; timestamp: string; service: string; environment: string; level: Level; message: string;
  exceptionType?: string; stackTrace?: string; fingerprint: string; traceId?: string; requestId?: string; host?: string;
  container?: string; httpStatus?: number; endpoint?: string; latencyMs?: number; metadata?: Record<string, unknown>;
}
export interface IngestResult { received: number; accepted: number; duplicates: number; rejected: number; rejections: { index: number; reason: string }[]; }
export interface Fingerprint { fingerprint: string; service: string; count: number; lastSeen: string; sampleMessage?: string; exceptionType?: string; template?: string; }
export interface Quarantined { id: string; receivedAt: string; source: string; reason: string; rawPayload?: string; }

export interface ServiceStats {
  total: number; errors: number; http5xx: number; avgLatencyMs?: number; p95LatencyMs?: number; errorRate: number;
  activeIncidents: number; health: Health;
}
export interface Ref { id: string; name: string; }
export interface Service {
  id: string; name: string; environment: string; ownerTeam?: string; criticality: Criticality; description?: string;
  detectionConfig?: Record<string, unknown>; lastSeenAt?: string; dependsOn: Ref[]; dependents: Ref[]; stats?: ServiceStats;
}
export interface GraphNode { id: string; name: string; environment: string; criticality: Criticality; health: Health; errorRate: number; activeIncidents: number; }
export interface ServiceGraph { nodes: GraphNode[]; edges: { from: string; to: string }[]; }

export interface SeriesPoint { t: string; total: number; errors: number; warnings: number; }
export interface MetricsSummary {
  windowMinutes: number; generatedAt: string; bucketMinutes: number; series: SeriesPoint[];
  ingestion: { events: number; errors: number; warnings: number; eventsPerMinute: number; errorRate: number; quarantined: number; pipeline: string };
  latency: { avgMs?: number; p50Ms?: number; p95Ms?: number; p99Ms?: number; samples?: number };
  incidents: { active: number; createdInWindow: number };
  ai: { serviceStatus: 'UP' | 'DOWN'; provider?: string; model?: string; embeddingModel?: string; analyses24h: number; degraded24h: number; avgLatencyMs: number; tokens24h: number };
  knowledge: { chunks: number; embeddedChunks: number };
  system: { cpuLoad?: number; processCpuLoad?: number; memoryUsed?: number; heapUsed: number; diskUsed: number; threads: number; uptimeSeconds: number; liveSubscribers: number };
}
export interface IncidentStats {
  byStatus: Record<IncidentStatus, number>; activeBySeverity: Record<Severity, number>; active: number; last30Days: number;
  mttaSeconds?: number; mttrSeconds?: number;
}

export interface KnowledgeDocument {
  id: string; title: string; sourceType: string; fileName?: string; status: 'PROCESSING' | 'INDEXED' | 'FAILED'; version: number;
  chunkCount: number; warning?: string; tags?: string[]; uploadedBy?: string; createdAt: string; updatedAt: string; embeddedChunks: number;
}
export interface KnowledgeHit { chunkId: string; documentId: string; title: string; content: string; score: number; vectorScore: number; keywordScore: number; }

export interface AuditEvent { id: string; timestamp: string; actor?: string; action: string; resourceType?: string; resourceId?: string; outcome: string; ip?: string; metadata?: Record<string, unknown>; }

export interface Scenario { id: string; name: string; description: string; durationSeconds: number; }
export interface DemoStatus { backgroundTraffic: boolean; runningScenario?: string; scenarios: Scenario[]; }
