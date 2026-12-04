<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from "vue";
import type { DashboardContext } from "@klab-dashboard/types";
import ProposalFieldEditor from "@klab-dashboard/workspaces/ProposalFieldEditor.vue";
import type { ProposalField } from "@klab-dashboard/workspaces/proposal-schema";
import { readRule, writeRule } from "@klab-dashboard/workspaces/rule-numbers";
const props = defineProps<{ context: DashboardContext; authority: string }>();
interface Proposal { id: string; namespace: string; alias: string; identity: string; status: string; approvedAlias?: string; message?: string }
interface Snapshot { revision: number; proposals: Proposal[]; codelists: Record<string, { entries: { code: string; value: string }[] }>;
  editor?: { title: string; schema: string; value: string };
  repository?: { revision: string; writable: boolean };
  catalogNames?: Record<string, string>;
  policies?: Record<string, { listId: string; providerDeclared: boolean; acceptsProposals: boolean; entryEditor?: boolean }> }
const snapshot = ref<Snapshot | null>(null), activeOperation = ref<string | null>(null), error = ref("");
const reloadNotice = ref("");
let commandSequence = 0;
const busy = computed(() => activeOperation.value !== null);
const reloading = computed(() => activeOperation.value === "RELOAD_REPOSITORY");
const selected = ref<Proposal | null>(null), approvedAlias = ref(""), rationale = ref("");
const administrator = computed(() => Array.isArray(props.context.capabilities?.permissions)
  && props.context.capabilities.permissions.includes("ADMINISTER"));
const namespace = ref(""), editing = ref<string | null>(null), codeAlias = ref(""), identity = ref("");
const creatingList = ref(false), newNamespace = ref("");
const rename = ref<{ kind: "codelist" | "catalog"; original: string; name: string; revision: number } | null>(null);
const renamed = ref("");
const rule = ref<{ alias: string; title: string; revision: number; field: ProposalField & { $defs?: Record<string,ProposalField> }; value: unknown } | null>(null);
const managed = new Set<string>();
const editorHeading = ref<HTMLElement | null>(null);
const writable = computed(() => administrator.value && (snapshot.value?.repository?.writable ?? true));
const canReload = computed(() => administrator.value && !!snapshot.value?.repository);
const editOpen = computed(() => !!(creatingList.value || rename.value || selected.value
  || (writable.value && rule.value) || editing.value !== null || codeAlias.value || identity.value));
const namespaces = computed(() => Object.keys(snapshot.value?.codelists || {}).sort());
const entries = computed(() => snapshot.value?.codelists[namespace.value]?.entries || []);
const policy = computed(() => snapshot.value?.policies?.[namespace.value]);
const catalogs = computed(() => [...new Set([...Object.values(snapshot.value?.catalogNames ?? {}),
  ...Object.values(snapshot.value?.policies ?? {}).map(p => p.listId)])].sort());
