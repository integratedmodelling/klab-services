<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref } from "vue";
import { QBtn, QCard, QCardActions, QCardSection, QDialog, QIcon } from "quasar";
import type { DashboardContext } from "@klab-dashboard/types";
import { browserPageLocation } from "@klab-dashboard/services/page-location";
import { reviewError } from "@klab-dashboard/services/review-errors";
import "@klab-dashboard/styles/theme.css";
import ResourcesReview from "./ResourcesReview.vue";
import WorkflowStageEditor from "../WorkflowStageEditor.vue";
import { workflowAssetName, defaultStage, label, type CatalogEntry, type Flow, type Workbench } from "../workflow-model";

const props = defineProps<{ context: DashboardContext }>();
const location = props.context.pageLocation ?? browserPageLocation;
const catalog = ref<CatalogEntry[]>([]);
const flowId = ref(""), stageId = ref("");
const view = ref<Workbench>();
const editor = ref<{ isDirty: () => boolean; isBusy: () => boolean; discard: () => void }>();
const editorKey = ref(0);
const loading = ref(false), writing = ref(false), deleteDialog = ref(false), uncertainDelete = ref(false);
const error = ref("");
const pending = ref<() => void>();
const heading = ref<HTMLElement>();
const assetFilter = ref(location.read().searchParams.get("asset") || "");
const typeFilter = ref(location.read().searchParams.get("assetType") || "");
let disposed = false;
let request = 0;
const matching = computed(() => catalog.value.filter(row => !assetFilter.value
  || row.assetUrn === assetFilter.value && (!typeFilter.value || row.assetType === typeFilter.value)));
const groups = computed(() => [
  { title: "Editing", rows: matching.value.filter(row => row.editing) },
  { title: "Reviewing", rows: matching.value.filter(row => !row.editing) },
]);

function clearFilter() {
  assetFilter.value = typeFilter.value = "";
  const url = location.read();
  url.searchParams.delete("asset");
  url.searchParams.delete("assetType");
  location.replace(url);
}

const stages = computed(() => {
  const active = view.value;
  if (!active) return [];
  const transitions = Object.values(active.workflow.transitions);
  const order = transitions.filter(item => item.sourceStates.includes("INIT")).map(item => item.targetState);
  const seen = new Set(order);
  for (const id of order) {
    for (const item of transitions) {
      if (item.sourceStates.includes(id) && !seen.has(item.targetState)) {
        order.push(item.targetState);
        seen.add(item.targetState);
      }
    }
  }
  const instances = Object.values(active.flow.states);
  return [...new Set([...order, ...Object.keys(active.workflow.states), ...instances.map(stage => stage.schemaId)])]
    .map(schemaId => ({
      schemaId,
      instances: instances.filter(stage => stage.schemaId === schemaId),
    }));
});
const stage = computed(() => view.value?.flow.states[stageId.value]);
const selectedEntry = computed(() => catalog.value.find(row => row.id === flowId.value));

function updateTime(entry: CatalogEntry) {
  return typeof entry.updatedAt === "number" ? entry.updatedAt * 1000 : Date.parse(entry.updatedAt || "") || 0;
}

function installCatalog(entries: CatalogEntry[]) {
  catalog.value = entries.sort((a, b) => updateTime(b) - updateTime(a) || a.id.localeCompare(b.id));
}

function route(id: string, state = "", keepReview = false) {
  const url = location.read();
  for (const [key, value] of [["flow", id], ["stage", state]]) {
    if (value) url.searchParams.set(key, value);
    else url.searchParams.delete(key);
  }
  if (!keepReview) {
    url.searchParams.delete("cycle");
    url.searchParams.delete("round");
    url.hash = "";
  }
  location.replace(url);
}

async function load(id: string, requestedStage = "", refreshCatalog = false, focus = false) {
  if (writing.value) return;
  const generation = ++request;
  loading.value = true;
  error.value = "";
  const sameFlow = flowId.value === id;
  if (!sameFlow) view.value = undefined;
  flowId.value = id;
  try {
    if (refreshCatalog || !id) {
      const entries = await props.context.api.get<CatalogEntry[]>("api/v1/flows/catalog");
      if (disposed || generation !== request) return;
      installCatalog(entries);
    }
    if (!id && assetFilter.value && matching.value.length === 1) {
      id = matching.value[0]!.id;
      flowId.value = id;
    }
    if (!id) { route(""); return; }
    const result = await props.context.api.get<Workbench>(`api/v1/flows/${encodeURIComponent(id)}/workbench`);
    if (disposed || generation !== request) return;
    view.value = result;
    stageId.value = result.flow.states[requestedStage] ? requestedStage
      : result.preferredStageId || defaultStage(result.flow);
    route(id, stageId.value, sameFlow || refreshCatalog);
    editorKey.value++;
    uncertainDelete.value = false;
    if (focus) { await nextTick(); heading.value?.focus(); }
  } catch (cause) {
    if (!disposed && generation === request) {
      error.value = reviewError(cause);
      if (refreshCatalog && uncertainDelete.value && !catalog.value.some(item => item.id === id)) {
        view.value = undefined;
        flowId.value = "";
        route("");
      }
    }
  } finally {
    if (generation === request) loading.value = false;
  }
}

