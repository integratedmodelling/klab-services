<script setup lang="ts">
import { onBeforeUnmount, ref } from "vue";
import type { ServiceApi } from "@klab-dashboard/services/api";

type Preview = {
  id: string;
  project: string;
  revision: string;
  name: string;
  needsExtent: boolean;
  template: boolean;
  hierarchical?: boolean;
  dependencies?: { project: string; revision: string }[];
  initialization: { steps: { urn: string; kind: string }[]; diagnostics: { message: string; offset: number }[] };
};
type Status = { id: string; state: "INITIALIZING" | "READY" | "FAILED"; url: string | null; error: string | null };

const props = defineProps<{ api: ServiceApi; project?: string; templateId?: string }>();
const emit = defineEmits<{ close: [] }>();
const endpoint = "api/v1/twin-deployments";
const kind = ref<"PROJECT" | "GIT">("PROJECT");
const source = ref(props.project ?? "");
const credential = ref("");
const overrideDependencies = ref(false);
const dependencies = ref("");
const extent = ref("");
const preview = ref<Preview>();
const job = ref<Status>();
const busy = ref(false);
const error = ref("");
const picker = new URL("deployment-extent", document.baseURI).href;
const controller = new AbortController();
let key: string | undefined;

function reset() {
  preview.value = undefined;
  job.value = undefined;
  key = undefined;
  error.value = "";
}

async function prepare() {
  reset();
  busy.value = true;
  try {
    preview.value = await props.api.request<Preview>(endpoint + "/prepare", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        folder: source.value.trim(), kind: kind.value, credentialId: credential.value.trim() || null,
        dependencies: overrideDependencies.value
          ? dependencies.value.split(/[\s,]+/).filter(Boolean) : undefined,
      }),
      signal: controller.signal,
    });
  } catch (failure) {
    if (!controller.signal.aborted) error.value = (failure as Error).message;
  } finally { busy.value = false; }
}

async function deploy() {
  if (!preview.value) return;
  const bounds = preview.value.needsExtent && (!preview.value.template || preview.value.hierarchical)
    ? extent.value.split(",").map(value => Number(value.trim())) : null;
  if (bounds && (!extent.value.trim() || bounds.length !== 4 || !bounds.every(Number.isFinite))) {
    error.value = "Enter west, south, east and north in WGS84.";
    return;
  }
  error.value = "";
  busy.value = true;
  try {
    key ??= crypto.randomUUID();
    job.value = await props.api.request<Status>(endpoint + "/confirm", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ plan: preview.value.id, key, bounds, templateId: props.templateId }),
      signal: controller.signal,
    });
    while (job.value.state === "INITIALIZING" && !controller.signal.aborted) {
      await new Promise(resolve => setTimeout(resolve, 750));
      if (controller.signal.aborted) break;
      job.value = await props.api.request<Status>(endpoint + "/" + encodeURIComponent(job.value.id), {
        signal: controller.signal,
      });
    }
    if (job.value.state === "FAILED") error.value = job.value.error ?? "Deployment failed.";
  } catch (failure) {
    if (!controller.signal.aborted) error.value = (failure as Error).message;
  } finally { busy.value = false; }
}

onBeforeUnmount(() => controller.abort());
</script>

<template>
  <section class="project-deployment" aria-label="Deploy project">
    <div class="source-fields">
      <q-select v-model="kind" :options="[{ label: 'Project URN', value: 'PROJECT' }, { label: 'Git URL', value: 'GIT' }]"
        emit-value map-options dense outlined label="Source type" :disable="busy" @update:model-value="reset" />
      <q-input v-model="source" dense outlined :label="kind === 'GIT' ? 'Git URL' : 'Project URN'"
        :disable="busy" @update:model-value="reset" />
      <q-input v-if="kind === 'GIT'" v-model="credential" dense outlined label="Saved credential ID (optional)"
        :disable="busy" @update:model-value="reset" />
    </div>
    <q-checkbox v-model="overrideDependencies" label="Override project dependencies"
      :disable="busy" @update:model-value="reset" />
    <q-input v-if="overrideDependencies" v-model="dependencies" dense outlined
      label="Dependency project URNs" hint="Use spaces or commas. Leave blank for no dependencies."
      :disable="busy" @update:model-value="reset" />
    <p v-if="error" role="alert">{{ error }}</p>
    <div v-if="preview" class="deployment-review">
      <strong>{{ preview.name }}</strong>
      <small>Admitted revision {{ preview.revision.slice(0, 12) }}</small>
      <template v-if="preview.dependencies?.length">
        <strong>Dependency projects</strong>
        <ol>
          <li v-for="dependency in preview.dependencies" :key="dependency.project">{{ dependency.project }}</li>
        </ol>
      </template>
      <ul v-if="preview.initialization.diagnostics.length">
        <li v-for="issue in preview.initialization.diagnostics" :key="issue.offset">{{ issue.message }}</li>
      </ul>
      <ol v-else-if="preview.initialization.steps.length">
        <li v-for="step in preview.initialization.steps" :key="step.urn">{{ step.urn }}</li>
      </ol>
      <p v-if="preview.hierarchical">Publishing gives every sandbox read access to this parent’s current and
        future observations, values and events. Updating the template creates a new parent for future launches.</p>
      <template v-if="preview.needsExtent && (!preview.template || preview.hierarchical) && !preview.initialization.diagnostics.length">
        <a :href="picker" target="_blank" rel="noopener">Choose extent on the map</a>
        <q-input v-model="extent" dense outlined label="West, south, east, north (WGS84)" :disable="busy" />
      </template>
    </div>
    <p v-if="job?.state === 'INITIALIZING'" role="status">Initializing the twin…</p>
    <div class="deployment-actions">
      <q-btn flat no-caps label="Close" :disable="busy" @click="emit('close')" />
      <q-btn v-if="job?.state === 'READY' && job.url" :href="job.url" color="primary" unelevated no-caps
        :label="preview?.template ? 'Open template' : 'Open twin'" />
      <q-btn v-else-if="preview && !preview.initialization.diagnostics.length && job?.state !== 'FAILED'"
        color="primary" unelevated no-caps
        :label="preview.hierarchical ? 'Publish hierarchical template'
          : preview.template ? (templateId ? 'Update template' : 'Reserve template link') : 'Deploy twin'"
        :loading="busy" @click="deploy" />
      <q-btn v-else color="primary" unelevated no-caps label="Preview deployment" :loading="busy"
        :disable="!source.trim()" @click="prepare" />
      <q-btn v-if="preview?.template && job?.state === 'READY' && job.url" flat no-caps
        label="Manage template" :href="job.url + '?manage=1'" />
    </div>
  </section>
</template>

<style scoped>
.project-deployment { padding: 1rem; border: 1px solid var(--klab-line); display: grid; gap: .75rem; }
.source-fields { display: grid; gap: .75rem; grid-template-columns: minmax(9rem, 1fr) minmax(14rem, 3fr); }
.deployment-review { display: grid; gap: .4rem; overflow-wrap: anywhere; }
.deployment-review ol, .deployment-review ul { margin-block: .2rem; }
.deployment-actions { display: flex; justify-content: flex-end; gap: .6rem; }
.project-deployment p { margin: 0; }
.project-deployment [role="alert"] { color: var(--q-negative); }
@media (max-width: 38rem) { .source-fields { grid-template-columns: 1fr; } }
</style>
