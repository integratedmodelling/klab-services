<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, onMounted, ref, watch } from "vue";
import LoginControl from "@klab-dashboard/components/LoginControl.vue";
import { serviceApi } from "@klab-dashboard/services/api";
import { authState, initializeAuthentication } from "@klab-dashboard/services/auth";
import type { DashboardConfiguration, DashboardContext } from "@klab-dashboard/types";
import { isTwinPublicationKey } from "../twin/twin-links";

const props = defineProps<{ twinKey: string }>();
const publication = computed(() => isTwinPublicationKey(props.twinKey));
const Explorer = defineAsyncComponent(() => import("../twin/RuntimeTwinMap.vue"));
const Application = defineAsyncComponent(() => import("@klab-dashboard/components/ActorApplication.vue"));
const context = { api: serviceApi, auth: authState };
const ready = ref(false);
const configError = ref("");
const applicationContext = ref<DashboardContext>();
type TwinInterface = { twinId: string; urn: string | null; templateInstance?: boolean };
const application = ref<TwinInterface>();
const checking = ref(false);
const explorer = ref(false);
const unavailable = ref(false);
const twinTitle = ref("");
const pageTitle = computed(() => publication.value ? "Published digital twin"
  : ((!application.value?.urn || explorer.value) && twinTitle.value) || "Digital twin");

function refreshRestoredPublication(event: PageTransitionEvent) {
  if (event.persisted && publication.value) location.reload();
}

onBeforeUnmount(() => window.removeEventListener("pageshow", refreshRestoredPublication));

watch(() => [ready.value, authState.authenticated, authState.username, props.twinKey], async (_, __, cleanup) => {
  application.value = undefined;
  twinTitle.value = "";
  explorer.value = false;
  unavailable.value = false;
  checking.value = !publication.value && ready.value && authState.authenticated;
  if (!checking.value) return;
  const controller = new AbortController();
  cleanup(() => controller.abort());
  try {
    const result = await serviceApi.get<TwinInterface>(
      `runtime-twin/${encodeURIComponent(props.twinKey)}/interface`, true, { signal: controller.signal, cache: "no-store" });
    if (!controller.signal.aborted) application.value = result;
  } catch {
    // The explorer owns sign-in, missing-twin and access-denied states.
  } finally {
    if (!controller.signal.aborted) checking.value = false;
  }
});

watch(() => [application.value, explorer.value, authState.authenticated] as const, ([current, fallback, authenticated], _, cleanup) => {
  if (!current?.templateInstance || !current.urn || fallback || !authenticated) return;
  const controller = new AbortController();
  const pulse = () => {
    if (document.hidden) return;
    void serviceApi.request(`runtime-dashboard/twins/${encodeURIComponent(props.twinKey)}/presence`,
      { method: "POST", signal: controller.signal }).catch(() => {});
  };
  const timer = window.setInterval(pulse, 30_000);
  document.addEventListener("visibilitychange", pulse);
  cleanup(() => {
    controller.abort();
    window.clearInterval(timer);
    document.removeEventListener("visibilitychange", pulse);
  });
});

onMounted(async () => {
  document.title = "Digital twin · k.LAB Runtime";
  if (publication.value) {
    window.addEventListener("pageshow", refreshRestoredPublication);
    ready.value = true;
    return;
  }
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
      <h1 :title="pageTitle">{{ pageTitle }}</h1>
      <div class="twin-actions">
        <q-btn v-if="application?.urn && !unavailable" flat no-caps
          :label="explorer ? 'Open application' : 'Open standard explorer'" @click="explorer = !explorer" />
        <LoginControl v-if="!publication && ready && !configError" :auth="authState" />
      </div>
    </header>
    <p v-if="!publication && (configError || authState.error)" class="twin-message" role="alert">{{ configError || authState.error }}</p>
    <p v-if="unavailable" class="twin-message" role="status">The twin application is unavailable. The standard explorer is open.</p>
    <main class="twin-content" aria-label="Digital twin">
      <Application v-if="!checking && authState.authenticated && application?.urn && applicationContext && !explorer"
        :urn="application.urn" :twin-id="application.twinId" :context="applicationContext"
        @unavailable="unavailable = true; explorer = true" />
      <Explorer v-else-if="ready && !checking" :twin-key="twinKey" :context="context" :publication="publication" standalone @title="twinTitle = $event" />
      <p v-else class="twin-message" role="status">Loading digital twin…</p>
    </main>
  </div>
</template>

<style scoped>
.twin-page { display: flex; flex-direction: column; height: 100dvh; min-height: 320px; color: var(--klab-ink); background: var(--klab-background); }
.twin-header { display: flex; justify-content: space-between; align-items: center; gap: 8px; padding: 3px 12px; background: var(--klab-surface); border-bottom: 1px solid var(--klab-border); }
.twin-header h1 { margin: 0; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 1rem; font-weight: 600; line-height: 1.4; }
.twin-actions { flex: none; display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 4px; }
.twin-actions :deep(.q-btn) { min-height: 32px; padding: 3px 8px; font-size: .875rem; }
.twin-content { display: flex; flex: 1; min-height: 0; flex-direction: column; }
.twin-message { margin: 0; padding: 12px 16px; }
@media (max-width: 520px) {
  .twin-header h1 { white-space: normal; overflow-wrap: anywhere; line-height: 1.2; }
}
</style>
