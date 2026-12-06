<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from "vue";
import type { DashboardContext } from "@klab-dashboard/types";
import { documentationMarkdown } from "@klab-dashboard/knowledge/markdown";

const props = defineProps<{ context: DashboardContext; authority: string;
  requestedSearch?: { query: string; providerQuery: string } }>();
interface Match { id: string; label?: string; description?: string; locator?: string; aliases?: string[] }
interface SearchResult {
  status: "OK" | "UNSUPPORTED" | "UNAVAILABLE" | "FAILED";
  matches: Match[];
  total: number;
  nextOffset: number;
  notifications?: { message?: string }[];
}
const query = ref(""), filter = ref("");
const submitted = ref({ query: "", filter: "" }), offset = ref(0);
const result = ref<SearchResult>(), error = ref(""), loading = ref(false);
const limit = 20;
let activeRequest: AbortController | undefined;
const statusMessage = {
  UNSUPPORTED: "This authority does not support this search.",
  UNAVAILABLE: "This authority is unavailable.",
  FAILED: "The authority search failed.",
};

async function search(start = 0, terms = { query: query.value.trim(), filter: filter.value.trim() }) {
  if (!terms.query) return;
  activeRequest?.abort();
  const request = activeRequest = new AbortController();
  loading.value = true;
  error.value = "";
  result.value = undefined;
  submitted.value = terms;
  offset.value = start;
  try {
    const response = await props.context.api.request<SearchResult>("api/v1/authority/search", {
      method: "POST", signal: request.signal, headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ authority: props.authority,
        query: terms.query === props.requestedSearch?.query ? props.requestedSearch.providerQuery : terms.query,
        filter: terms.filter || null, offset: start, limit }),
    });
    if (request.signal.aborted) return;
    if (response.status === "OK") result.value = response;
    else error.value = response.notifications?.find(notice => notice.message)?.message || statusMessage[response.status];
  } catch (cause) {
    if (!request.signal.aborted) error.value = cause instanceof Error ? cause.message : String(cause);
  } finally {
    if (!request.signal.aborted) loading.value = false;
  }
}
watch(() => props.requestedSearch, request => {
  if (!request) return;
  query.value = request.query;
  filter.value = "";
  void search();
}, { immediate: true });
onBeforeUnmount(() => activeRequest?.abort());
</script>
<template>
  <section class="search">
    <h2>Search</h2>
    <form @submit.prevent="search()">
      <label>Search identities
        <input v-model="query" type="search" maxlength="256" placeholder="Name, code or alias" required />
      </label>
      <label>Filter (optional)
        <input v-model="filter" maxlength="128" placeholder="Namespace or search subdivision" />
      </label>
      <button type="submit" :disabled="!query.trim()">Search</button>
    </form>
    <p v-if="loading" role="status">Searching {{ authority }}…</p>
    <p v-else-if="error" role="alert">{{ error }}</p>
    <template v-else-if="result">
      <p v-if="!result.matches.length" role="status">No identities match “{{ submitted.query }}” in {{ authority }}.</p>
      <template v-else>
        <p role="status">{{ offset + 1 }}–{{ offset + result.matches.length }} of {{ result.total }} matches for “{{ submitted.query }}”</p>
        <ul class="matches">
          <li v-for="match in result.matches" :key="match.id">
            <strong>{{ match.label || match.id }}</strong>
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
input, button { min-height: 44px; min-width: 0; border: 1px solid var(--klab-field-border); border-radius: var(--klab-radius);
  padding: .5rem .75rem; color: var(--klab-ink); background: var(--klab-surface); font: inherit; }
button { cursor: pointer; } form button { background: var(--klab-action); border-color: var(--klab-action); color: var(--klab-action-ink); }
button:disabled { cursor: default; opacity: .6; }
.matches { list-style: none; padding: 0; }
.matches li { border-top: 1px solid var(--klab-border); padding: .8rem 0; overflow-wrap: anywhere; }
.matches :deep(p) { margin: .35rem 0; }
.matches li > code, .matches small { display: block; color: var(--klab-muted); }
.matches summary { cursor: pointer; color: var(--klab-action); }
.search > [role=status], .search > [role=alert] { margin: 1rem 0; }
[role=alert] { color: var(--klab-danger); }
</style>
