<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from "vue";
import { copyToClipboard, useQuasar } from "quasar";
import type { DashboardContext, DashboardPanel } from "@klab-dashboard/types";
import { twinPagePath, twinWebKey } from "../twin/twin-links";
import RuntimeDeploymentForm from "../twin/RuntimeDeploymentForm.vue";
import { catalogEndpoint, endpoint, formatIdleTime, persistenceOptions, persistencePolicy } from "./twins";
import type { Session, TwinPage, Workspace } from "./twins";

defineOptions({ dashboardOwnsPreamble: true });
const props = defineProps<{ context: DashboardContext; panel?: DashboardPanel }>();
const quasar = useQuasar();
const workspace = ref<Workspace>();
const elapsedSinceLoad = ref(0);
const loading = ref(false);
const error = ref("");
const dialog = ref<{ kind: "session" } | { kind: "twin"; session: Session }>();
const deploymentProject = new URLSearchParams(location.search).get("deployProject") ?? undefined;
const templateId = new URLSearchParams(location.search).get("updateTemplate") ?? undefined;
const deploymentOpen = ref(!!deploymentProject);
const removal = ref<{ kind: "session" | "twin"; id: string; name: string; twinIds?: string[] }>();
const removalError = ref("");
const deleting = ref(false);
const saving = ref(false);
const formError = ref("");
const name = ref("");
const description = ref("");
const persistence = ref<string>("SERVICE_SHUTDOWN");
const access = ref("");
const gridUrn = ref("");
const gridJson = ref("");
let loadRequest: AbortController | undefined;
let generation = 0;
let catalogReceivedAt = 0;
let idleTimer: number | undefined;
let nextCatalogCheckAt = 0;

function twinHref(id: string) {
  return twinPagePath(twinWebKey(id));
}

async function copyTwinLink(id: string) {
  try {
    await copyToClipboard(new URL(twinHref(id), document.baseURI).href);
    quasar.notify({ message: "Twin link copied." });
  } catch {
    quasar.notify({ message: "Could not copy the twin link." });
  }
}

function resetIdleClock() {
  catalogReceivedAt = performance.now();
  elapsedSinceLoad.value = 0;
}

onMounted(() => {
  idleTimer = window.setInterval(() => {
    const now = performance.now();
    if (workspace.value) elapsedSinceLoad.value = now - catalogReceivedAt;
    if (!document.hidden && !loadRequest && !saving.value && !deleting.value && now >= nextCatalogCheckAt) {
      void load(true);
    }
  }, 5_000);
});

async function load(background = false) {
  loadRequest?.abort();
  const request = loadRequest = new AbortController();
  nextCatalogCheckAt = performance.now() + 15_000;
  if (!background) {
    loading.value = true;
    error.value = "";
  }
  try {
    const result = await props.context.api.request<Workspace>(
      catalogEndpoint(props.context.auth.authenticated), { signal: request.signal, cache: "no-store" },
    );
    if (!request.signal.aborted) {
      resetIdleClock();
      workspace.value = result;
      error.value = "";
    }
  } catch (failure) {
    if (!request.signal.aborted && !background) {
      error.value = `Could not load digital twins. ${(failure as Error).message}`;
    }
  } finally {
    if (loadRequest === request) {
      loadRequest = undefined;
      loading.value = false;
    }
  }
}

watch(() => [props.context.auth.authenticated, props.context.auth.username] as const, () => {
  generation++;
  workspace.value = undefined;
  dialog.value = undefined;
  removal.value = undefined;
  deleting.value = false;
  saving.value = false;
  void load();
}, { immediate: true });
onBeforeUnmount(() => {
  generation++;
  loadRequest?.abort();
  window.clearInterval(idleTimer);
});

function openForm(session?: Session) {
  name.value = "";
  description.value = "";
  persistence.value = "SERVICE_SHUTDOWN";
  access.value = "";
  gridUrn.value = "";
  gridJson.value = "";
  formError.value = "";
  dialog.value = session ? { kind: "twin", session } : { kind: "session" };
}

function confirmRemoval(kind: "session" | "twin", item: { id: string; name: string }, twinIds?: string[]) {
  removalError.value = "";
  removal.value = { kind, id: item.id, name: item.name || item.id, twinIds };
}