function navigate(action: () => void, allowLoading = false) {
  if ((loading.value && !allowLoading) || writing.value || editor.value?.isBusy()) return;
  if (editor.value?.isDirty()) pending.value = action;
  else action();
}

function selectFlow(id: string) {
  if (flowId.value === id && view.value) return;
  navigate(() => {
    route(id);
    void load(id, "", false, true);
  }, true);
}

function selectStage(id: string) {
  if (stageId.value === id) return;
  navigate(() => {
    stageId.value = id;
    route(flowId.value, id);
    editorKey.value++;
  });
}

function discardAndContinue() {
  const next = pending.value;
  pending.value = undefined;
  editor.value?.discard();
  next?.();
}

async function remove() {
  if (writing.value || !view.value?.canDelete) return;
  writing.value = true;
  error.value = "";
  try {
    if (!await props.context.api.request<boolean>(`api/v1/flows/${encodeURIComponent(flowId.value)}`, { method: "DELETE" }))
      throw new Error("The service could not confirm deletion.");
    deleteDialog.value = false;
    view.value = undefined;
    flowId.value = "";
  } catch (cause) {
    error.value = reviewError(cause);
    uncertainDelete.value = true;
  } finally { writing.value = false; }
  if (!uncertainDelete.value) await load("");
}

function reviewChanged(flow: Flow) {
  if (view.value) view.value = { ...view.value, flow };
  void props.context.api.get<CatalogEntry[]>("api/v1/flows/catalog").then(entries => {
    if (!disposed) installCatalog(entries);
  }).catch(cause => { if (!disposed) error.value = reviewError(cause); });
}

function reviewDetails(flow: Flow) {
  if (view.value) view.value = { ...view.value, flow };
  const stage = flow.states[defaultStage(flow)];
  const entry = catalog.value.find(row => row.id === flow.id);
  if (entry && stage?.title) entry.title = stage.title;
}

onMounted(() => {
  const params = location.read().searchParams;
  void load(params.get("flow") || "", params.get("stage") || "", true);
});
onUnmounted(() => { disposed = true; });
</script>

