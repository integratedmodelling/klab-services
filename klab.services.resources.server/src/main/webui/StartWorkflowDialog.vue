<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { QBtn, QCard, QCardActions, QCardSection, QDialog, QInput } from "quasar";
import type { DashboardContext } from "@klab-dashboard/types";
import { reviewError } from "@klab-dashboard/services/review-errors";
import { label, type Flow, type StartOption } from "./workflow-model";

const props = defineProps<{ context: DashboardContext; endpoint: string; asset: string }>();
const emit = defineEmits<{ close: []; created: [Flow] }>();
const options = ref<StartOption[]>([]);
const workflow = ref(""), stage = ref(""), title = ref(""), description = ref("");
const loading = ref(false), writing = ref(false), uncertain = ref(false), error = ref("");
const selected = computed(() => options.value.find(item => item.urn === workflow.value));

function choose() {
  stage.value = selected.value?.stages[0]?.id ?? "";
}
async function load() {
  loading.value = true;
  error.value = "";
  try {
    options.value = await props.context.api.get<StartOption[]>(props.endpoint);
    if (options.value.length === 1) workflow.value = options.value[0]!.urn;
    choose();
  } catch (cause) { error.value = reviewError(cause); }
  finally { loading.value = false; }
}
async function start() {
  if (!workflow.value || !stage.value || !title.value.trim() || writing.value || uncertain.value) return;
  writing.value = true;
  error.value = "";
  try {
    const flow = await props.context.api.request<Flow>(props.endpoint, {
      method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ workflow: workflow.value, stage: stage.value, title: title.value.trim(), description: description.value.trim() }),
    });
    if (!flow?.id) throw new Error("The service returned no workflow identifier.");
    emit("created", flow);
  } catch (cause) {
    const status = cause instanceof Error ? cause.message : "";
    uncertain.value = !/^4\d\d\b/.test(status) || status.startsWith("408");
    error.value = reviewError(cause);
  } finally { writing.value = false; }
}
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
          <p v-if="uncertain" role="status">Creation could not be confirmed. Check Workflows for the saved stage before starting another.</p>
          <p v-if="loading" role="status">Checking workflow availability…</p>
          <p v-else-if="!options.length && !error">No workflows are available for this asset.</p>
          <label v-if="options.length">Workflow
            <select v-model="workflow" :disabled="writing || uncertain" @change="choose">
              <option value="" disabled>Choose a workflow</option>
              <option v-for="option in options" :key="option.urn" :value="option.urn">{{ option.name || option.urn }}</option>
            </select>
          </label>
          <p v-if="selected?.description">{{ selected.description }}</p>
          <template v-if="selected">
            <label v-if="selected.stages.length > 1">Initial stage
              <select v-model="stage" :disabled="writing || uncertain">
                <option v-for="item in selected.stages" :key="item.id" :value="item.id">{{ item.description || label(item.id) }}</option>
              </select>
            </label>
            <q-input v-model="title" outlined label="Stage title" maxlength="512" :disable="writing || uncertain" required />
            <q-input v-model="description" outlined type="textarea" label="Stage description" maxlength="65536" :disable="writing || uncertain" />
          </template>
        </q-card-section>
        <q-card-actions align="right">
          <q-btn flat no-caps label="Cancel" :disable="writing" @click="emit('close')" />
          <q-btn v-if="error && !options.length" flat no-caps label="Refresh workflows" :loading="loading" @click="load" />
          <q-btn v-if="uncertain" flat no-caps label="Open Workflows" href="ui/workflows" />
          <q-btn v-else-if="options.length" unelevated no-caps color="primary" label="Start workflow" type="submit"
            :disable="!selected || !stage || !title.trim()" :loading="writing" />
        </q-card-actions>
      </form>
    </q-card>
  </q-dialog>
</template>

<style scoped>
.start-workflow-dialog { width: min(100%, 34rem); }
.workflow-fields { display: grid; gap: 12px; }
.workflow-fields h2 { margin: 0 0 5px; font-size: 1.3rem; line-height: 1.35; font-weight: 650; }
.workflow-fields p { margin: 0; overflow-wrap: anywhere; }
.workflow-fields label { display: grid; gap: 6px; font-weight: 600; }
.workflow-fields select { min-width: 0; min-height: 44px; padding: 8px; border: 1px solid var(--klab-field-border); border-radius: var(--klab-radius); color: var(--klab-ink); background: var(--klab-surface); font: inherit; }
.asset { font: .85rem var(--klab-mono); color: var(--klab-muted); }
.workflow-error { color: var(--klab-danger); }
</style>
