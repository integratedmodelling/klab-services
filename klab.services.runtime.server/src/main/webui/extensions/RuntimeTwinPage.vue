<script setup lang="ts">
import { defineAsyncComponent, onMounted, ref, watch } from "vue";
import LoginControl from "@klab-dashboard/components/LoginControl.vue";
import { serviceApi } from "@klab-dashboard/services/api";
import { authState, initializeAuthentication } from "@klab-dashboard/services/auth";
import type { DashboardConfiguration, DashboardContext } from "@klab-dashboard/types";

const props = defineProps<{ twinKey: string }>();
const Explorer = defineAsyncComponent(() => import("../twin/RuntimeTwinMap.vue"));
const Application = defineAsyncComponent(() => import("@klab-dashboard/components/ActorApplication.vue"));
const context = { api: serviceApi, auth: authState };
const ready = ref(false);
const configError = ref("");
const applicationContext = ref<DashboardContext>();
const application = ref<{ twinId: string; urn: string | null }>();
const checking = ref(false);
const explorer = ref(false);
const unavailable = ref(false);

watch(() => [ready.value, authState.authenticated, authState.username, props.twinKey], async (_, __, cleanup) => {
  application.value = undefined;
  explorer.value = false;
  unavailable.value = false;
  checking.value = ready.value && authState.authenticated;
  if (!checking.value) return;
  const controller = new AbortController();
  cleanup(() => controller.abort());
  try {
    const result = await serviceApi.get<{ twinId: string; urn: string | null }>(
      `runtime-twin/${encodeURIComponent(props.twinKey)}/interface`, true, { signal: controller.signal, cache: "no-store" });
    if (!controller.signal.aborted) application.value = result;
  } catch {
    // The explorer owns sign-in, missing-twin and access-denied states.
  } finally {
    if (!controller.signal.aborted) checking.value = false;
  }
});

onMounted(async () => {
  document.title = "Digital twin · k.LAB Runtime";
  try {
    const config = await serviceApi.get<DashboardConfiguration>("public/ui/config", false, { cache: "no-store" });
    applicationContext.value = { ...context, config, status: null, capabilities: null, refresh: async () => {} };
    await initializeAuthentication(config.authentication);
  } catch {
    configError.value = "Sign-in is unavailable. Reload the page to try again.";
  } finally {
    ready.value = true;
  }
});
</script>

<template>
  <div class="twin-page">
    <header class="twin-header">
      <h1>Digital twin</h1>
      <div class="twin-actions">
        <q-btn v-if="application?.urn && !unavailable" flat no-caps
          :label="explorer ? 'Open application' : 'Open standard explorer'" @click="explorer = !explorer" />
        <LoginControl v-if="ready && !configError" :auth="authState" />
      </div>
    </header>
    <p v-if="configError || authState.error" class="twin-message" role="alert">{{ configError || authState.error }}</p>
    <p v-if="unavailable" class="twin-message" role="status">The twin application is unavailable. The standard explorer is open.</p>
    <main class="twin-content" aria-label="Digital twin">
      <Application v-if="!checking && authState.authenticated && application?.urn && applicationContext && !explorer"
        :urn="application.urn" :twin-id="application.twinId" :context="applicationContext"
        @unavailable="unavailable = true; explorer = true" />
      <Explorer v-else-if="ready && !checking" :twin-key="twinKey" :context="context" standalone />
      <p v-else class="twin-message" role="status">Loading digital twin…</p>
    </main>
  </div>
</template>

<style scoped>
.twin-page { display: flex; flex-direction: column; min-height: 100dvh; color: var(--klab-ink); background: var(--klab-ground); }
.twin-header { display: flex; justify-content: space-between; align-items: center; gap: 12px; padding: 8px 16px; background: var(--klab-surface); border-bottom: 1px solid var(--klab-border); }
.twin-header h1 { margin: 0; font-size: 1.125rem; font-weight: 650; line-height: 1.4; }
.twin-actions { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 4px; }
.twin-content { display: flex; flex: 1; flex-direction: column; }
.twin-message { margin: 0; padding: 12px 16px; }
</style>