function beginRename(kind: "codelist" | "catalog") {
  const original = kind === "codelist" ? namespace.value : policy.value?.listId ?? catalogs.value[0];
  if (!original || !snapshot.value) return;
  creatingList.value = false; renamed.value = "";
  rename.value = { kind, original, name: original, revision: snapshot.value.revision };
}
async function saveRename() {
  const form = rename.value;
  if (!form) return;
  const list = form.kind === "codelist", newName = form.name.trim();
  if (await command(list ? "RENAME_LIST" : "RENAME_CATALOG", {
    [list ? "namespace" : "catalog"]: form.original, newName, expectedRevision: form.revision
  })) {
    if (list) namespace.value = newName;
    renamed.value = (list ? "Codelist" : "Catalog") + " renamed to " + newName + ".";
    rename.value = null;
  }
}
function editable(alias: string) {
  if (!writable.value) return false;
  if (snapshot.value?.repository) return writable.value;
  const history = snapshot.value?.proposals.filter(p => p.namespace === namespace.value && p.approvedAlias === alias) || [];
  return history.some(p => p.status === "MANAGED")
    && !history.some(p => p.status === "ACCEPTED" || p.status === "REDIRECTED");
}
function resetEditor() { editing.value = null; rule.value = null; codeAlias.value = ""; identity.value = ""; }
async function saveDefinition() {
  if (!rule.value) return;
  if (await command("UPDATE_DEFINITION", { namespace: namespace.value, alias: rule.value.alias,
    definition: writeRule(rule.value.value), expectedRevision: rule.value.revision })) rule.value = null;
}
async function createList() {
  const name = newNamespace.value.trim();
  if (await command("CREATE_LIST", { namespace: name })) {
    namespace.value = name; creatingList.value = false; newNamespace.value = "";
  }
}
async function deleteList() {
  if (!window.confirm(`Delete codelist ${namespace.value} and all its aliases? Existing references will stop resolving.`)) return;
  await command("DELETE_LIST", { namespace: namespace.value });
}
function editEntry(entry: { code: string; value: string }) {
  editing.value = entry.code; codeAlias.value = entry.code; identity.value = entry.value;
}
async function saveCode() {
  if (await command(editing.value === null ? "CREATE" : "UPDATE", {
    namespace: namespace.value, alias: editing.value ?? codeAlias.value,
    approvedAlias: codeAlias.value, identity: identity.value
  })) resetEditor();
}
watch(namespace, () => { resetEditor(); if (rename.value?.kind === "codelist") rename.value = null; });
const pending = computed(() => snapshot.value?.proposals.filter(p => p.status === "PENDING") || []);
async function command(operation: string, values: Record<string, unknown> = {}) {
  if (busy.value || !props.authority) return false;
  const reload = operation === "RELOAD_REPOSITORY";
  if (reload && (!canReload.value || editOpen.value)) return false;
  const authority = props.authority;
  const sequence = ++commandSequence;
  activeOperation.value = operation;
  error.value = ""; reloadNotice.value = "";
  try {
    const response = await props.context.api.request<Snapshot>("api/v1/authority/codelists", {
      method: "POST", includeProblemDetail: reload ? [400, 409, 503] : true, headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ operation, authority, expectedRevision: snapshot.value?.revision || 0, ...values })
    });
    if (operation === "GET_DEFINITION") {
      if (sequence !== commandSequence) return false;
      if (!response.editor) throw new Error("The authority did not return an entry editor");
      rule.value = { alias: String(values.alias), revision: response.revision, title: response.editor.title,
        field: JSON.parse(response.editor.schema), value: readRule(response.editor.value) };
      await nextTick();
      if (sequence !== commandSequence) return false;
      editorHeading.value?.focus();
      return true;
    }
    const repositoryRevision = response?.repository?.revision;
    if (reload && !repositoryRevision) throw new Error("The Reasoner did not return a Git revision.");
    // A Git edit can change the binding or comparison profiles without changing the codelist blob.
    // Notify listeners for the initiating binding even if this panel has since switched elsewhere.
    if (reload || ["UPDATE_DEFINITION", "CREATE", "UPDATE", "DELETE", "CREATE_LIST", "DELETE_LIST", "RENAME_LIST", "RENAME_CATALOG", "REVIEW"].includes(operation)) {
      const change = { authority, service: document.baseURI };
      window.dispatchEvent(new CustomEvent("klab-authority-definitions", { detail: change }));
      try {
        const channel = new BroadcastChannel("klab-authority-definitions");
        channel.postMessage(change);
        channel.close();
      } catch { /* The receiving view also refreshes on its next activation. */ }
    }
    if (sequence !== commandSequence) return false;
    snapshot.value = response;
    if (operation === "LIST" || reload) { rename.value = null; renamed.value = ""; }
    if (reload) reloadNotice.value = "Reloaded authority configuration from Git.";
    rule.value = null;
    selected.value = null;
    if (!namespaces.value.includes(namespace.value)) namespace.value = namespaces.value[0] || "";
    return true;
  } catch (cause) {
    if (sequence !== commandSequence) return false;
    const message = cause instanceof Error ? cause.message : String(cause);
    const detail = message.startsWith("409") ? `${message}. Refresh to see the published revision.` : message;
    error.value = reload ? `Could not reload authority configuration from Git. ${detail}` : detail;
    return false;
  }
  finally { if (sequence === commandSequence) activeOperation.value = null; }
}
function select(proposal: Proposal) { selected.value = proposal; approvedAlias.value = proposal.alias; rationale.value = ""; }
async function review(decision: string) {
  if (!selected.value) return;
  await command("REVIEW", { namespace: selected.value.namespace, proposalId: selected.value.id,
    decision, approvedAlias: approvedAlias.value, message: rationale.value });
}
async function remove(namespace: string, alias: string) {
  if (!window.confirm(`Withdraw ${namespace}:${alias}? Existing source references will no longer resolve.`)) return;
  if (await command("DELETE", { namespace, alias, message: "Removed by administrator" })) resetEditor();
}
watch(() => props.authority, () => {
  commandSequence++;
  activeOperation.value = null;
  snapshot.value = null; selected.value = null; creatingList.value = false; newNamespace.value = "";
  rename.value = null; renamed.value = ""; reloadNotice.value = "";
  resetEditor();
  void command("LIST");
}, { immediate: true });
onBeforeUnmount(() => { commandSequence++; });
</script>
<template>
  <section class="codelists">
    <header class="list-heading">
      <h2>Codelists</h2>
      <div class="controls">
        <button type="button" :disabled="busy" @click="command('LIST')">{{ activeOperation === 'LIST' ? 'Loading…' : 'Refresh' }}</button>
        <button v-if="canReload" type="button" :disabled="busy || editOpen" @click="command('RELOAD_REPOSITORY')">
          {{ reloading ? 'Reloading from Git…' : 'Reload from Git' }}
        </button>
      </div>
    </header>
      <p v-if="canReload && editOpen" class="reload-tip">Finish or cancel the current edit before reloading from Git.</p>
      <p v-if="reloading || reloadNotice" role="status">{{ reloading ? 'Checking Git for an updated authority configuration…' : reloadNotice }}</p>
      <p v-if="error" role="alert">{{ error }}</p>
      <template v-if="snapshot">
        <section class="review" aria-label="Code management">
          <h3>{{ administrator ? 'Code management' : 'Published codes' }}</h3>
          <p v-if="administrator && snapshot.repository && !writable" role="status">Read-only. This Reasoner cannot use the configured Git credential for this repository.</p>
          <div v-if="snapshot.repository && writable && !creatingList && !rename" class="controls">
            <button :disabled="busy" @click="creatingList = true; renamed = ''">New codelist</button>
            <button v-if="catalogs.length" :disabled="busy" @click="beginRename('catalog')">Rename catalog</button>
          </div>
          <form v-if="creatingList" @submit.prevent="createList">
            <label>New codelist namespace <input v-model="newNamespace" required pattern="[a-z][a-z_]*(\.[a-z][a-z_\-]*)*" title="Use lowercase words separated by dots, e.g. taxonomy.species" placeholder="taxonomy.species" :disabled="busy" /></label>
            <div class="controls"><button :disabled="busy">Create codelist</button>
              <button type="button" :disabled="busy" @click="creatingList = false; newNamespace = ''">Cancel</button></div>
          </form>
          <form v-if="rename" @submit.prevent="saveRename">
            <h4>{{ rename.kind === 'catalog' ? 'Rename catalog' : 'Rename ' + rename.original }}</h4>
            <label v-if="rename.kind === 'catalog'">Catalog <select aria-label="Catalog" v-model="rename.original" :disabled="busy" @change="rename.name = rename.original">
              <option v-for="name in catalogs" :key="name" :value="name">{{ name }}</option>
            </select></label>
            <label v-if="rename.kind === 'catalog'">New catalog name <input v-model="rename.name" required maxlength="128"
              pattern="[A-Za-z0-9][A-Za-z0-9_.\-]*" :disabled="busy" /></label>
            <label v-else>New codelist namespace <input v-model="rename.name" required
              pattern="[a-z][a-z_]*(\.[a-z][a-z_\-]*)*" :disabled="busy" /></label>
            <p>{{ rename.kind === 'catalog' ? 'All codelists using this catalog will use its new name.' :
              'Use the new namespace in k.IM. Existing source files keep their current spelling.' }}</p>
            <div class="controls"><button :disabled="busy || !rename.name.trim() || rename.name.trim() === rename.original">Save rename</button>
              <button type="button" :disabled="busy" @click="rename = null">Cancel</button></div>
          </form>
          <p v-if="renamed" role="status">{{ renamed }}</p>
          <label>Codelist <select aria-label="Codelist" v-model="namespace" :disabled="busy || !!rename">
            <option v-for="name in namespaces" :key="name" :value="name">{{ name }}{{ snapshot.policies?.[name]?.entryEditor ? ' · ' + snapshot.policies[name].listId : '' }}</option>
          </select></label>
          <p v-if="!namespaces.length">No codelists are declared for this authority.</p>
          <template v-else>
            <div v-if="snapshot.repository && writable && !creatingList && !rename" class="controls">
              <button :disabled="busy" @click="beginRename('codelist')">Rename codelist</button>
              <button :disabled="busy" @click="deleteList">Delete codelist</button>
            </div>
            <p v-if="policy && snapshot.repository">Catalog <code>{{ policy.listId }}</code></p>
            <p v-if="policy">{{ policy.providerDeclared ? 'Provider-declared codelist' : 'Community codelist' }}:
              {{ policy.acceptsProposals ? 'accepts proposals.' : 'closed to new proposals; administrators can manage codes.' }}</p>
            <p v-if="!snapshot.repository">Accepted community aliases and predefined entries are read-only.</p>
            <table><thead><tr><th>Alias</th><th>Authority code</th><th>Actions</th></tr></thead>
              <tbody><tr v-for="entry in entries" :key="entry.code">
                <td>{{ entry.code }}</td><td><details v-if="entry.value.length > 64"><summary>Show authority code</summary><code>{{ entry.value }}</code></details><template v-else>{{ entry.value }}</template></td>
                <td>
                  <template v-if="editable(entry.code)">
                    <button :disabled="busy" @click="editEntry(entry)">Edit</button>
                    <button :disabled="busy" @click="remove(namespace, entry.code)">Remove</button>
                  </template><span v-else>Read-only</span>
                  <button v-if="policy?.entryEditor" :disabled="busy" @click="command('GET_DEFINITION', { namespace, alias: entry.code })">
                    {{ writable ? 'Edit rule' : 'View rule' }}
                  </button>
                </td>
              </tr></tbody>
            </table>
            <p v-if="!entries.length">No approved aliases yet.</p>
            <form v-if="rule" class="review" @submit.prevent="saveDefinition">
              <h4 ref="editorHeading" tabindex="-1">{{ rule.title }}</h4>
              <fieldset :disabled="busy">
                <ProposalFieldEditor v-model="rule.value" :label="rule.title" :field="rule.field" :locked="!writable"
                  :config="{definitions: rule.field.$defs ?? {}, managed, selectVariants: true, exactNumbers: true}"/>
              </fieldset>
              <div class="controls"><button v-if="writable" :disabled="busy">Save rule</button>
                <button type="button" :disabled="busy" @click="rule = null">{{ writable ? 'Cancel rule edit' : 'Close rule' }}</button></div>
            </form>
            <form v-if="writable" @submit.prevent="saveCode">
              <h4>{{ editing === null ? 'Add code' : 'Edit code' }}</h4>
              <label>Alias <input v-model="codeAlias" required pattern="[A-Z][A-Za-z0-9_]*" :disabled="busy" /></label>
              <label>Authority code <input v-model="identity" required :disabled="busy" /></label>
              <div class="controls">
                <button :disabled="busy">{{ editing === null ? 'Add code' : 'Save changes' }}</button>
                <button v-if="editing !== null" type="button" :disabled="busy" @click="resetEditor">Cancel</button>
              </div>
            </form>
          </template>
        </section>
        <template v-if="administrator">
        <h3>Pending proposals ({{ pending.length }})</h3>
        <table><thead><tr><th>Proposed alias</th><th>Authority code</th><th></th></tr></thead>
          <tbody><tr v-for="proposal in pending" :key="proposal.id">
            <td>{{ proposal.namespace }}:{{ proposal.alias }}</td><td>{{ proposal.identity }}</td>
            <td><button v-if="writable" :disabled="busy" @click="select(proposal)">Review</button></td>
          </tr></tbody>
        </table>
        <form v-if="selected" @submit.prevent="review('ACCEPT')" class="review">
          <h3>{{ selected.namespace }}:{{ selected.alias }} → {{ authority }}:{{ selected.identity }}</h3>
          <label>Approved alias <input v-model="approvedAlias" required pattern="[A-Z][A-Za-z0-9_]*" :disabled="busy" /></label>
          <label>Reason or suggested alternative <textarea v-model="rationale" :disabled="busy" /></label>
          <div class="controls"><button :disabled="busy">Accept</button><button type="button" :disabled="busy" @click="review('REJECT')">Reject</button></div>
        </form>
        <details><summary>Review history</summary><p v-for="proposal in snapshot.proposals" :key="proposal.id">
          {{ proposal.namespace }}:{{ proposal.alias }} — {{ proposal.status }} {{ proposal.approvedAlias }} {{ proposal.message }}
        </p></details>
        </template>
      </template>
  </section>
