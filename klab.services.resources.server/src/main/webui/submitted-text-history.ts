import type { AuthState } from "@klab-dashboard/services/auth";

const limit = 5;

export function workflowTextField(workflow: string, field: string) {
  const id = workflow.replace(/^urn:klab:workflow:/, "").split("@", 1)[0];
  return ["workflow", id, field].join(":");
}

/** Capture the account at submission time so a delayed write cannot use a different account. */
export function submittedTextHistory(auth: AuthState) {
  const username = auth.authenticated && auth.username ? auth.username : "";
  const endpoint = new URL("api/v1/", document.baseURI).href;
  const key = (field: string) => "klab.submitted-text." + JSON.stringify([endpoint, username, field]);

  function read(storage: "localStorage" | "sessionStorage", field: string): string[] {
    try {
      const entries: unknown = JSON.parse(window[storage].getItem(key(field)) ?? "[]");
      return Array.isArray(entries)
        ? entries.filter((entry): entry is string => typeof entry === "string").slice(0, limit)
        : [];
    } catch { return []; }
  }

  function combined(field: string) {
    return [...new Set([...read("localStorage", field), ...read("sessionStorage", field)])].slice(0, limit);
  }

  async function store(field: string, value?: string) {
    const update = () => {
      const previous = combined(field);
      const entries = value === undefined ? previous : [value, ...previous.filter(entry => entry !== value)].slice(0, limit);
      try {
        localStorage.setItem(key(field), JSON.stringify(entries));
        sessionStorage.removeItem(key(field));
      } catch {
        // History still works in this tab when persistent storage is blocked.
        try { sessionStorage.setItem(key(field), JSON.stringify(entries)); }
        catch { /* History is optional when browser storage is unavailable or full. */ }
      }
    };
    if (navigator.locks) {
      try {
        await navigator.locks.request(key(field), update);
        return;
      } catch { /* Use the same write on browsers that decline locks. */ }
    }
    update();
  }

  function recent(field: string): string[] {
    if (!username || !field) return [];
    const entries = combined(field);
    if (read("sessionStorage", field).length) void store(field);
    return entries;
  }

  async function remember(values: Record<string, unknown>) {
    if (!username) return;
    await Promise.all(Object.entries(values)
      .filter(([field, value]) => field && typeof value === "string" && value.trim() && value.length <= 65536)
      .map(([field, value]) => store(field, value as string)));
  }

  return { recent, remember };
}
