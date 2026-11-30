<script setup lang="ts">
import { ref, watch } from "vue";
import type { DashboardContext } from "@klab-dashboard/types";
import RuntimeOverview from "./RuntimeOverview.vue";
import { catalogEndpoint, persistencePolicy } from "./twins";
import type { TwinPage } from "./twins";

const props = defineProps<{ context: DashboardContext }>();
const id = new URLSearchParams(window.location.search).get("twin");
const twin = ref<TwinPage>();
const error = ref("");

watch(() => [props.context.auth.authenticated, props.context.auth.username] as const,
  async ([authenticated], _, onCleanup) => {
    twin.value = undefined;
    error.value = "";
    if (!id) return;
    const request = new AbortController();
    onCleanup(() => request.abort());
    try {
      const result = await props.context.api.request<TwinPage>(
        `${catalogEndpoint(authenticated)}/twins/${encodeURIComponent(id)}`, { signal: request.signal },
      );
      if (!request.signal.aborted) {
        if (!result) {
          error.value = "Digital twin unavailable.";
          return;
        }
        twin.value = result;
        if (authenticated) {
          const pulse = () => {
            if (document.hidden) return;
            void props.context.api.request(
              `${catalogEndpoint(true)}/twins/${encodeURIComponent(id)}/presence`,
              { method: "POST", signal: request.signal },
            ).catch(() => {});
          };
          pulse();
          const timer = window.setInterval(pulse, 30_000);
          document.addEventListener("visibilitychange", pulse);
          onCleanup(() => {
            request.abort();
            window.clearInterval(timer);
            document.removeEventListener("visibilitychange", pulse);
          });
        }
      }
    } catch {
      if (!request.signal.aborted) error.value = "Digital twin unavailable.";
    }
  }, { immediate: true });
</script>

<template>
  <RuntimeOverview v-if="!id" :context="context" />
  <q-card v-else flat class="twin-page">
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-else-if="!twin" role="status">Loading digital twin…</p>
    <template v-else>
      <h2>{{ twin.name || twin.id }}</h2>
      <p v-if="twin.description">{{ twin.description }}</p>
      <p>
        <q-icon :name="persistencePolicy(twin.persistence)?.icon ?? 'storage'" aria-hidden="true" />
        {{ persistencePolicy(twin.persistence)?.label ?? twin.persistence }}
      </p>
      <p class="stub">The digital twin workspace is under development.</p>
    </template>
  </q-card>
</template>

<style scoped>
.twin-page {
  padding: 24px; border: 1px solid var(--klab-border); border-radius: var(--klab-radius);
  background: var(--klab-surface); color: var(--klab-ink); overflow-wrap: anywhere;
}
h2 { font-size: 21px; margin: 0 0 8px; }
p { margin: 0 0 8px; }
.stub { color: var(--klab-muted); margin: 16px 0 0; }
</style>
