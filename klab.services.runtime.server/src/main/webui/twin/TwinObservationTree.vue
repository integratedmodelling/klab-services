<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import type { DashboardContext } from "@klab-dashboard/types";

interface ObservationRow {
  id: string;
  parentId?: string | null;
  name: string;
  kind: "cohort" | "observation";
}

const props = defineProps<{
  api: DashboardContext["api"];
  path: string;
  focus: string | null;
  displayed: ReadonlySet<string>;
  revision: number;
}>();
const emit = defineEmits<{ focus: [string | null]; display: [string, boolean]; inspect: [ObservationRow] }>();
const branches = ref<Record<string, ObservationRow[]>>({});
const expanded = ref(new Set<string>());
const query = ref("");
const matches = ref<ObservationRow[]>([]);
const busy = ref(false);
const error = ref("");
const limited = ref(false);
const requests = new Set<AbortController>();
const pending = new Set<string>();
let searchRequest: AbortController | undefined;
let searchTimer: ReturnType<typeof setTimeout>;

const rows = computed(() => {
  if (query.value.trim()) return matches.value.map((row) => ({ row, depth: 0 }));
  const visible: { row: ObservationRow; depth: number }[] = [];
  function append(parent: string, depth: number, ancestors: ReadonlySet<string>) {
    for (const row of branches.value[parent] || []) {
      if (ancestors.has(row.id)) continue;
      visible.push({ row, depth });
      if (expanded.value.has(row.id)) append(row.id, depth + 1, new Set([...ancestors, row.id]));
    }
  }
  append("root", 0, new Set());
  return visible;
});

function abortBranches() {
  requests.forEach((request) => request.abort());
  requests.clear();
  pending.clear();
}

async function loadBranch(parent = "root") {
  if (pending.has(parent)) return;
  const request = new AbortController();
  pending.add(parent);
  requests.add(request);
  if (parent === "root") busy.value = true;
  error.value = "";
  try {
    const parameters = parent === "root" ? "" : `?parent=${encodeURIComponent(parent)}`;
    const children = await props.api.request<ObservationRow[]>(props.path + parameters, { signal: request.signal });
    if (!request.signal.aborted) {
      limited.value ||= children.length > 2000;
      branches.value[parent] = children.slice(0, 2000);
    }
  } catch {
    if (!request.signal.aborted) error.value = "Could not load observations. Try opening the tree again.";
  } finally {
    if (requests.delete(request)) {
      pending.delete(parent);
      if (parent === "root") busy.value = false;
    }
  }
}

function toggle(row: ObservationRow) {
  if (expanded.value.delete(row.id)) return;
  expanded.value.add(row.id);
  if (!branches.value[row.id]) void loadBranch(row.id);
}

function scheduleSearch() {
  clearTimeout(searchTimer);
  searchRequest?.abort();
  const text = query.value.trim();
  matches.value = [];
  error.value = "";
  if (!text) {
    busy.value = pending.has("root");
    return;
  }
  busy.value = true;
  searchTimer = setTimeout(async () => {
    const request = searchRequest = new AbortController();
    try {
      const result = await props.api.request<ObservationRow[]>(
        `${props.path}?q=${encodeURIComponent(text)}`, { signal: request.signal },
      );
      if (!request.signal.aborted) matches.value = result;
    } catch {
      if (!request.signal.aborted) error.value = "Could not search observations.";
    } finally {
      if (!request.signal.aborted) busy.value = false;
    }
  }, 300);
}

watch(() => [props.path, props.revision], () => {
  abortBranches();
  branches.value = {};
  expanded.value.clear();
  limited.value = false;
  void loadBranch();
  if (query.value.trim()) scheduleSearch();
}, { immediate: true });
watch(query, scheduleSearch);
onBeforeUnmount(() => {
  abortBranches();
  searchRequest?.abort();
  clearTimeout(searchTimer);
});
</script>

<template>
  <input v-model="query" class="tree-search" type="search" aria-label="Search observations" placeholder="Search observations" />
  <button v-if="!query.trim()" class="tree-focus" type="button" :aria-pressed="focus === null" @click="emit('focus', null)">
    <q-icon name="account_tree" /> Context root
  </button>
  <p v-if="error" role="alert">{{ error }}</p>
  <p v-else-if="busy && !rows.length" role="status">Loading observations…</p>
  <p v-else-if="!rows.length">{{ query.trim() ? "No matching observations." : "No observations yet." }}</p>
  <p v-if="limited || matches.length > 100">Too many results to show. Refine your search.</p>
  <ul class="observations">
    <li v-for="({ row, depth }, index) in rows" :key="`${row.id}:${index}`"
      :style="{ paddingInlineStart: `${Math.min(depth, 8) * 12}px` }">
      <button v-if="!query.trim()" class="disclosure" type="button" :aria-expanded="expanded.has(row.id)"
        :aria-label="`Children of ${row.name}`" @click="toggle(row)">
        <q-icon :name="expanded.has(row.id) ? 'expand_more' : 'chevron_right'" />
      </button>
      <input v-if="row.kind === 'observation'" type="checkbox" :checked="displayed.has(row.id)"
        :aria-label="`Show ${row.name} on the map`" @change="emit('display', row.id, ($event.target as HTMLInputElement).checked)" />
      <button v-if="row.kind === 'observation'" class="tree-focus" type="button" :aria-pressed="focus === row.id"
        :title="row.name" @click="emit('focus', row.id)" @dblclick="emit('inspect', row)">{{ row.name }}</button>
      <span v-else class="cohort-label" :title="row.name" @dblclick="emit('inspect', row)"><q-icon name="folder_open" /> {{ row.name }}</span>
      <q-btn class="row-inspect" flat round dense size="sm" icon="info_outline" :aria-label="`Details for ${row.name}`"
        @click="emit('inspect', row)" />
    </li>
  </ul>
</template>

<style scoped>
.tree-search { width: 100%; margin-bottom: 8px; border: 1px solid var(--klab-border); border-radius: 6px; padding: 7px 9px; color: inherit; background: var(--klab-surface); font: inherit; }
.observations { list-style: none; margin: 0; padding: 0; }
.observations li { display: flex; align-items: center; gap: 4px; }
.tree-focus, .disclosure { color: inherit; border: 0; background: transparent; font: inherit; cursor: pointer; min-height: 30px; border-radius: 4px; }
.tree-focus { text-align: left; padding-inline: 6px; }
.tree-focus, .cohort-label { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.tree-focus:hover, .disclosure:hover, .tree-focus[aria-pressed="true"] { background: color-mix(in srgb, var(--q-primary) 13%, transparent); }
.disclosure { flex: none; width: 26px; }
.row-inspect { flex: none; margin-inline-start: auto; }
.observations input { accent-color: var(--klab-action); }
.tree-search:focus-visible, .observations button:focus-visible, .tree-focus:focus-visible {
  outline: 2px solid var(--klab-action); outline-offset: -2px;
}
</style>
