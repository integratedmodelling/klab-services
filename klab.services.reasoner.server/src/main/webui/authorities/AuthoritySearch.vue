<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import type { DashboardContext } from "@klab-dashboard/types";
import { documentationMarkdown } from "@klab-dashboard/knowledge/markdown";

const props = defineProps<{ context: DashboardContext; authority: string;
  requestedCatalog?: { id: string; name: string } }>();
interface Match { id: string; label?: string; description?: string; locator?: string; aliases?: string[] }
interface SearchResult {
  status: "OK" | "UNSUPPORTED" | "UNAVAILABLE" | "FAILED";
  matches: Match[];
  total: number;
  nextOffset: number;
  catalogs?: Record<string, string>;
  codelists?: string[];
  memberships?: Record<string, string[]>;
  notifications?: { message?: string }[];
}
const query = ref(""), scope = ref("");
const catalogs = ref<Record<string, string>>({}), codelists = ref<string[]>([]);
const scopeError = ref("");
const catalogOptions = computed(() => Object.entries(catalogs.value)
  .sort((left, right) => left[1].localeCompare(right[1])));
const submitted = ref({ query: "", scope: "" }), offset = ref(0);
const result = ref<SearchResult>(), error = ref(""), loading = ref(false);
const limit = 20;
let activeRequest: AbortController | undefined;
let scopeRequest: AbortController | undefined;
const statusMessage = {
  UNSUPPORTED: "This authority does not support this search.",
  UNAVAILABLE: "This authority is unavailable.",
  FAILED: "The authority search failed.",
};

function requestPage(terms: { query: string; scope: string }, offset: number, signal: AbortSignal) {
  return props.context.api.request<SearchResult>("api/v1/authority/search", {
    method: "POST", signal, headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ authority: props.authority, query: terms.query,
      catalog: terms.scope.startsWith("catalog:") ? terms.scope.slice("catalog:".length) : null,
      filter: terms.scope.startsWith("codelist:") ? terms.scope.slice("codelist:".length) : null,
      includeCodelists: true, offset, limit }),
  });
}
function setScopes(response: SearchResult) {
  catalogs.value = response.catalogs ?? {};
  codelists.value = response.codelists ?? [];
  scopeError.value = "";
}
async function loadScopes() {
  scopeRequest?.abort();
  const request = scopeRequest = new AbortController();
  try {
    const response = await requestPage({ query: "", scope: "" }, 0, request.signal);
    if (request.signal.aborted) return;
    if (response.status !== "OK") throw new Error(statusMessage[response.status]);
    setScopes(response);
    if (scope.value && ![...Object.keys(catalogs.value).map(id => "catalog:" + id),
      ...codelists.value.map(name => "codelist:" + name)].includes(scope.value)) scope.value = "";
  } catch {
    if (!request.signal.aborted) scopeError.value = "Could not load catalogs and codelists.";
  }
}
const resultScope = computed(() => {
  const selected = submitted.value.scope;
  if (selected.startsWith("catalog:")) {
    const id = selected.slice("catalog:".length);
    return catalogs.value[id] ?? id;
  }
  return selected.slice("codelist:".length);
});
const resultContext = computed(() => submitted.value.query ? ` for “${submitted.value.query}”`
  : resultScope.value ? ` in ${resultScope.value}` : "");
const emptyMessage = computed(() => submitted.value.query
  ? `No identities match “${submitted.value.query}” in ${resultScope.value || props.authority}.`
  : `No identities in ${resultScope.value}.`);

