export interface Channel {
  id: string;
  name: string;
  url: string;
  public: boolean;
  group?: string;
  number?: number;
  logo?: string;
  backups?: string[];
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
let token = "";
export async function request<T>(
  path: string,
  method = "GET",
  body?: unknown,
): Promise<T> {
  const response = await fetch("/v1/admin/" + path, {
    method,
    headers: {
      "Content-Type": "application/json",
      ...(token ? { Authorization: "Bearer " + token } : {}),
    },
    body: JSON.stringify(body),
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
