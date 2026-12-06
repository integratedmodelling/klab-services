<script setup lang="ts">
import { computed, ref, useId, watch } from "vue";
import type { DashboardContext } from "@klab-dashboard/types";
import AuthorityCodelists from "../extensions/AuthorityCodelists.vue";
import AuthoritySearch from "./AuthoritySearch.vue";
import AuthorityTabs from "./AuthorityTabs.vue";
import AuthorityTool from "./AuthorityTool.vue";
import type { AuthorityTab } from "./authorityCatalog";

const props = defineProps<{ context: DashboardContext; authority: AuthorityTab }>();
const page = ref("codelists"), pagePanel = useId();
const requestedSearch = ref<{ query: string; providerQuery: string }>();
const tools = computed(() => (props.context.config.authorityPages ?? [])
  .filter(item => item.providerUrn === props.authority.provider?.urn));
const pages = computed(() => [
  { id: "codelists", title: "Codelists" },
  ...(props.authority.provider?.searchable ? [{ id: "search", title: "Search" }] : []),
  ...tools.value.map(item => ({ id: item.name, title: item.title })),
]);
const tool = computed(() => tools.value.find(item => item.name === page.value));

function openSearch(query: string, publishedName?: string) {
  if (!props.authority.binding || !props.authority.provider?.searchable || typeof query !== "string") return;
  const providerQuery = query.trim().slice(0, 256);
  requestedSearch.value = {
    query: typeof publishedName === "string" ? publishedName.trim().slice(0, 256) : providerQuery,
    providerQuery,
  };
  page.value = "search";
}
watch(pages, available => {
  if (!available.some(tab => tab.id === page.value)) page.value = "codelists";
});
</script>

<template>
  <p v-if="authority.binding?.rootIdentity" class="binding"><span>Root identity</span> <code>{{ authority.binding.rootIdentity }}</code></p>
  <p v-else-if="!authority.binding" class="binding">This provider is installed. Configure a worldview binding to search its identities and manage codelists.</p>
  <AuthorityTabs :panel="pagePanel" :label="authority.title + ' pages'" :tabs="pages" :selected="page" @select="page = $event" />
  <div :id="pagePanel" role="tabpanel" :aria-labelledby="pagePanel + '-' + page" class="page-body" tabindex="0">
    <KeepAlive>
      <AuthorityCodelists v-if="page === 'codelists' && authority.binding" :context="context" :authority="authority.binding.localId" />
      <AuthoritySearch v-else-if="page === 'search' && authority.binding" :context="context" :authority="authority.binding.localId"
        :requested-search="requestedSearch" />
      <AuthorityTool v-else-if="tool" :key="tool.name" :tool="tool" :context="context" :provider="authority.provider"
        :binding="authority.binding" @search="openSearch" />
      <p v-else role="status">{{ page === 'search' ? 'Search' : 'Codelists' }} requires a worldview binding.</p>
    </KeepAlive>
  </div>
</template>

<style scoped>
.binding { display: flex; flex-wrap: wrap; gap: .5rem; margin: 1.2rem 0 .6rem; color: var(--klab-muted); }
.binding code { color: var(--klab-ink); overflow-wrap: anywhere; }
.page-body { padding-top: 1.5rem; min-width: 0; }
</style>