async function search(start = 0, terms = { query: query.value.trim(), scope: scope.value }) {
  if (!terms.query && !terms.scope) return;
  activeRequest?.abort();
  const request = activeRequest = new AbortController();
  loading.value = true;
  error.value = "";
  result.value = undefined;
  submitted.value = terms;
  offset.value = start;
  try {
    const response = await requestPage(terms, start, request.signal);
    if (request.signal.aborted) return;
    if (response.status === "OK") {
      scopeRequest?.abort();
      setScopes(response);
      result.value = response;
    }
    else error.value = response.notifications?.find(notice => notice.message)?.message || statusMessage[response.status];
  } catch (cause) {
    if (!request.signal.aborted) error.value = cause instanceof Error ? cause.message : String(cause);
  } finally {
    if (!request.signal.aborted) loading.value = false;
  }
}
watch(() => props.requestedCatalog, request => {
  if (!request) {
    void loadScopes();
    return;
  }
  query.value = "";
  catalogs.value = { ...catalogs.value, [request.id]: request.name };
  scope.value = "catalog:" + request.id;
  void search();
}, { immediate: true });
function refreshScopes(event: Event) {
  if ((event as CustomEvent<{ authority: string }>).detail?.authority === props.authority) void loadScopes();
}
onMounted(() => window.addEventListener("klab-authority-definitions", refreshScopes));
onBeforeUnmount(() => {
  activeRequest?.abort();
  scopeRequest?.abort();
  window.removeEventListener("klab-authority-definitions", refreshScopes);
});
</script>
<template>
  <section class="search">
    <h2>Search</h2>
    <form @submit.prevent="search()">
      <label>Search identities
        <input v-model="query" type="search" maxlength="256" placeholder="Name, code or alias" :required="!scope" />
      </label>
      <label>Catalog or codelist
        <select v-model="scope">
          <option value="">All codes</option>
          <optgroup v-if="catalogOptions.length" label="Catalogs">
            <option v-for="[id, name] in catalogOptions" :key="id" :value="'catalog:' + id">{{ name }}</option>
          </optgroup>
          <optgroup v-if="codelists.length" label="Codelists">
            <option v-for="name in codelists" :key="name" :value="'codelist:' + name">{{ name }}</option>
          </optgroup>
        </select>
      </label>
      <button type="submit" :disabled="!query.trim() && !scope">Search</button>
    </form>
    <p v-if="scopeError" role="status">{{ scopeError }} <button type="button" @click="loadScopes">Retry</button></p>
    <p v-if="loading" role="status">Searching {{ authority }}…</p>
    <p v-else-if="error" role="alert">{{ error }}</p>
    <template v-else-if="result">
      <p v-if="!result.matches.length" role="status">{{ emptyMessage }}</p>
      <template v-else>
        <p role="status">{{ offset + 1 }}–{{ offset + result.matches.length }} of {{ result.total }} matches{{ resultContext }}</p>
        <ul class="matches">
          <li v-for="match in result.matches" :key="match.id">
            <div class="match-heading">
              <strong>{{ match.label || match.id }}</strong>
              <div v-if="result.memberships?.[match.id]?.length" class="match-codelists" role="group" aria-label="Catalog and codelist membership">
                <span v-for="name in result.memberships[match.id]" :key="name" class="codelist-chip">{{ name }}</span>
              </div>
            </div>
            <small v-if="match.aliases?.length">Aliases · {{ match.aliases.join(', ') }}</small>
            <details v-if="match.description && (match.description.length > 240 || match.description.includes('\n\n'))">
              <summary>Description</summary>
              <div class="concept-documentation" v-html="documentationMarkdown(match.description)" />
            </details>
            <div v-else-if="match.description" class="concept-documentation" v-html="documentationMarkdown(match.description)" />
            <details v-if="(match.locator || match.id).length > 80"><summary>Show identity code</summary><code>{{ match.locator || match.id }}</code></details>
            <code v-else>{{ match.locator || match.id }}</code>
          </li>
        </ul>
        <nav v-if="offset || result.nextOffset >= 0" aria-label="Search result pages">
          <button :disabled="offset === 0" @click="search(Math.max(0, offset - limit), submitted)">Previous</button>
          <button :disabled="result.nextOffset < 0" @click="search(result.nextOffset, submitted)">Next</button>
        </nav>
      </template>
    </template>
  </section>
</template>
<style scoped>
h2 { margin: 0 0 1rem; font: 600 1.5rem/1.3 var(--klab-font); letter-spacing: -.02em; }
form, nav { display: flex; flex-wrap: wrap; align-items: end; gap: .75rem; }
label { display: grid; flex: 1 1 13rem; min-width: 0; gap: .35rem; }
input, select, button { min-height: 44px; min-width: 0; border: 1px solid var(--klab-field-border); border-radius: var(--klab-radius);
  padding: .5rem .75rem; color: var(--klab-ink); background: var(--klab-surface); font: inherit; }
button { cursor: pointer; } form button { background: var(--klab-action); border-color: var(--klab-action); color: var(--klab-action-ink); }
button:disabled { cursor: default; opacity: .6; }
.matches { list-style: none; padding: 0; }
.matches li { border-top: 1px solid var(--klab-border); padding: .8rem 0; overflow-wrap: anywhere; }
.match-heading { display: flex; flex-wrap: wrap; align-items: baseline; justify-content: space-between; gap: .35rem 1rem; }
.match-codelists { display: flex; justify-content: flex-end; flex-wrap: wrap; gap: .3rem; margin-inline-start: auto; min-width: 0; }
.codelist-chip { color: var(--klab-ink); background: var(--klab-surface-alt); border: 1px solid var(--klab-border);
  border-radius: 1rem; padding: .1rem .55rem; font-size: .85rem; max-width: 100%; }
.matches :deep(p) { margin: .35rem 0; }
.matches :deep(pre) { white-space: pre-wrap; overflow-wrap: anywhere; }
.matches li > code, .matches small { display: block; color: var(--klab-muted); }
.matches summary { cursor: pointer; color: var(--klab-action); }
.search > [role=status], .search > [role=alert] { margin: 1rem 0; }
[role=alert] { color: var(--klab-danger); }
</style>
