<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from "vue";
import type { ServiceApi } from "@klab-dashboard/services/api";
import type { DigitalTwinDefinition } from "@klab-dashboard/workspaces/model";
import ProjectTwinSettings from "./ProjectTwinSettings.vue";

type Preview = { revision: string; namespace: string; files: Record<string, string>; errors: string[]; warnings: string[] };
type Created = { workspace: string; project: string; namespace: string };
const props = defineProps<{ api: ServiceApi; workspace: string }>();
const emit = defineEmits<{ close: []; created: [Created] }>();
const project = ref("");
const workspace = ref(props.workspace || "digital-twins");
const definition = ref<DigitalTwinDefinition | null>({ persistence: "EXPLICIT_ACTION" });
const observer = ref("");
const bounds = ref("");
const startYear = ref("");
const endYear = ref("");
const step = ref("");
const anchor = ref("0,0");
const gridSpan = ref("");
const observations = ref("");
const busy = ref(false);
const error = ref("");
const preview = ref<Preview>();
const previewInput = ref("");
const selectedFile = ref("");
const request = computed(() => ({
  workspace: workspace.value.trim(), project: project.value.trim(), definition: definition.value,
  grid: gridSpan.value.trim() ? {
    longitude: Number(anchor.value.split(",")[0]), latitude: Number(anchor.value.split(",")[1]), spanMetres: Number(gridSpan.value),
  } : null,
  observer: observer.value.trim() ? {
    semantics: observer.value.trim(), bounds: bounds.value.split(",").filter(value => value.trim()).map(Number),
    startYear: startYear.value ? Number(startYear.value) : null, endYear: endYear.value ? Number(endYear.value) : null,
    step: step.value.trim() || null,
  } : null,
  observations: observations.value.split("\n").map(value => value.trim()).filter(Boolean),
}));
const currentPreview = computed(() => preview.value && previewInput.value === JSON.stringify(request.value) ? preview.value : undefined);
const controller = new AbortController();
const endpoint = "api/v1/twin-project-builder";

async function prepare() {
  busy.value = true;
  error.value = "";
  preview.value = undefined;
  try {
    previewInput.value = JSON.stringify(request.value);
    preview.value = await props.api.request<Preview>(endpoint + "/preview", {
      method: "POST", body: previewInput.value, signal: controller.signal,
    });
    selectedFile.value = Object.keys(preview.value.files)[0] ?? "";
  } catch (failure) {
    if (!controller.signal.aborted) error.value = (failure as Error).message;
  } finally { busy.value = false; }
}

async function create() {
  if (!currentPreview.value || currentPreview.value.errors.length) return;
  busy.value = true;
  error.value = "";
  try {
    const result = await props.api.request<Created>(endpoint + "/create", {
      method: "POST", body: JSON.stringify({ project: request.value, revision: currentPreview.value.revision }),
      signal: controller.signal,
    });
    emit("created", result);
  } catch (failure) {
    if (!controller.signal.aborted) error.value = (failure as Error).message;
  } finally { busy.value = false; }
}
onBeforeUnmount(() => controller.abort());
</script>

<template>
  <section class="builder" aria-label="Build twin project">
    <h3>Build twin project</h3>
    <div class="builder-row">
      <q-input outlined dense v-model="workspace" label="Workspace" :disable="busy"/>
      <q-input outlined dense v-model="project" label="Project name" placeholder="example.water.basin" :disable="busy"/>
    </div>
    <ProjectTwinSettings v-model="definition" authoring :editable="!busy" :behaviors="[]" :checking="false" preview-error=""/>
    <div class="builder-row">
      <q-input outlined dense v-model="gridSpan" label="Grid span in metres (optional)" type="number" min="0" :disable="busy"/>
      <q-input v-if="gridSpan" outlined dense v-model="anchor" label="Grid anchor longitude, latitude" :disable="busy"/>
      <q-input outlined dense v-model="observer" label="Observer observable (optional)" :disable="busy"/>
      <template v-if="observer">
        <q-input outlined dense v-model="bounds" label="West, south, east, north (WGS84)" :disable="busy"/>
        <q-input outlined dense v-model="startYear" label="First year (optional)" type="number" :disable="busy"/>
        <q-input outlined dense v-model="endYear" label="Exclusive end year" type="number" :disable="busy"/>
        <q-input outlined dense v-model="step" label="Time step (optional)" placeholder="1 day" :disable="busy"/>
      </template>
    </div>
    <q-input outlined dense v-model="observations" type="textarea" rows="2" label="Initial observables, one per line (optional)" :disable="busy"/>
    <p v-if="error" role="alert">{{ error }}</p>
    <div v-if="currentPreview" class="builder-preview">
      <ul v-if="currentPreview.errors.length || currentPreview.warnings.length" aria-label="Validation results">
        <li v-for="message in [...currentPreview.errors, ...currentPreview.warnings]" :key="message">{{ message }}</li>
      </ul>
      <q-select outlined dense v-model="selectedFile" :options="Object.keys(currentPreview.files)" label="Generated file"/>
      <pre v-if="selectedFile">{{ currentPreview.files[selectedFile] }}</pre>
    </div>
    <div class="builder-actions">
      <q-btn flat no-caps label="Close" :disable="busy" @click="emit('close')"/>
      <q-btn v-if="currentPreview && !currentPreview.errors.length" color="primary" unelevated no-caps label="Create project"
        :loading="busy" @click="create"/>
      <q-btn v-else color="primary" unelevated no-caps label="Preview project" :disable="!project.trim() || !workspace.trim()"
        :loading="busy" @click="prepare"/>
    </div>
  </section>
</template>

<style scoped>
.builder { display: grid; gap: .75rem; padding: 1rem; border-block-end: 1px solid var(--klab-line); }
.builder h3 { font-size: 1.15rem; line-height: 1.3; margin: 0; }
.builder-row, .builder-preview { display: grid; gap: .75rem; }
.builder-row { grid-template-columns: repeat(auto-fit, minmax(min(100%, 14rem), 1fr)); }
.builder-actions { display: flex; justify-content: flex-end; gap: .5rem; }
.builder p, .builder ul { margin-block: 0; }
.builder [role="alert"] { color: var(--q-negative); }
.builder pre { white-space: pre-wrap; overflow-wrap: anywhere; max-height: 12rem; overflow: auto; margin: 0; }
</style>
