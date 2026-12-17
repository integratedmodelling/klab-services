<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from "vue";
import { QBtn, QCard, QCardActions, QCardSection, QDialog, QInput } from "quasar";
import type { DashboardContext } from "@klab-dashboard/types";
import SubmittedTextField from "./SubmittedTextField.vue";
import { submittedTextHistory, workflowTextField } from "./submitted-text-history";
import { reviewError } from "@klab-dashboard/services/review-errors";
import { downloadAttachment, label, type Attachment, type Candidate, type Workbench } from "./workflow-model";

const props = defineProps<{ context: DashboardContext; view: Workbench; stageId: string }>();
const emit = defineEmits<{ refresh: [advance?: boolean] }>();
const stage = computed(() => props.view.flow.states[props.stageId]!);
const schema = computed(() => props.view.workflow.states[stage.value.schemaId]);
const resourceReview = computed(() => props.view.workflow.id === "resource-review");
const decision = computed(() => props.view.flow.history.find(entry =>
  entry.targetStateId === props.stageId && typeof entry.metadata?.comment === "string"));
const decisionAction = computed(() => decision.value?.transitionId
  ? props.view.workflow.transitions[decision.value.transitionId]?.description : undefined);
const controls = computed(() => props.view.controls[props.stageId]);
const flowPath = computed(() => `api/v1/flows/${encodeURIComponent(props.view.flow.id)}`);
const stagePath = computed(() => `${flowPath.value}/states/${encodeURIComponent(props.stageId)}`);
const stageTitle = computed(() => stage.value.title ?? (resourceReview.value ? label(stage.value.schemaId) : ""));
const stageDescription = computed(() => stage.value.description ?? (resourceReview.value ? schema.value?.description ?? "" : ""));
const title = ref(stageTitle.value), description = ref(stageDescription.value);
const busy = ref(false), error = ref(""), notice = ref("");
const reconcile = ref(false);
const attachmentType = ref(schema.value?.attachments[0]?.type ?? "");
const confirmation = ref<"transition" | "delete" | "">("");
const selected = ref(""), rationale = ref("");
const assignees = ref("");
const choice = computed(() => controls.value?.transitions.find(option => option.id === selected.value));
const submission = computed(() => choice.value?.proposalOperation === "SUBMIT");
const proposals = computed(() => stage.value.attachments.filter(file => file.mediaType === "application/vnd.klab.proposal+yaml"));
const ontologies = computed(() => stage.value.attachments.filter(file => file.mediaType === "application/vnd.klab.ontology"));
const proposal = ref(""), ontology = ref(""), candidate = ref<Candidate>();
const dossier = ref<File>();
const fileInput = ref<HTMLInputElement>();
const files = ref<File[]>([]);
const rule = computed(() => schema.value?.attachments.find(item => item.type === attachmentType.value));
const remaining = computed(() => {
  const selectedRule = rule.value;
  return !selectedRule || selectedRule.arity < 0 ? Infinity
    : selectedRule.arity - stage.value.attachments.filter(file => file.type === selectedRule.type).length;
});
const dirtyDetails = computed(() => title.value !== stageTitle.value || description.value !== stageDescription.value);
const input = ref<Record<string, string>>({});
interface Action {
  id: string;
  label: string;
  revision: number;
  missing: { name: string; javaType?: string }[];
}
const actions = ref<Action[]>([]);
const actionDirty = computed(() => Object.values(input.value).some(value => value.trim()));
const isDirty = () => dirtyDetails.value || !!files.value.length || !!rationale.value.trim() || actionDirty.value;
const isBusy = () => busy.value;
function discard() {
  title.value = stageTitle.value;
  description.value = stageDescription.value;
  files.value = [];
  rationale.value = "";
  input.value = {};
  if (fileInput.value) fileInput.value.value = "";
}
defineExpose({ isDirty, isBusy, discard });

