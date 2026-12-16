export type UserInfo = {
  name: string;
  role: string;
  admin: boolean;
};

export type Overview = {
  datasets: number;
  publishedDatasets: number;
  metrics: number;
  sources: number;
  principals: number;
  bindings: number;
  directories: number;
  subjects: number;
  users: number;
  keys: number;
  flows: number;
  publishedFlows: number;
  mcpTools: number;
  connections: number;
  pendingApprovals: number;
  executions: number;
  importJobs: number;
  importTemplates: number;
  reconcile: number;
};

export type Subject = {
  name: string;
  description: string;
  enabled: boolean;
  createdAt: string;
  updatedAt: string;
  flows: { flowId: string; preview: boolean; execute: boolean }[];
  templates: { templateId: string; preview: boolean; commit: boolean }[];
  dataBindings: Record<string, string>;
};

export type KeyRecord = {
  id: string;
  name: string;
  prefix: string;
  subject: string;
  scopes: string[];
  expiresAt: number | null;
  revoked: boolean;
  createdAt: string;
  lastUsedAt: string | null;
};

export type ConsoleUser = {
  name: string;
  role: string;
  admin: boolean;
  enabled: boolean;
  version: number;
  createdAt: string;
  updatedAt: string;
};

export type RiskTier = "safe_write" | "guarded_write" | "high_risk";

export type NodeCategory = "trigger" | "connector" | "transform" | "control" | "reliability";

export type NodeConfigProperty = {
  type?: string;
  title?: string;
  description?: string;
  [key: string]: unknown;
};

export type NodeCatalogItem = {
  kind: string;
  title: string;
  description: string;
  category: NodeCategory | string;
  icon: string;
  effect: string;
  external: boolean;
  connectionRequired: boolean;
  debugOnly: boolean;
  requiresPlugin: boolean;
  available: boolean;
  defaultConfig: Record<string, unknown>;
  configSchema: {
    type?: string;
    properties?: Record<string, NodeConfigProperty>;
    required?: string[];
  };
  hints: string[];
};

export type NodeCatalog = {
  version: string;
  categories: string[];
  nodes: NodeCatalogItem[];
};

export type FlowNodeDsl = {
  id: string;
  category: NodeCategory;
  kind: string;
  label: string;
  description?: string;
  config?: Record<string, unknown>;
  position?: { x: number; y: number };
};

export type FlowEdgeDsl = {
  id?: string;
  source: string;
  target: string;
  label?: string;
};

export type FlowDsl = {
  version: string;
  id?: string;
  name?: string;
  description?: string;
  tags?: string[];
  layout?: string;
  nodes: FlowNodeDsl[];
  edges: FlowEdgeDsl[];
  exposure?: Record<string, unknown>;
  dataSource?: Record<string, unknown>;
  [key: string]: unknown;
};

export type FlowRecord = {
  id: string;
  name: string;
  description: string;
  status: "DRAFT" | "PUBLISHED";
  dsl: FlowDsl;
  mcpEnabled: boolean;
  toolName: string;
  riskTier: RiskTier;
  dryRunSupported: boolean;
  idempotencyKeyExpr: string;
  createdAt: string;
  updatedAt: string;
  calls?: number;
  lastUsedAt?: string | null;
};

export type ConnectionRecord = {
  id: string;
  name: string;
  kind: string;
  endpoint: string;
  status: string;
  description: string;
  username?: string | null;
  hasCredentials?: boolean;
  options?: Record<string, unknown>;
  createdAt: string;
  updatedAt: string;
};

export type StepRecord = {
  nodeId: string;
  nodeName: string;
  category: string;
  status: "success" | "failed" | "running" | "skipped";
  durationMs: number;
  output?: unknown;
  error?: string | null;
};

export type ExecutionRecord = {
  id: string;
  executionId?: string;
  flowId: string;
  flowName: string;
  triggerSource: string;
  status: string;
  dryRun: boolean;
  idempotencyKey?: string | null;
  input?: unknown;
  output?: unknown;
  steps?: StepRecord[];
  pendingNodeId?: string | null;
  durationMs?: number | null;
  error?: string | null;
  createdAt: string;
  finishedAt?: string | null;
  traceId?: string | null;
  subject?: string | null;
  flowVersion?: string | null;
  effects?: { node_id: string; state: string }[];
  approval?: ApprovalRecord;
  approvalId?: string;
  approvalRequired?: boolean;
  waitingCallback?: boolean;
  callbackToken?: string;
  callbackPath?: string;
  waitExpiresAt?: number;
  waitKind?: string;
  plannedSteps?: unknown;
  dryRunSummary?: unknown;
};

export type ApprovalRecord = {
  id: string;
  type: string;
  executionId: string;
  flowId: string;
  flowName: string;
  toolName: string;
  clientSource: string;
  requester: string;
  riskTier: RiskTier;
  summary: string;
  targetSystem: string;
  dryRunDiff?: unknown;
  status: string;
  createdAt: string;
  resolvedAt?: string | null;
  resolvedBy?: string | null;
};

export type ImportTemplateRecord = {
  id: string;
  name: string;
  description: string;
  columns: { name: string; label: string; required: boolean; type: "string" | "number" | "date" }[];
  createdAt: string;
};

export type ImportJobRecord = {
  id: string;
  jobId?: string;
  templateId: string;
  templateName: string;
  fileName: string;
  status: string;
  totalRows: number;
  validRows: number;
  errorRows: number;
  subject?: string;
  createdAt: string;
};

export type AuditRecord = {
  id: string;
  time: number;
  actor?: string;
  actorType?: string;
  subject?: string;
  category?: string;
  action?: string;
  target?: string;
  outcome?: string;
  detail?: unknown;
  client?: string;
  elapsedMs?: number;
  source?: string;
};

export type McpMeta = {
  baseUrl: string;
  mcpUrl: string;
  oauthEnabled: boolean;
  clientId: string;
  redirectUri: string;
  issuer: string;
  resource: string;
  authorizationEndpoint: string;
  tokenEndpoint: string;
  revocationEndpoint: string;
  protectedResourceMetadata: string;
  transport: string;
  version: string;
  scopes: string[];
  tools: { name: string; domain: string; scopes: string[]; description: string }[];
};

export type DataState = {
  user?: string;
  admin?: boolean;
  services?: string[];
  dialects?: Record<string, { nativeRls?: boolean; compatMode?: boolean }>;
  sources?: Record<string, { kind: string; host: string; port: number; database: string; version: number }>;
  catalogStats?: Record<string, number>;
  principals?: {
    id: string;
    service: string;
    login: string;
    region: string;
    detail: boolean;
    scopes?: Record<string, unknown>;
    compat: boolean;
    version: number;
  }[];
  managed?: boolean;
  changes?: Record<string, unknown>;
  bindings?: Record<string, string>;
  events?: AuditRecord[];
  alerts?: { id: string; kind: string; source: string; handled: boolean }[];
};
