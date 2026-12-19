<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { QBtn, QCard, QCardActions, QCardSection, QDialog, QInput } from "quasar";
import type { DashboardContext } from "@klab-dashboard/types";
import SubmittedTextField from "./SubmittedTextField.vue";
import { submittedTextHistory, workflowTextField } from "./submitted-text-history";
import { reviewError } from "@klab-dashboard/services/review-errors";
import FlowChartViewer from "@klab-dashboard/components/FlowChartViewer.vue";
import type { FlowChart } from "@klab-dashboard/flowchart/model";
import { label, type Flow, type StartOption } from "./workflow-model";

const props = defineProps<{ context: DashboardContext; endpoint: string; asset: string; workflowActive?: boolean }>();
const emit = defineEmits<{ close: []; created: [Flow] }>();
const options = ref<StartOption[]>([]);
const workflow = ref(""), stage = ref(""), title = ref(""), description = ref("");
const loading = ref(false), writing = ref(false), uncertain = ref(false), error = ref("");
const active = ref(false);
const selected = computed(() => options.value.find(item => item.urn === workflow.value));
const selectedStage = computed(() => selected.value?.stages.find(item => item.id === stage.value));
watch(selectedStage, (next, previous) => {
  if (!previous || title.value === label(previous.id)) title.value = next ? label(next.id) : "";
  if (!previous || description.value === (previous.description ?? "")) description.value = next?.description ?? "";
});
const diagram = computed(() => selected.value
  ? `api/v1/workflows/${encodeURIComponent(selected.value.urn)}/flowchart` : "");
const workbenchUrl = computed(() => "ui/workflows?" + new URLSearchParams({ asset: props.asset }));

function loadDiagram(url: string, signal: AbortSignal) {
  return props.context.api.get<FlowChart>(url, true, { signal });
}

function handleError(cause: unknown) {
  active.value = cause instanceof Error && /^409\b/.test(cause.message);
  error.value = active.value ? "This asset already has an active workflow." : reviewError(cause);
}

function choose() {
  stage.value = selected.value?.stages[0]?.id ?? "";
}
async function load() {
  loading.value = true;
  error.value = "";
  try {
    options.value = await props.context.api.get<StartOption[]>(props.endpoint);
    workflow.value = (options.value.find(option => option.recommended)
      ?? (options.value.length === 1 ? options.value[0] : undefined))?.urn ?? "";
    choose();
  } catch (cause) { handleError(cause); }
  finally { loading.value = false; }
}
async function start() {
  if (!workflow.value || !stage.value || !title.value.trim() || writing.value || uncertain.value || active.value || props.workflowActive) return;
  const history = submittedTextHistory(props.context.auth);
  const details = { workflow: workflow.value, stage: stage.value, title: title.value.trim(), description: description.value.trim() };
  writing.value = true;
  error.value = "";
  try {
    const flow = await props.context.api.request<Flow>(props.endpoint, {
      method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify(details),
    });
    if (!flow?.id) throw new Error("The service returned no workflow identifier.");
    await history.remember({
      [workflowTextField(details.workflow, "title")]: details.title,
      [workflowTextField(details.workflow, "description")]: details.description,
    });
    emit("created", flow);
  } catch (cause) {
    const status = cause instanceof Error ? cause.message : "";
    uncertain.value = !/^4\d\d\b/.test(status) || status.startsWith("408");
    handleError(cause);
  } finally { writing.value = false; }
}
watch(() => props.workflowActive, reviewing => {
  if (reviewing === false && active.value) {
    active.value = false;
    error.value = "";
    if (!options.value.length) void load();
  }
});
onMounted(load);
</script>

<template>
  <q-dialog :model-value="true" :persistent="writing" aria-labelledby="start-workflow-title"
    @update:model-value="value => { if (!value) emit('close'); }">
    <q-card class="start-workflow-dialog">
      <form @submit.prevent="start">
        <q-card-section class="workflow-fields">
          <div>
            <h2 id="start-workflow-title">Start workflow</h2>
            <p class="asset">{{ asset }}</p>
          </div>
          <p v-if="error" class="workflow-error" role="alert">{{ error }}</p>
          <p v-else-if="workflowActive && !writing" role="status">This asset already has an active workflow.</p>
          <p v-if="uncertain" role="status">Creation could not be confirmed. Check Workflows for the saved stage before starting another.</p>
          <p v-if="loading" role="status">Checking workflow availability…</p>
          <p v-else-if="!options.length && !error">No workflows are available for this asset.</p>
          <label v-if="options.length && !active">Workflow
            <select v-model="workflow" :disabled="writing || uncertain" @change="choose">
              <option value="" disabled>Choose a workflow</option>
              <option v-for="option in options" :key="option.urn" :value="option.urn">{{ option.name || option.urn }}</option>
            </select>
          </label>
          <template v-if="selected && !active">
            <p v-if="selected.description">{{ selected.description }}</p>
            <FlowChartViewer :url="diagram" :load="loadDiagram" :layout="false" class="workflow-preview" />
            <label v-if="selected.stages.length > 1">Initial stage
              <select v-model="stage" :disabled="writing || uncertain">
                <option v-for="item in selected.stages" :key="item.id" :value="item.id">{{ item.description || label(item.id) }}</option>
              </select>
            </label>
            <SubmittedTextField :auth="context.auth" :field="workflowTextField(workflow, 'title')" @use="title = $event">
              <q-input v-model="title" outlined label="Stage title" maxlength="512" :disable="writing || uncertain" required />
            </SubmittedTextField>
            <SubmittedTextField :auth="context.auth" :field="workflowTextField(workflow, 'description')" @use="description = $event">
              <q-input v-model="description" outlined type="textarea" label="Stage description" maxlength="65536" :disable="writing || uncertain" />
            </SubmittedTextField>
          </template>
        </q-card-section>
        <q-card-actions align="right" class="workflow-dialog-actions">
          <q-btn flat no-caps label="Cancel" :disable="writing" @click="emit('close')" />
          <q-btn v-if="error && !options.length && !active" flat no-caps label="Refresh workflows" :loading="loading" @click="load" />
          <q-btn v-if="uncertain || active" flat no-caps label="Open Workflows" :href="workbenchUrl" />
          <q-btn v-else-if="options.length" unelevated no-caps color="primary" label="Start workflow" type="submit"
            :disable="workflowActive || !selected || !stage || !title.trim()" :loading="writing" />
        </q-card-actions>
      </form>
    </q-card>
  </q-dialog>
</template>

<style scoped>
.start-workflow-dialog { width: min(100%, 42rem); max-width: 100%; }
.workflow-preview { min-width: 0; --klab-flowchart-height: clamp(14rem, 32vh, 19rem); }
.workflow-dialog-actions {
  position: sticky;
  bottom: 0;
  z-index: 1;
  background: var(--klab-surface);
  border-top: 1px solid var(--klab-border);
}
.workflow-fields { display: grid; gap: 12px; }
.workflow-fields h2 { margin: 0 0 5px; font-size: 1.3rem; line-height: 1.35; font-weight: 650; }
.workflow-fields p { margin: 0; overflow-wrap: anywhere; }
.workflow-fields label { display: grid; gap: 6px; font-weight: 600; }
.workflow-fields select { min-width: 0; min-height: 44px; padding: 8px; border: 1px solid var(--klab-field-border); border-radius: var(--klab-radius); color: var(--klab-ink); background: var(--klab-surface); font: inherit; }
.asset { font: .85rem var(--klab-mono); color: var(--klab-muted); }
.workflow-error { color: var(--klab-danger); }
</style>