async function removeConfirmed() {
  const target = removal.value;
  if (!target || deleting.value) return;
  const current = generation;
  deleting.value = true;
  removalError.value = "";
  try {
    const collection = target.kind === "session" ? "sessions" : "twins";
    await props.context.api.request(`${endpoint}/${collection}/${encodeURIComponent(target.id)}`, {
      method: "DELETE",
      ...(target.twinIds && {
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(target.twinIds),
      }),
    });
    if (current !== generation) return;
    removal.value = undefined;
    await load();
  } catch (failure) {
    if (current !== generation) return;
    const message = (failure as Error).message;
    removalError.value = target.kind === "session" && message.startsWith("409")
      ? "The session’s twin list changed. Cancel, review the list, and confirm again."
      : `Could not delete the ${target.kind}. ${message}`;
  } finally {
    if (current === generation) deleting.value = false;
  }
}

async function save() {
  const form = dialog.value;
  if (!form || saving.value || !name.value.trim()) return;
  formError.value = "";
  let gridDefinition: Record<string, unknown> | undefined;
  if (form.kind === "twin" && gridJson.value.trim()) {
    if (gridUrn.value.trim()) {
      formError.value = "Choose either a named grid or an inline grid.";
      return;
    }
    try {
      const parsed = JSON.parse(gridJson.value);
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) throw new Error();
      gridDefinition = parsed;
    } catch {
      formError.value = "Enter a JSON object for the inline grid.";
      return;
    }
  }
  const path = form.kind === "session"
    ? `${endpoint}/sessions`
    : `${endpoint}/sessions/${encodeURIComponent(form.session.id)}/twins`;
  const body = form.kind === "session" ? { name: name.value.trim() } : {
    name: name.value.trim(),
    description: description.value.trim(),
    persistence: persistence.value,
    access: access.value.trim(),
    gridUrn: gridUrn.value.trim(),
    gridDefinition,
  };
  const current = generation;
  saving.value = true;
  try {
    const created = await props.context.api.request<Session | TwinPage>(path, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
      includeProblemDetail: true,
    });
    if (current !== generation) return;
    if (!created?.id) throw new Error("The runtime returned no identifier.");
    dialog.value = undefined;
    await load();
  } catch (failure) {
    if (current === generation) formError.value = `Could not create ${form.kind === "session" ? "the session" : "the twin"}. ${(failure as Error).message}`;
  } finally {
    if (current === generation) saving.value = false;
  }
}
</script>