<template>
  <div class="workflow-workbench">
    <aside class="workflow-catalog" aria-label="Workflow catalog">
      <header class="catalog-header">
        <h2>Open workflows</h2>
        <q-btn flat round icon="refresh" aria-label="Refresh workflows" :loading="loading"
          :disable="writing" @click="navigate(() => load(flowId, stageId, true))" />
      </header>
      <p v-if="loading && !catalog.length" role="status" class="catalog-empty">Loading workflows…</p>
      <div v-if="assetFilter" class="catalog-filter">
        <span>{{ assetFilter }}</span>
        <q-btn flat no-caps label="Clear filter" @click="clearFilter" />
      </div>
      <p v-if="!loading && !matching.length" class="catalog-empty">
        {{ assetFilter ? 'No open workflows for this asset.' : 'You have no open workflows to edit or review.' }}
      </p>
      <section v-for="group in groups.filter(group => group.rows.length)" :key="group.title" :aria-label="group.title">
        <h3>{{ group.title }}</h3>
        <ul class="flow-list">
          <li v-for="row in group.rows" :key="row.id">
            <button type="button" class="flow-row" :aria-current="row.id === flowId ? 'true' : undefined"
              :disabled="writing" :title="row.assetUrn" @click="selectFlow(row.id)">
              <span class="flow-row-copy">
                <strong>{{ workflowAssetName(row) }}</strong>
                <span v-if="row.name">{{ row.name }}</span>
                <small v-if="row.stage || row.title">{{ row.assetType === "RESOURCE" && row.title
                  ? row.title : row.stage ? label(row.stage) : row.title }}</small>
              </span>
              <q-icon name="chevron_right" size="18px" aria-hidden="true" />
            </button>
          </li>
        </ul>
      </section>
    </aside>

    <article class="workflow-detail" :aria-busy="loading || writing">
      <p v-if="error" class="workflow-alert" role="alert">{{ error }}</p>
      <template v-if="view">
        <header class="flow-heading">
          <div>
            <h2 ref="heading" tabindex="-1">{{ view.workflow.name || label(view.workflow.id) }}</h2>
            <p class="asset-id">{{ view.flow.assetUrn }}</p>
            <p class="flow-facts">
              <span>{{ label(view.flow.status?.toLowerCase() || 'open') }}</span>
              <span>Version {{ view.flow.workflowVersion }}</span>
              <span v-if="selectedEntry">{{ selectedEntry.editing ? 'Editing' : 'Reviewing' }}</span>
            </p>
          </div>
          <q-btn v-if="view.canDelete" flat no-caps color="negative" icon="delete_outline" label="Delete flow"
            :disable="loading || writing || uncertainDelete" @click="navigate(() => { deleteDialog = true; })" />
        </header>

        <nav class="flow-steps" aria-label="Workflow stages">
          <ol>
            <li v-for="step in stages" :key="step.schemaId"
              :class="{ 'selected-step': step.instances.some(item => item.id === stageId) }">
              <template v-if="step.instances.length">
                <span v-if="step.instances.length > 1" class="step-group">{{ label(step.schemaId) }}</span>
                <button v-for="(item, index) in step.instances" :key="item.id" type="button"
                  :aria-current="item.id === stageId ? 'step' : undefined" :disabled="loading || writing"
                  :aria-label="(step.instances.length === 1 ? label(step.schemaId) : item.title || 'Stage ' + (index + 1))
                    + (item.status === 'OPEN' ? ', open' : ', historical')"
                  @click="selectStage(item.id)">
                  <q-icon :name="item.status === 'OPEN' ? 'radio_button_checked' : 'check_circle_outline'" aria-hidden="true" />
                  <span>{{ step.instances.length === 1 ? label(step.schemaId) : item.title || 'Stage ' + (index + 1) }}</span>
                </button>
              </template>
              <span v-else class="unavailable-step"><q-icon name="radio_button_unchecked" aria-hidden="true" />{{ label(step.schemaId) }}</span>
            </li>
          </ol>
        </nav>

        <div v-if="stage" class="stage-body" :inert="loading || writing">
          <ResourcesReview v-if="view.reviewCycles" :key="editorKey" ref="editor" :context="context"
            :initial-flow="view.flow" @stage="stageId = $event" @changed="reviewChanged" @details="reviewDetails" />
          <WorkflowStageEditor v-else :key="editorKey" ref="editor" :context="context" :view="view"
            :stage-id="stageId" @refresh="advance => load(flowId, advance ? '' : stageId, true)" />
        </div>
        <p v-else class="detail-empty">No stage is available to this account.</p>
      </template>
      <div v-else class="detail-empty">
        <h2>{{ loading ? 'Loading workflow…' : 'Select a workflow' }}</h2>
        <p v-if="!loading">Open a workflow from the catalog to see its stages. To start one, open an asset in Workspaces.</p>
      </div>
    </article>

    <q-dialog :model-value="!!pending" aria-labelledby="discard-workflow-changes"
      @update:model-value="value => { if (!value) pending = undefined; }">
      <q-card class="workflow-dialog">
        <q-card-section><h3 id="discard-workflow-changes">Discard unsaved stage changes?</h3><p>Save your changes before leaving this stage, or discard them to continue.</p></q-card-section>
        <q-card-actions align="right">
          <q-btn flat no-caps label="Keep editing" autofocus @click="pending = undefined" />
          <q-btn unelevated no-caps color="primary" label="Discard changes" @click="discardAndContinue" />
        </q-card-actions>
      </q-card>
    </q-dialog>
    <q-dialog v-model="deleteDialog" :persistent="writing" aria-labelledby="delete-workflow-title">
      <q-card class="workflow-dialog">
        <q-card-section>
          <h3 id="delete-workflow-title">Delete this flow and its history?</h3>
          <p>All stages, transitions, review cycles, decisions, and attachments in this flow will be permanently deleted.</p>
          <p v-if="error" class="workflow-alert" role="alert">{{ error }}</p>
          <p v-if="uncertainDelete">Close this dialog and refresh the catalog to check the saved flow.</p>
        </q-card-section>
        <q-card-actions align="right">
          <q-btn flat no-caps label="Cancel" autofocus :disable="writing" @click="deleteDialog = false" />
          <q-btn unelevated no-caps color="negative" label="Delete flow" :loading="writing" :disable="uncertainDelete" @click="remove" />
        </q-card-actions>
      </q-card>
    </q-dialog>
  </div>