function request<T>(path: string, method: string, body?: unknown) {
  return props.context.api.request<T>(path, { method, headers: { "Content-Type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body) });
}

async function operation(run: () => Promise<void>, writing = false) {
  if (busy.value) return;
  busy.value = true;
  error.value = notice.value = "";
  try { await run(); }
  catch (cause) {
    error.value = reviewError(cause);
    if (writing && !/^4\d\d\b/.test(error.value)) reconcile.value = true;
  } finally { busy.value = false; }
}

async function save() {
  if (files.value.length || actionDirty.value) return false;
  const toSave = { title: title.value, description: description.value };
  const history = submittedTextHistory(props.context.auth);
  const workflow = props.view.workflow.id;
  await operation(async () => {
    await request(`${stagePath.value}/details`, "POST", { expectedRevision: props.view.flow.revision, ...toSave });
    await history.remember({
      [workflowTextField(workflow, "title")]: toSave.title,
      [workflowTextField(workflow, "description")]: toSave.description,
    });
    notice.value = "Stage details saved.";
    emit("refresh");
  }, true);
  return !error.value;
}

async function upload() {
  const file = files.value[0], attachmentRule = rule.value;
  if (!file || !attachmentRule || remaining.value < 1) return;
  await operation(async () => {
    const mediaType = attachmentRule.mediaType && !attachmentRule.mediaType.endsWith("/*")
      ? attachmentRule.mediaType : file.type || "application/octet-stream";
    const limit = mediaType === "application/vnd.klab.ontology" ? 2
      : mediaType === "application/vnd.klab.proposal+yaml" ? 4 : 16;
    if (file.size > limit * 1024 * 1024) {
      error.value = `Choose a file up to ${limit} MiB.`;
      return;
    }
    const bytes = new Uint8Array(await file.arrayBuffer());
    const chunks: string[] = [];
    for (let offset = 0; offset < bytes.length; offset += 8192)
      chunks.push(String.fromCharCode(...bytes.subarray(offset, offset + 8192)));
    await request(`${stagePath.value}/attachments`, "POST", {
      type: attachmentRule.type, mediaType, assetType: attachmentRule.assetType, fileName: file.name,
      content: btoa(chunks.join("")), expectedRevision: props.view.flow.revision,
    });
    files.value = [];
    if (fileInput.value) fileInput.value.value = "";
    emit("refresh");
  }, true);
}

function download(file: Attachment) {
  return operation(async () => {
    const encoded = await props.context.api.get<string>(`${flowPath.value}/attachments/${encodeURIComponent(file.id)}`);
    downloadAttachment(encoded, file);
  });
}

function parameterType(javaType = "") {
  if (/^(boolean|java\.lang\.Boolean)$/.test(javaType)) return "boolean";
  if (/^(int|long|float|double|short|byte|java\.lang\.(Integer|Long|Float|Double|Short|Byte))$/.test(javaType)) return "number";
  return "text";
}
function valid(action: Action) {
  return action.missing.every(parameter => !!input.value[parameter.name]?.trim()
    && (parameterType(parameter.javaType) !== "number" || Number.isFinite(Number(input.value[parameter.name]))));
}
function execute(action: Action) {
  if (!valid(action)) return;
  return operation(async () => {
    const parameters = Object.fromEntries(action.missing.map(parameter => {
      const value = input.value[parameter.name], type = parameterType(parameter.javaType);
      return [parameter.name, type === "number" ? Number(value) : type === "boolean" ? value === "true" : value];
    }));
    await request(`${stagePath.value}/actions/${encodeURIComponent(action.id)}`, "POST", {
      expectedRevision: action.revision, parameters,
    });
    input.value = {};
    emit("refresh");
  }, true);
}

const transitionBlocked = computed(() => choice.value?.blocked || (submission.value && !proposals.value.length
  ? "Upload a proposal before submitting this stage." : choice.value?.proposalOperation && !submission.value
  && !stage.value.proposalReview?.candidate ? "A bound proposal is required for this decision."
  : choice.value?.proposalOperation === "ACCEPT" && !stage.value.proposalReview?.candidate.ontology
    ? "Acceptance requires the exact reviewed ontology." : ""));

function openTransition() {
  confirmation.value = "transition";
  candidate.value = submission.value ? undefined : stage.value.proposalReview?.candidate;
  proposal.value = proposals.value.length === 1 ? proposals.value[0]!.id : "";
  ontology.value = ontologies.value.length === 1 ? ontologies.value[0]!.id : "";
}

function closeConfirmation() {
  confirmation.value = "";
  assignees.value = "";
  rationale.value = "";
  dossier.value = undefined;
  candidate.value = undefined;
}

function inspectCandidate() {
  candidate.value = undefined;
  return operation(async () => {
    const query = new URLSearchParams({ proposal: proposal.value, revision: String(props.view.flow.revision) });
    if (ontology.value) query.set("ontology", ontology.value);
    candidate.value = await props.context.api.get<Candidate>(`${stagePath.value}/candidate?${query}`);
  });
}
async function confirm() {
  if (confirmation.value === "delete") {
    await operation(async () => {
      if (!await request<boolean>(stagePath.value, "DELETE")) throw new Error("Stage deletion was not confirmed.");
      confirmation.value = "";
      emit("refresh", true);
    }, true);
    return;
  }
  const transition = choice.value;
  if (!transition || transitionBlocked.value || dirtyDetails.value || files.value.length
      || (transition.commentRequired && !rationale.value.trim())
      || (transition.proposalOperation && (!candidate.value || !submission.value && !rationale.value.trim()))) return;
  const history = submittedTextHistory(props.context.auth);
  const decisionNotes = rationale.value.trim();
  const workflow = props.view.workflow.id;
  await operation(async () => {
    let evidence: unknown;
    if (submission.value && dossier.value) {
      try { evidence = JSON.parse(await dossier.value.text()); }
      catch { error.value = "Choose a valid JSON dossier."; return; }
    }
    await request(`${flowPath.value}/transitions`, "POST", {
      transitionId: transition.id, sourceStateId: props.stageId, expectedRevision: props.view.flow.revision,
      targetState: resourceReview.value ? undefined
        : { assignees: [...new Set(assignees.value.split(/[\s,]+/).filter(Boolean))] },
      metadata: transition.commentRequired ? { comment: decisionNotes } : undefined,
      proposalReview: transition.proposalOperation
        ? { version: 1, candidate: candidate.value, rationale: decisionNotes, dossier: evidence } : undefined,
    });
    if (transition.commentRequired || transition.proposalOperation)
      await history.remember({ [workflowTextField(workflow, "decision")]: decisionNotes });
    confirmation.value = "";
    rationale.value = "";
    emit("refresh", true);
  }, true);
}

let unregister: (() => void) | undefined;
onMounted(() => {
  unregister = props.context.registerNavigationGuard?.({
    isDirty: () => isDirty() || isBusy(), isBusy,
    canSave: () => dirtyDetails.value && !files.value.length && !actionDirty.value && !reconcile.value,
    save, discard,
  });
  if (controls.value?.canEdit)
    void operation(async () => { actions.value = await props.context.api.get<Action[]>(`${stagePath.value}/actions`); });
});
onUnmounted(() => unregister?.());
</script>

<template>
  <div class="stage-editor" :aria-busy="busy">
    <header>
      <h3>{{ label(stage.schemaId) }}</h3>
      <p v-if="schema?.description">{{ schema.description }}</p>
      <p v-if="schema?.instructions">{{ schema.instructions }}</p>
      <p v-if="schema?.completionCriteria"><strong>Completion criteria</strong> {{ schema.completionCriteria }}</p>
    </header>
    <section v-if="resourceReview && decision" aria-label="Decision comment">
      <h4>Decision comment</h4>
      <p>{{ decision.metadata?.comment }}</p>
      <p v-if="decisionAction || decision.actor">{{ [decisionAction, decision.actor].filter(Boolean).join(" · ") }}</p>
    </section>
    <p v-if="error" class="stage-error" role="alert">{{ error }}</p>
    <p v-if="notice" role="status">{{ notice }}</p>
    <p v-if="reconcile" role="status">The write could not be confirmed. Refresh the saved workflow before retrying.</p>
    <section v-if="stage.proposalReview" aria-label="Recorded proposal review">
      <h4>{{ label(stage.proposalReview.status?.toLowerCase() || 'Proposal review') }}</h4>
      <p>{{ stage.proposalReview.candidate.proposalId }} · {{ stage.proposalReview.candidate.revisionId }}</p>
      <p v-if="stage.proposalReview.rationale">{{ stage.proposalReview.rationale }}</p>
    </section>
    <section v-if="controls?.canEdit || stage.title || stage.description" aria-label="Stage details">
      <form v-if="controls?.canEdit" class="stage-form" @submit.prevent="save">
        <SubmittedTextField :auth="context.auth" :field="workflowTextField(view.workflow.id, 'title')" @use="title = $event">
          <q-input v-model="title" outlined label="Stage title" maxlength="512" :disable="busy || reconcile" />
        </SubmittedTextField>
        <SubmittedTextField :auth="context.auth" :field="workflowTextField(view.workflow.id, 'description')" @use="description = $event">
          <q-input v-model="description" outlined type="textarea" label="Stage description" maxlength="65536" :disable="busy || reconcile" />
        </SubmittedTextField>
        <q-btn outline no-caps label="Save stage details" type="submit" :disable="busy || reconcile || !dirtyDetails || !!files.length || actionDirty" />
      </form>
      <template v-else>
        <h4 v-if="stage.title">{{ stage.title }}</h4>
        <p v-if="stage.description">{{ stage.description }}</p>
      </template>
    </section>
    <section v-if="stage.attachments.length || schema?.attachments.length" aria-labelledby="workflow-files">
      <h4 id="workflow-files">Attachments</h4>
      <ul v-if="stage.attachments.length" class="stage-files">
        <li v-for="file in stage.attachments" :key="file.id">
          <div>{{ file.fileName }}<small>{{ label(file.type) }}</small></div>
          <q-btn flat no-caps icon="download" label="Download" :aria-label="'Download ' + file.fileName" :disable="busy" @click="download(file)" />
        </li>
      </ul>
      <p v-else>No attachments have been added.</p>
      <form v-if="controls?.canEdit && schema?.attachments.length" class="stage-form" @submit.prevent="upload">
        <label>Attachment type
          <select v-model="attachmentType" :disabled="busy || reconcile">
            <option v-for="item in schema.attachments" :key="item.type" :value="item.type">
              {{ label(item.type) }}{{ item.required ? ' (required)' : '' }}
            </option>
          </select>
        </label>
        <label>File
          <input ref="fileInput" type="file" :accept="rule?.mediaType" :disabled="busy || reconcile || remaining < 1"
            @change="files = Array.from(($event.target as HTMLInputElement).files ?? [])" />
        </label>
        <p v-if="remaining < 1">The stage has reached the limit for this attachment type.</p>
        <q-btn outline no-caps label="Upload attachment" type="submit"
          :disable="busy || reconcile || !files.length || remaining < 1 || dirtyDetails" />
      </form>
    </section>
    <section v-if="actions.length" aria-labelledby="workflow-actions">
      <h4 id="workflow-actions">Stage actions</h4>
      <form v-for="action in actions" :key="action.id" class="stage-form" @submit.prevent="execute(action)">
        <label v-for="parameter in action.missing" :key="parameter.name">
          {{ label(parameter.name) }}
          <select v-if="parameterType(parameter.javaType) === 'boolean'" v-model="input[parameter.name]" :disabled="busy || reconcile">
            <option value="">Choose a value</option><option value="true">Yes</option><option value="false">No</option>
          </select>
          <input v-else v-model="input[parameter.name]" :type="parameterType(parameter.javaType)"
            :step="parameterType(parameter.javaType) === 'number' ? 'any' : undefined" required :disabled="busy || reconcile" />
        </label>
        <q-btn outline no-caps :label="action.label || label(action.id)" type="submit"
          :disable="busy || reconcile || !valid(action) || dirtyDetails || !!files.length" />
      </form>
    </section>
    <footer v-if="controls?.transitions.length || controls?.canDelete" class="stage-footer">
      <template v-if="controls.transitions.length">
        <label>Next stage
          <select v-model="selected" :disabled="busy || reconcile">
            <option value="">Choose a transition</option>
            <option v-for="option in controls.transitions" :key="option.id" :value="option.id">
              {{ option.label || label(option.id) }} · {{ label(option.target) }}
            </option>
          </select>
        </label>
        <p v-if="transitionBlocked">{{ transitionBlocked }}</p>
        <q-btn unelevated no-caps color="primary" label="Continue"
          :disable="busy || reconcile || !choice || !!transitionBlocked || isDirty()"
          @click="openTransition" />
      </template>
      <q-btn v-if="controls.canDelete" flat no-caps color="negative" label="Delete stage"
        :disable="busy || reconcile || isDirty()" @click="confirmation = 'delete'" />
    </footer>
    <q-dialog :model-value="!!confirmation" :persistent="busy" aria-labelledby="confirm-stage-change"
      @update:model-value="value => { if (!value) closeConfirmation(); }">
      <q-card class="workflow-dialog">
        <q-card-section>
          <h3 id="confirm-stage-change">{{ confirmation === 'delete' ? 'Delete this stage?' : 'Confirm workflow transition' }}</h3>
          <p v-if="confirmation === 'delete'">The stage and its attachments will be permanently removed.</p>
          <div v-else class="stage-form transition-fields">
            <p>{{ choice?.label || label(choice?.id || '') }} → {{ label(choice?.target || '') }}</p>
            <label v-if="submission">Proposal file
              <select v-model="proposal" :disabled="busy || reconcile" @change="candidate = undefined">
                <option value="">Choose a proposal</option>
                <option v-for="file in proposals" :key="file.id" :value="file.id">{{ file.fileName }}</option>
              </select>
            </label>
            <label v-if="submission && ontologies.length">Ontology file
              <select v-model="ontology" :disabled="busy || reconcile" @change="candidate = undefined">
                <option value="">No ontology attached to this decision</option>
                <option v-for="file in ontologies" :key="file.id" :value="file.id">{{ file.fileName }}</option>
              </select>
            </label>
            <q-btn v-if="submission" outline no-caps label="Inspect candidate" :disable="!proposal || busy || reconcile" @click="inspectCandidate" />
            <div v-if="candidate" class="candidate-binding">
              <strong>{{ candidate.proposalId }}</strong>
              <p>Revision {{ candidate.revisionId }}</p>
              <p>Proposal checksum {{ candidate.proposal.checksum }}</p>
              <p v-if="candidate.ontology">Ontology checksum {{ candidate.ontology.checksum }}</p>
            </div>
            <label v-if="submission">Review dossier (optional JSON file)
              <input type="file" accept=".json,application/json" :disabled="busy || reconcile"
                @change="dossier = ($event.target as HTMLInputElement).files?.[0]" />
            </label>
            <SubmittedTextField v-if="choice?.proposalOperation || choice?.commentRequired" :auth="context.auth"
              :field="workflowTextField(view.workflow.id, 'decision')" @use="rationale = $event">
              <q-input v-model="rationale" outlined type="textarea" maxlength="16000"
                :label="choice?.commentRequired ? 'Decision comment (required)' : submission ? 'Submission notes' : 'Decision rationale'"
                :disable="busy || reconcile" />
            </SubmittedTextField>
            <q-input v-if="!resourceReview" v-model="assignees" outlined label="Next-stage assignees"
              hint="Enter usernames separated by commas." :disable="busy || reconcile" />
          </div>
          <p v-if="error" class="stage-error" role="alert">{{ error }}</p>
        </q-card-section>
        <q-card-actions align="right">
          <q-btn flat no-caps label="Cancel" :disable="busy" @click="closeConfirmation" />
          <q-btn unelevated no-caps :color="confirmation === 'delete' ? 'negative' : 'primary'"
            :label="confirmation === 'delete' ? 'Delete stage' : 'Confirm transition'"
            :loading="busy" :disable="reconcile || (confirmation === 'transition'
              && ((!!choice?.commentRequired && !rationale.trim())
                || (!!choice?.proposalOperation && (!candidate || !submission && !rationale.trim()))))"
            @click="confirm" />
        </q-card-actions>
      </q-card>
    </q-dialog>
  </div>
</template>

<style scoped>
.stage-editor { display: grid; gap: 20px; min-width: 0; }
.stage-editor h3, .workflow-dialog h3 { margin: 0 0 8px; font-size: 1.15rem; line-height: 1.35; font-weight: 650; }
.stage-editor h4 { margin: 0 0 8px; font-size: 1rem; line-height: 1.4; font-weight: 650; }
.stage-editor p, .workflow-dialog p { margin: 0; white-space: pre-wrap; overflow-wrap: anywhere; }
.stage-editor p + p { margin-top: 6px; }
.stage-editor section, .stage-footer { padding-top: 16px; border-top: 1px solid var(--klab-border); }
.stage-form, .stage-footer { display: grid; gap: 12px; justify-items: start; }
.stage-form + .stage-form { margin-top: 12px; }
.stage-form label, .stage-footer label { display: grid; gap: 5px; font-weight: 600; }
.stage-form label, .stage-form .q-field { width: min(100%, 42rem); }
.stage-form input, .stage-form select, .stage-footer select {
  min-width: 0; max-width: 100%; padding: 8px; min-height: 42px; border: 1px solid var(--klab-field-border);
  border-radius: var(--klab-radius); color: var(--klab-ink); background: var(--klab-surface); font: inherit;
}
.stage-files { margin: 0 0 14px; padding: 0; list-style: none; }
.stage-files li { display: flex; align-items: center; justify-content: space-between; gap: 8px; padding: 5px 0; overflow-wrap: anywhere; }
.stage-files small { display: block; color: var(--klab-muted); }
.stage-error { color: var(--klab-danger); }
.workflow-dialog { width: min(100%, 32rem); }
.transition-fields { min-width: 0; }
.candidate-binding { min-width: 0; overflow-wrap: anywhere; }
</style>