<template>
  <section class="twin-browser" aria-label="Digital twin sessions">
    <header :class="{ 'section-heading': panel }" class="twin-preamble">
      <template v-if="panel">
        <div class="eyebrow">Service extension</div>
        <h2>{{ panel.title }}</h2>
      </template>
      <div class="preamble-row">
        <p v-if="panel?.description">{{ panel.description }}</p>
        <div class="toolbar">
          <q-btn v-if="workspace?.canCreateSession" flat dense no-caps class="create-action" icon="publish"
            label="Deploy project" :aria-expanded="deploymentOpen" @click="deploymentOpen = !deploymentOpen" />
          <q-btn v-if="workspace?.canCreateSession" flat dense no-caps class="create-action"
            icon="create_new_folder" label="New session" @click="openForm()" />
          <q-btn flat round dense size="sm" class="refresh-action" icon="refresh"
            aria-label="Refresh digital twins" :loading="loading" @click="load()">
            <q-tooltip>Refresh digital twins</q-tooltip>
          </q-btn>
        </div>
      </div>
    </header>
    <RuntimeDeploymentForm v-if="deploymentOpen && workspace?.canCreateSession" :api="context.api" :project="deploymentProject"
      :template-id="templateId"
      @close="deploymentOpen = false; load()" />
    <p v-if="error" class="load-error" role="alert">{{ error }}</p>
    <p v-else-if="loading && !workspace" class="muted" role="status">Loading sessions…</p>
    <p v-else-if="workspace && !workspace.sessions.length" class="muted">No sessions available.</p>

    <div v-if="workspace?.sessions.length" class="session-list" role="region" aria-label="Sessions" tabindex="0">
    <section v-for="session in workspace.sessions" :key="session.id" class="session">
      <div class="session-heading">
        <h3 :title="session.name">{{ session.name }}</h3>
        <div class="session-actions">
          <q-btn v-if="session.canCreateTwin" flat dense no-caps class="create-action" icon="add"
            label="Create new" :aria-label="`Create new twin in ${session.name}`" @click="openForm(session)" />
          <q-btn v-if="session.canDelete" flat round dense class="remove-action"
            icon="delete_outline" :aria-label="`Delete session ${session.name}`"
            @click="confirmRemoval('session', session, session.twins.map(twin => twin.id))">
            <q-tooltip>Delete session</q-tooltip>
          </q-btn>
        </div>
      </div>
      <p v-if="!session.twins.length" class="muted empty">No digital twins yet.</p>
      <ul v-else class="twin-list">
        <li v-for="twin in session.twins" :key="twin.id">
          <a class="twin-badge" :href="twinHref(twin.id)"
            target="_blank" rel="noopener">
            <span class="twin-name" :title="twin.name || twin.id">{{ twin.name || twin.id }}</span>
            <span :title="persistencePolicy(twin.persistence)?.label ?? twin.persistence">
              <q-icon :name="persistencePolicy(twin.persistence)?.icon ?? 'storage'" aria-hidden="true" />
              <span class="sr-only">{{ persistencePolicy(twin.persistence)?.label ?? twin.persistence }}</span>
            </span>
            <span class="metric" title="Users with committed contributions">
              <q-icon name="group" aria-hidden="true" />{{ twin.contributors ?? "—" }}
              <span class="sr-only">{{ twin.contributors == null ? "contributors unavailable" : "contributors" }}</span>
            </span>
            <span class="metric" title="Signed-in viewers and users with runtime activity in the last 5 minutes">
              <q-icon name="sensors" aria-hidden="true" />{{ twin.active ?? "—" }}
              <span class="sr-only">{{ twin.active == null ? "activity unavailable" : "active users" }}</span>
            </span>
            <span class="metric idle-time" title="Time since the twin was last updated">
              <q-icon name="schedule" aria-hidden="true" />
              <span class="sr-only">Idle time{{ twin.idleTimeMs == null ? " unavailable" : "" }}</span>
              <span :aria-hidden="twin.idleTimeMs == null">{{
                formatIdleTime(twin.idleTimeMs == null ? null : twin.idleTimeMs + elapsedSinceLoad)
              }}</span>
            </span>
            <q-icon name="open_in_new" class="external" aria-hidden="true" />
            <span class="sr-only">opens in a new tab</span>
          </a>
          <q-btn flat round dense class="copy-action" icon="link" :aria-label="`Copy link to ${twin.name || twin.id}`"
            @click="copyTwinLink(twin.id)">
            <q-tooltip>Copy twin link</q-tooltip>
          </q-btn>
          <q-btn v-if="twin.canDelete" flat round dense class="remove-action"
            icon="delete_outline" :aria-label="`Delete digital twin ${twin.name || twin.id}`"
            @click="confirmRemoval('twin', twin)">
            <q-tooltip>Delete digital twin</q-tooltip>
          </q-btn>
        </li>
      </ul>
    </section>
    </div>

    <q-dialog :model-value="!!dialog" :persistent="saving" @update:model-value="dialog = undefined">
      <q-card v-if="dialog" class="create-dialog">
        <q-form @submit="save">
          <q-card-section>
            <h2>{{ dialog.kind === "session" ? "New session" : "Create digital twin" }}</h2>
            <p v-if="dialog.kind === 'twin'" class="muted">{{ dialog.session.name }}</p>
            <q-input v-model="name" outlined dense autofocus maxlength="120" label="Name"
              :rules="[(value: string) => !!value?.trim() || 'Enter a name']" />
            <div v-if="dialog.kind === 'twin'" class="form-fields">
              <q-input v-model="description" outlined dense type="textarea" rows="2" label="Description" />
              <q-select v-model="persistence" :options="persistenceOptions" emit-value map-options
                outlined dense label="Persistence" />
              <q-input v-model="access" outlined dense label="Access permissions"
                placeholder="Owner only" hint="Comma-separated usernames or uppercase groups. Use * for public access and ! to exclude." />
              <q-expansion-item dense label="Grid settings">
                <div class="form-fields advanced">
                  <q-input v-model="gridUrn" outlined dense label="Named grid URN" />
                  <q-input v-model="gridJson" outlined dense type="textarea" rows="2"
                    label="Inline grid (JSON)" hint="Use either a named grid or an inline definition." />
                </div>
              </q-expansion-item>
            </div>
            <p v-if="formError" class="load-error" role="alert">{{ formError }}</p>
          </q-card-section>
          <q-card-actions align="right">
            <q-btn flat no-caps label="Cancel" :disable="saving" @click="dialog = undefined" />
            <q-btn unelevated no-caps color="primary" type="submit" :loading="saving"
              :label="dialog.kind === 'session' ? 'Create session' : 'Create twin'" />
          </q-card-actions>
        </q-form>
      </q-card>
    </q-dialog>
    <q-dialog :model-value="!!removal" :persistent="deleting" @update:model-value="removal = undefined">
      <q-card v-if="removal" class="create-dialog">
        <q-card-section>
          <h2>{{ removal.kind === "session" ? "Delete session?" : "Delete digital twin?" }}</h2>
          <p>
            <strong>{{ removal.name }}</strong>
            {{ removal.kind === "session" ? " will be permanently removed." : " and its data will be permanently deleted." }}
          </p>
          <p v-if="removal.twinIds?.length === 1">
            The digital twin in this session and its data will be permanently deleted.
          </p>
          <p v-else-if="removal.twinIds?.length">
            All {{ removal.twinIds.length }} digital twins in this session and their data will be permanently deleted.
          </p>
          <p v-if="removalError" class="load-error" role="alert">{{ removalError }}</p>
        </q-card-section>
        <q-card-actions align="right">
          <q-btn flat no-caps autofocus label="Cancel" :disable="deleting" @click="removal = undefined" />
          <q-btn unelevated no-caps color="negative" label="Delete" :loading="deleting" @click="removeConfirmed" />
        </q-card-actions>
      </q-card>
    </q-dialog>
  </section>
