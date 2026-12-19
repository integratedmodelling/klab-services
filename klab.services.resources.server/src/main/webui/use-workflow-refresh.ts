import { onActivated, onBeforeUnmount, onDeactivated, onMounted, ref, watch } from "vue";
import type { ServiceApi } from "@klab-dashboard/services/api";

/** Subscribe only while the selected asset's workflow action is on screen. */
export function useWorkflowRefresh(
  api: ServiceApi,
  endpoint: () => string | undefined,
  refresh: (signal: AbortSignal) => Promise<void>,
) {
  const active = ref(true);
  const visible = ref(!document.hidden);
  const visibilityChanged = () => { visible.value = !document.hidden; };
  onMounted(() => document.addEventListener("visibilitychange", visibilityChanged));
  onBeforeUnmount(() => document.removeEventListener("visibilitychange", visibilityChanged));
  onActivated(() => { active.value = true; });
  onDeactivated(() => { active.value = false; });

  watch([endpoint, active, visible], ([path, shown, foreground], _, cleanup) => {
    const events = api.events;
    if (!path || !shown || !foreground || !events) return;
    const controller = new AbortController();
    const { signal } = controller;
    let retry: number | undefined;
    let delay = 1000;
    cleanup(() => {
      controller.abort();
      window.clearTimeout(retry);
    });

    const connect = async () => {
      try {
        const reader = (await events(path, signal)).getReader();
        const decoder = new TextDecoder();
        try {
          let partial = "";
          while (!signal.aborted) {
            const { value, done } = await reader.read();
            if (done) break;
            // The server sends only single-line refresh signals and SSE keepalive comments.
            const lines = (partial + decoder.decode(value, { stream: true })).split(/\r?\n/);
            partial = lines.pop() ?? "";
            if (!signal.aborted && lines.some(line => /^data: ?refresh$/.test(line))) {
              await refresh(signal);
              delay = 1000;
            }
          }
        } finally {
          await reader.cancel().catch(() => {});
        }
      } catch (error) {
        if (error instanceof Error && /^(403|404)\b/.test(error.message)) return;
      }
      // Only a dropped stream needs a timer. The first event reconciles missed changes.
      if (!signal.aborted) {
        retry = window.setTimeout(connect, delay);
        delay = Math.min(delay * 2, 30_000);
      }
    };
    void connect();
  }, { immediate: true });
}
