export interface Channel {
  id: string;
  name: string;
  url: string;
  public: boolean;
  group?: string;
  number?: number;
  logo?: string;
  backups?: string[];
  familyOnly?: boolean;
  skipGlobalDisable?: boolean;
  familyOnlyUrls?: string[];
}
export interface HealthLine {
  lineId: string;
  url: string;
  originalPriority: number;
  effectivePriority: number;
  status: "ok" | "failed" | "unknown";
  latencyMs: number | null;
  resolution: string | null;
  consecutiveFailures: number;
  degraded: boolean;
  familyOnly: boolean;
  skipGlobalDisable: boolean;
  checkedAt: number | null;
  error: string;
  note: string;
  probeSource: string;
}
export interface HealthChannel {
  channelId: string;
  name: string;
  group: string;
  familyOnly: boolean;
  lines: HealthLine[];
}
export interface HealthSummary {
  probeSource: string;
  totalChannels: number;
  totalLines: number;
  okLines: number;
  failedLines: number;
  unknownLines: number;
  degradedLines: number;
  familyOnlyLines: number;
  lastCheckedAt: number | null;
}
export interface HealthHistoryItem {
  lineId: string;
  channelId: string;
  status: "ok" | "failed" | "unknown";
  latencyMs: number | null;
  resolution: string | null;
  error: string;
  checkedAt: number;
  probeSource: string;
}
export interface HealthSnapshot {
  probeSource: string;
  probeNotice: string;
  degradeThreshold: number;
  scheduledEnabled: boolean;
  intervalSeconds: number;
  lastCheckedAt: number | null;
  summary: HealthSummary;
  channels: HealthChannel[];
  history: HealthHistoryItem[];
}
export interface Programme {
  channelId: string;
  title: string;
  start: number;
  end: number;
  replayUrl?: string | null;
}
export interface OverviewDevices {
  total: number;
  enabled: number;
  disabled: number;
  limit: number | null;
  graceDays: number;
  nearLimit: boolean;
  atLimit: boolean;
  capacityStatus: "unlimited" | "normal" | "near_limit" | "at_limit";
}
export interface OverviewSourceFailure {
  channelId: string;
  channelName: string;
  lineId: string;
  status: "ok" | "failed" | "unknown";
  degraded: boolean;
  familyOnly: boolean;
  error: string;
  note: string;
  checkedAt: number | null;
}
export interface OverviewSources {
  probeSource: string;
  probeNotice: string;
  totalChannels: number;
  totalLines: number;
  okLines: number;
  failedLines: number;
  unknownLines: number;
  degradedLines: number;
  familyOnlyLines: number;
  lastCheckedAt: number | null;
  recentFailures: OverviewSourceFailure[];
}
export interface OverviewFailedSubscription {
  source: string;
  runs: number;
  error: string;
}
export interface OverviewSubscriptions {
  configured: number;
  active: number;
  failed: number;
  failedItems: OverviewFailedSubscription[];
}
export interface OverviewCatalogs {
  configured: number;
  enabled: number;
  disabled: number;
}
export interface OverviewAppUpdate {
  versionCode: number;
  versionName: string;
  mode: "silent" | "recommended" | "required" | string;
  size: number;
}
export interface OverviewRelease {
  revision: number;
  draftVersion: number;
  draftChannelCount: number;
  publishedChannelCount: number;
  hasUnpublishedChanges: boolean;
  appUpdate: OverviewAppUpdate | null;
}
export interface AdminOverview {
  generatedAt: number;
  degradedModules: string[];
  devices: OverviewDevices;
  sources: OverviewSources;
  subscriptions: OverviewSubscriptions;
  catalogs: OverviewCatalogs;
  release: OverviewRelease;
}
export interface Draft {
  guide?: Programme[];
  channels: Channel[];
  playback?: { firstFrameMs: number; stallMs: number; retryMs: number };
  version: number;
  revision: number;
  defaultChannelId: string | null;
}
export interface DiagnosticEvent {
  id: number;
  deviceId: string;
  deviceModel: string;
  androidVersion: string;
  appVersion: string;
  configRevision: number | null;
  configRefreshedAtMs: number | null;
  failureReason: string;
  lineId: string | null;
  decoderError: string | null;
  firstFrameMs: number | null;
  stallCount: number;
  occurredAtMs: number;
  receivedAtMs: number;
}
export interface DiagnosticsResponse {
  events: DiagnosticEvent[];
  limit: number;
  maxStored: number;
}
export interface GroupChannel {
  id: string;
  name: string;
  url: string;
  group?: string;
  number?: number;
  logo?: string;
  backups?: string[];
  headers?: Record<string, string>;
}
export interface FeatureOverrides {
  elder?: boolean | null;
  favoritesOnly?: boolean | null;
  movies?: boolean | null;
  series?: boolean | null;
  search?: boolean | null;
}
export interface FamilyOverrides {
  blockedChannels?: string[] | null;
  blockedCategories?: string[] | null;
  blockedKeywords?: string[] | null;
  pinRequired?: boolean | null;
  hasPin?: boolean;
  newPin?: string;
}
export interface GroupOverrides {
  defaultChannelId?: string | null;
  channels?: GroupChannel[] | null;
  features?: FeatureOverrides | null;
  family?: FamilyOverrides | null;
}
export interface DeviceGroup {
  groupId: string;
  name: string;
  overrides: GroupOverrides;
  deviceCount: number;
}
export interface DeviceItem {
  deviceId: string;
  enabled: boolean;
  groupId: string | null;
}
let token = "";
export async function request<T>(
  path: string,
  method = "GET",
  body?: unknown,
): Promise<T> {
  const response = await fetch("/v1/admin/" + path, {
    method,
    headers: {
      ...(body instanceof FormData
        ? {}
        : { "Content-Type": "application/json" }),
      ...(token ? { Authorization: "Bearer " + token } : {}),
    },
    body:
      body instanceof FormData
        ? body
        : body !== undefined
          ? JSON.stringify(body)
          : undefined,
  });
  if (response.status === 401) token = "";
  if (!response.ok) {
    const error = await response.json().catch(() => null);
    throw new Error(error?.message ?? "管理服务不可用，请稍后重试");
  }
  return response.status === 204 ? (undefined as T) : response.json();
}
export async function login(password: string) {
  token = (await request<{ token: string }>("login", "POST", { password }))
    .token;
}
export function authenticated() {
  return !!token;
}
export async function logout() {
  try {
    await request("logout", "POST");
  } finally {
    token = "";
  }
}
