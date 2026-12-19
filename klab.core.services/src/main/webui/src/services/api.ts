import { accessToken, invalidateServiceAuthentication } from "./auth";

interface ServiceRequestInit extends RequestInit {
  /** True uses the default HTTP 400; pass explicit statuses for a narrower action's errors. */
  includeProblemDetail?: boolean | readonly number[];
}

export interface ServiceApi {
  get<T = Record<string, unknown>>(path: string, authenticated?: boolean, init?: RequestInit): Promise<T>;
  request<T = unknown>(path: string, init?: ServiceRequestInit): Promise<T>;
  text?(path: string, init?: RequestInit): Promise<string>;
  events?(path: string, signal: AbortSignal): Promise<ReadableStream<Uint8Array>>;
}

async function send(path: string, init: ServiceRequestInit = {},
                    authenticated = !path.startsWith("public/")): Promise<Response> {
  const { includeProblemDetail, ...options } = init;
  const headers = new Headers(options.headers);
  if (!headers.has("Accept")) headers.set("Accept", "application/json");

  // Public dashboard data remains available even when the hub or sign-in is unavailable.
  const token = authenticated ? await accessToken() : undefined;
  if (token) headers.set("Authorization", `Bearer ${token}`);

  const response = await fetch(path, { ...options, headers, credentials: "omit" });
  if (!response.ok) {
    if (token && response.status === 401) invalidateServiceAuthentication();
    let detail = "";
    const exposeDetail = typeof includeProblemDetail === "boolean"
      ? includeProblemDetail && response.status === 400
      : includeProblemDetail?.includes(response.status);
    if (exposeDetail) {
      const problem = await response.json().catch(() => undefined);
      if (typeof problem?.detail === "string") detail = " · " + problem.detail;
    }
    throw new Error(`${response.status} ${response.statusText}${detail}`);
  }
  return response;
}

async function request<T>(path: string, init: ServiceRequestInit = {}, authenticated = !path.startsWith("public/")): Promise<T> {
  const response = await send(path, init, authenticated);
  // Spring's nullable @ResponseBody methods also return an empty 200, not just 204.
  const body = await response.text();
  if (!body.trim()) return undefined as T;
  try { return JSON.parse(body) as T; }
  catch { throw new Error(`Invalid JSON from ${path} (HTTP ${response.status})`); }
}

export const serviceApi: ServiceApi = {
  // Native EventSource cannot send the dashboard's bearer header.
  events: async (path, signal) => {
    const response = await send(path, { headers: { Accept: "text/event-stream" }, signal, cache: "no-store" });
    if (!response.body || !response.headers.get("content-type")?.startsWith("text/event-stream")) {
      await response.body?.cancel();
      throw new Error("Expected an event stream");
    }
    return response.body;
  },
  get: (path, authenticated, init) => request(path, init, authenticated),
  request,
  text: async (path, init = {}) => {
    const headers = new Headers(init.headers); headers.set("Accept", "text/plain");
    return (await send(path, { ...init, headers })).text();
  },
};