</template>

<style scoped>
.twin-browser { container-type: inline-size; }
.twin-preamble { display: block; min-height: 0; }
.preamble-row { display: flex; align-items: center; gap: 8px; margin-top: 4px; }
.preamble-row p { margin: 0; min-width: 0; }
.toolbar { display: flex; flex: none; align-items: center; gap: 4px; margin-left: auto; }
.refresh-action { color: var(--klab-muted); }
.refresh-action :deep(.q-icon) { font-size: 15px; }
.create-action {
  color: var(--klab-muted); font-size: 12px; font-weight: 500; padding-inline: 6px;
}
.create-action :deep(.q-icon) { font-size: 15px; margin-right: 4px; }
.create-action:hover, .create-action:focus-visible { color: var(--klab-ink); }
.session-list { max-height: min(52vh, 420px); overflow: auto; margin-inline: -4px; padding: 0 4px 4px; }
.session-list:focus-visible { outline: 2px solid var(--q-primary); outline-offset: 2px; }
.session { border-top: 1px solid var(--klab-border); padding: 6px 0 8px; }
.session:first-child { border-top: 0; padding-top: 0; }
.session-heading { display: flex; justify-content: space-between; align-items: center; gap: 8px; min-height: 32px; }
.session-heading h3 { font-size: 14px; font-weight: 650; line-height: 1.35; margin: 0; overflow-wrap: anywhere; }
.session-heading :deep(.q-btn) { flex-shrink: 0; }
.session-actions { display: flex; align-items: center; gap: 2px; }
.muted { color: var(--klab-muted); }
.empty { margin: 2px 0 0; font-size: 13px; }
.twin-list {
  list-style: none; padding: 0; margin: 3px 0 0;
  display: grid; grid-template-columns: minmax(0, 1fr); gap: 4px;
}
.twin-list > li { display: flex; align-items: center; gap: 3px; min-width: 0; }
.twin-badge {
  position: relative; display: flex; align-items: center; gap: 10px; flex: 1; min-width: 0;
  min-height: 34px; padding: 3px 8px;
  border: 1px solid var(--klab-border); border-radius: 6px; color: var(--klab-ink);
  font-size: 13px; text-decoration: none;
}
.twin-badge:hover { border-color: var(--q-primary); }
.twin-badge:focus-visible { outline: 2px solid var(--q-primary); outline-offset: 2px; }
.twin-name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.metric { display: inline-flex; align-items: center; gap: 4px; font-variant-numeric: tabular-nums; }
.metric .q-icon, .external { color: var(--klab-muted); }
.idle-time { white-space: nowrap; }
.copy-action, .remove-action { flex-shrink: 0; color: var(--klab-muted); font-size: 12px; }
.copy-action:hover, .copy-action:focus-visible { color: var(--q-primary); }
.remove-action:hover, .remove-action:focus-visible { color: var(--q-negative); }
.create-dialog { width: min(460px, 100%); background: var(--klab-surface); color: var(--klab-ink); }
.create-dialog h2 { font-size: 20px; line-height: 1.2; margin: 0 0 12px; }
.form-fields { display: grid; gap: 12px; }
.advanced { padding: 6px 0; }
.load-error { margin: 8px 0; }
.sr-only { position: absolute; width: 1px; height: 1px; padding: 0; overflow: hidden; clip-path: inset(50%); white-space: nowrap; }
@container (max-width: 400px) {
  .twin-badge { min-height: 44px; gap: 7px; }
  .toolbar :deep(.q-btn), .session-heading :deep(.q-btn) { min-height: 44px; }
  .refresh-action { min-width: 44px; }
  .copy-action, .remove-action { min-width: 44px; min-height: 44px; }
}
</style>
