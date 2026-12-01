<script setup lang="ts">
import { computed, nextTick, ref, watch } from "vue";
import type { DashboardContext } from "@klab-dashboard/types";
import ProposalFieldEditor from "@klab-dashboard/workspaces/ProposalFieldEditor.vue";
import type { ProposalField } from "@klab-dashboard/workspaces/proposal-schema";
import { readRule, writeRule } from "@klab-dashboard/workspaces/rule-numbers";
const props = defineProps<{ context: DashboardContext }>();
interface Proposal { id: string; namespace: string; alias: string; identity: string; status: string; approvedAlias?: string; message?: string }
interface Snapshot { revision: number; proposals: Proposal[]; codelists: Record<string, { entries: { code: string; value: string }[] }>;
  editor?: { title: string; schema: string; value: string };
  repository?: { revision: string; writable: boolean };
  policies?: Record<string, { listId: string; providerDeclared: boolean; acceptsProposals: boolean; entryEditor?: boolean }> }
const authority = ref(""), snapshot = ref<Snapshot | null>(null), busy = ref(false), error = ref("");
const selected = ref<Proposal | null>(null), approvedAlias = ref(""), rationale = ref("");
const administrator = computed(() => Array.isArray(props.context.capabilities?.permissions)
  && props.context.capabilities.permissions.includes("ADMINISTER"));
const authorities = computed(() => {
  const bindings = props.context.capabilities?.authorityBindings;
  return Array.isArray(bindings) ? [...new Set(bindings.map(b => b.localId as string))].sort() : [];
});
const namespace = ref(""), editing = ref<string | null>(null), codeAlias = ref(""), identity = ref("");
const creatingList = ref(false), newNamespace = ref("");
const rule = ref<{ alias: string; title: string; revision: number; field: ProposalField & { $defs?: Record<string,ProposalField> }; value: unknown } | null>(null);
const managed = new Set<string>();
const editorHeading = ref<HTMLElement | null>(null);
const writable = computed(() => administrator.value && (snapshot.value?.repository?.writable ?? true));
const namespaces = computed(() => Object.keys(snapshot.value?.codelists || {}).sort());
const entries = computed(() => snapshot.value?.codelists[namespace.value]?.entries || []);
const policy = computed(() => snapshot.value?.policies?.[namespace.value]);
function editable(alias: string) {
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
watch(authorities, names => {
  if (!names.includes(authority.value)) { authority.value = names[0] || ""; snapshot.value = null; }
}, { immediate: true });
watch(namespace, resetEditor);
const pending = computed(() => snapshot.value?.proposals.filter(p => p.status === "PENDING") || []);
async function command(operation: string, values: Record<string, unknown> = {}) {
  if (busy.value || !authority.value) return false;
  busy.value = true; error.value = "";
  try {
    const response = await props.context.api.request<Snapshot>("api/v1/authority/codelists", {
      method: "POST", includeProblemDetail: true, headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ operation, authority: authority.value, expectedRevision: snapshot.value?.revision || 0, ...values })
    });
    if (operation === "GET_DEFINITION") {
      if (!response.editor) throw new Error("The authority did not return an entry editor");
      rule.value = { alias: String(values.alias), revision: response.revision, title: response.editor.title,
        field: JSON.parse(response.editor.schema), value: readRule(response.editor.value) };
      await nextTick(); editorHeading.value?.focus();
      return true;
    }
    snapshot.value = response;
    rule.value = null;
    selected.value = null;
    if (!namespaces.value.includes(namespace.value)) namespace.value = namespaces.value[0] || "";
    return true;
  } catch (cause) {
    const message = cause instanceof Error ? cause.message : String(cause);
    error.value = message.startsWith("409") ? `${message}. Refresh to see the published revision.` : message;
    return false;
  }
  finally { busy.value = false; }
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
watch(authority, () => {
  snapshot.value = null; selected.value = null; creatingList.value = false; newNamespace.value = "";
  resetEditor();
  if (administrator.value && authority.value) void command("LIST");
}, { immediate: true });
</script>
<template>
  <section class="codelists">
    <h2>Authority codelists</h2>
    <p v-if="!administrator">Administrator permission is required to review proposals.</p>
    <template v-else>
      <form @submit.prevent="command('LIST')" class="controls">
        <label>Authority <select aria-label="Authority" v-model="authority" :disabled="busy" required>
          <option v-for="name in authorities" :key="name" :value="name">{{ name }}</option>
        </select></label>
        <button :disabled="busy || !authority">{{ busy ? 'Loading…' : 'Refresh' }}</button>
      </form>
      <p v-if="!authorities.length">No authorities are configured in this worldview.</p>
      <p v-if="error" role="alert">{{ error }}</p>
      <template v-if="snapshot">
        <section class="review" aria-label="Code management">
          <h3>Code management</h3>
          <p v-if="snapshot.repository && !writable" role="status">Read-only. This Reasoner cannot use the configured Git credential for this repository.</p>
          <button v-if="snapshot.repository && writable && !creatingList" :disabled="busy" @click="creatingList = true">New codelist</button>
          <form v-if="creatingList" @submit.prevent="createList">
            <label>New codelist namespace <input v-model="newNamespace" required pattern="[a-z][a-z_]*(\.[a-z][a-z_\-]*)*" title="Use lowercase words separated by dots, e.g. taxonomy.species" placeholder="taxonomy.species" :disabled="busy" /></label>
            <div class="controls"><button :disabled="busy">Create codelist</button>
              <button type="button" :disabled="busy" @click="creatingList = false; newNamespace = ''">Cancel</button></div>
          </form>
          <label>Codelist <select aria-label="Codelist" v-model="namespace" :disabled="busy">
            <option v-for="name in namespaces" :key="name" :value="name">{{ name }}{{ snapshot.policies?.[name]?.entryEditor ? ' · ' + snapshot.policies[name].listId : '' }}</option>
          </select></label>
          <p v-if="!namespaces.length">No codelists are declared for this authority.</p>
          <template v-else>
            <button v-if="snapshot.repository && writable" :disabled="busy" @click="deleteList">Delete codelist</button>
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
.codelists { padding: 24px; max-width: 1100px; margin: auto; min-width: 0; font-size: 16px; line-height: 1.5; }
.codelists h2 { margin: 0 0 24px; font-size: 24px; line-height: 1.3; font-weight: 600; }
.codelists h3 { margin: 24px 0 16px; font-size: 20px; line-height: 1.4; font-weight: 600; }
.codelists h4 { margin: 24px 0 16px; font-size: 16px; line-height: 1.5; font-weight: 600; }
.codelists button { min-height: 44px; max-width: 100%; background: var(--klab-surface); color: var(--klab-ink); cursor: pointer; }
.codelists button:disabled { cursor: default; opacity: .5; }
.codelists table { table-layout: fixed; }
.codelists td, .codelists th { overflow-wrap: anywhere; vertical-align: top; }
@media (max-width: 580px) {
  .codelists { padding: 16px; }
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
[role=alert] { color: var(--klab-danger); }
</style>