</template>
<style scoped>
.codelists { min-width: 0; font-size: 16px; line-height: 1.5; }
.list-heading { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 12px; }
.reload-tip { color: var(--klab-muted); }
.list-heading h2 { margin: 0; font: 600 1.5rem/1.3 var(--klab-font); letter-spacing: -.02em; }
.codelists h3 { margin: 24px 0 16px; font-size: 20px; line-height: 1.4; font-weight: 600; }
.codelists h4 { margin: 24px 0 16px; font-size: 16px; line-height: 1.5; font-weight: 600; }
.codelists button { min-height: 44px; max-width: 100%; background: var(--klab-surface); color: var(--klab-ink); cursor: pointer; }
.codelists button:disabled { cursor: default; opacity: .5; }
.codelists table { table-layout: fixed; }
.codelists td, .codelists th { overflow-wrap: anywhere; vertical-align: top; }
@media (max-width: 580px) {
  .codelists td, .codelists th { padding: 8px 6px; }
  .codelists table button { padding: 8px; }
}
.controls { display: flex; gap: 16px; align-items: end; flex-wrap: wrap; }
label { display: grid; gap: 6px; margin: 12px 0; }
input, select, textarea, button { padding: 9px 12px; border-radius: var(--klab-radius); border: 1px solid var(--klab-field-border); }
input, select, textarea { background: var(--klab-surface); color: var(--klab-ink); }
button { cursor: pointer; } button:disabled { opacity: .5; cursor: default; }
table { width: 100%; border-collapse: collapse; } td, th { padding: 10px; text-align: left; border-bottom: 1px solid var(--klab-field-border); }
.review { border: 1px solid var(--klab-field-border); border-radius: var(--klab-radius); padding: 16px; margin-top: 20px; }
.review > h3:first-child { margin-top: 0; }
.review select, .review input { min-width: 0; max-width: 100%; }
[role=alert] { color: var(--klab-danger); }
</style>