</template>

<style scoped>
.workflow-workbench { display: grid; grid-template-columns: minmax(230px, 290px) minmax(0, 1fr); gap: 16px; align-items: start; color: var(--klab-ink); }
.workflow-catalog, .workflow-detail { min-width: 0; border: 1px solid var(--klab-border); background: var(--klab-surface); border-radius: var(--klab-radius); }
.workflow-catalog { max-height: min(76vh, 60rem); overflow: auto; }
.catalog-header { display: flex; padding: 8px 12px 8px 16px; min-height: 54px; align-items: center; justify-content: space-between; border-bottom: 1px solid var(--klab-border); }
.catalog-header h2, .workflow-catalog h3 { margin: 0; font-size: .96rem; line-height: 1.4; font-weight: 650; }
.workflow-catalog h3 { padding: 12px 16px 3px; color: var(--klab-muted); font-size: .82rem; }
.catalog-empty { padding: 16px; margin: 0; color: var(--klab-muted); }
.catalog-filter { padding: 6px 12px; display: flex; flex-wrap: wrap; align-items: center; gap: 4px; overflow-wrap: anywhere; border-bottom: 1px solid var(--klab-border); }
.flow-list, .flow-steps ol { margin: 0; padding: 0; list-style: none; }
.flow-row { display: flex; align-items: center; justify-content: space-between; width: 100%; gap: 6px; padding: 9px 14px 9px 16px; min-height: 48px; text-align: left; background: transparent; border: 0; color: inherit; font: inherit; cursor: pointer; }
.flow-row:hover, .flow-row[aria-current="true"] { background: var(--klab-selection); }
.flow-row[aria-current="true"] .q-icon { color: var(--klab-action); }
.flow-row-copy { display: grid; min-width: 0; gap: 2px; overflow-wrap: anywhere; }
.flow-row-copy span, .flow-row-copy small { color: var(--klab-muted); font-size: .8rem; }
.asset-id { font: .85rem var(--klab-mono); color: var(--klab-muted); }
.flow-heading, .stage-body, .detail-empty { padding: clamp(14px, 3vw, 24px); }
.flow-heading { display: flex; justify-content: space-between; align-items: start; flex-wrap: wrap; gap: 10px 20px; overflow-wrap: anywhere; }
.flow-heading h2, .detail-empty h2, .workflow-dialog h3 { margin: 0 0 6px; font-size: 1.35rem; line-height: 1.3; font-weight: 650; }
.flow-heading p, .detail-empty p { margin: 0; }
.flow-heading .flow-facts { margin-top: 8px; display: flex; flex-wrap: wrap; gap: 6px 16px; font-size: .82rem; color: var(--klab-muted); }
.flow-steps { border-block: 1px solid var(--klab-border); padding: 7px clamp(14px, 3vw, 24px); background: var(--klab-surface-alt); }
.flow-steps ol { display: flex; flex-wrap: wrap; gap: 4px 12px; }
.flow-steps li { display: flex; align-items: center; flex-wrap: wrap; gap: 4px; min-width: 0; }
.flow-steps li:not(:last-child)::after { content: ""; display: block; width: 14px; height: 1px; background: var(--klab-field-border); }
.flow-steps button, .unavailable-step { display: inline-flex; align-items: center; text-align: left; min-height: 44px; gap: 7px; padding: 5px 8px; font: inherit; overflow-wrap: anywhere; }
.flow-steps button { border-radius: var(--klab-radius); border: 1px solid transparent; background: transparent; color: var(--klab-ink); cursor: pointer; }
.flow-steps button:hover, .flow-steps button[aria-current="step"] { background: var(--klab-selection); }
.flow-steps button[aria-current="step"] { color: var(--klab-action); border-color: var(--klab-action); font-weight: 650; }
.unavailable-step, .step-group { color: var(--klab-muted); }
.step-group { font-size: .82rem; }
.detail-empty { color: var(--klab-muted); }
.detail-empty h2 { color: var(--klab-ink); }
.workflow-alert { color: var(--klab-danger); padding-inline: 16px; overflow-wrap: anywhere; }
.workflow-dialog { width: min(100%, 32rem); }
.flow-row:focus-visible, .flow-steps button:focus-visible { outline: 2px solid var(--klab-action); outline-offset: -2px; }
@media (max-width: 760px) {
  .workflow-workbench { grid-template-columns: minmax(0, 1fr); }
  .workflow-catalog { max-height: 38vh; }
  .flow-steps li:not(:last-child)::after { width: 8px; }
}
</style>
