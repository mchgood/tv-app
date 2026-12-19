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
export interface Draft {
  guide?: Programme[];
  channels: Channel[];
  playback?: { firstFrameMs: number; stallMs: number; retryMs: number };
  version: number;
  revision: number;
  defaultChannelId: string | null;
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
    body: body instanceof FormData ? body : JSON.stringify(body),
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
