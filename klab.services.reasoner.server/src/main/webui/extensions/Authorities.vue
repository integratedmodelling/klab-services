<script setup lang="ts">
import { computed, onErrorCaptured, ref, useId, watch } from "vue";
import type { DashboardContext } from "@klab-dashboard/types";
import { resolveExtension } from "@klab-dashboard/services/extensions";
import AuthorityCodelists from "./AuthorityCodelists.vue";
import AuthoritySearch from "../authorities/AuthoritySearch.vue";
import AuthorityTabs from "../authorities/AuthorityTabs.vue";
import { authorityTabs } from "../authorities/authorityCatalog";

const props = defineProps<{ context: DashboardContext }>();
const authorities = computed(() => authorityTabs(props.context.capabilities));
const selected = ref(""), page = ref("codelists"), initialQuery = ref(""), toolError = ref(false);
const providerQuery = ref<string>();
const authority = computed(() => authorities.value.find(tab => tab.id === selected.value));
const tools = computed(() => (props.context.config.authorityPages ?? [])
  .filter(item => item.providerUrn === authority.value?.provider?.urn));
const pages = computed(() => [
  { id: "codelists", title: "Codelists" },
  ...(authority.value?.provider?.searchable ? [{ id: "search", title: "Search" }] : []),
  ...tools.value.map(item => ({ id: item.name, title: item.title })),
]);
const tool = computed(() => tools.value.find(item => item.name === page.value));
const implementation = computed(() => tool.value && resolveExtension(tool.value.component, props.context.config));
const authorityPanel = useId(), pagePanel = useId();
const bindingKey = computed(() => JSON.stringify([selected.value, authority.value?.binding?.sourceHash,
  props.context.capabilities?.worldviewId, props.context.capabilities?.permissions]));

function selectAuthority(id: string) {
  if (id === selected.value) return;
  selected.value = id;
  selectPage("codelists");
}
function selectPage(id: string) {
  page.value = id;
  initialQuery.value = "";
  providerQuery.value = undefined;
  toolError.value = false;
}
function openSearch(query: string, publishedName?: string) {
  if (!authority.value?.binding || !authority.value.provider?.searchable || typeof query !== "string") return;
  selectPage("search");
  providerQuery.value = query.trim().slice(0, 256);
  initialQuery.value = typeof publishedName === "string" ? publishedName.trim().slice(0, 256) : providerQuery.value;
}
watch(authorities, tabs => {
  if (!tabs.some(tab => tab.id === selected.value)) selectAuthority(tabs[0]?.id ?? "");
}, { immediate: true });
watch(pages, available => {
  if (!available.some(tab => tab.id === page.value)) selectPage("codelists");
});
onErrorCaptured(() => {
  if (tool.value) { toolError.value = true; return false; }
});
</script>
<template>
  <section class="authorities">
    <p v-if="!context.capabilities" role="status">Loading authorities…</p>
    <p v-else-if="!authority" role="status">No authorities are available on this Reasoner.</p>
    <template v-else>
      <AuthorityTabs :panel="authorityPanel" label="Authorities" :tabs="authorities" :selected="selected" @select="selectAuthority" />
      <section :id="authorityPanel" role="tabpanel" :aria-labelledby="authorityPanel + '-' + selected">
        <p v-if="authority.binding?.rootIdentity" class="binding"><span>Root identity</span> <code>{{ authority.binding.rootIdentity }}</code></p>
        <p v-else-if="!authority.binding" class="binding">This provider is installed. Configure a worldview binding to search its identities and manage codelists.</p>
        <AuthorityTabs :panel="pagePanel" :label="authority.title + ' pages'" :tabs="pages" :selected="page" @select="selectPage" />
        <div :id="pagePanel" role="tabpanel" :aria-labelledby="pagePanel + '-' + page" class="page-body" tabindex="0" :key="bindingKey">
          <AuthorityCodelists v-if="page === 'codelists' && authority.binding" :context="context" :authority="authority.binding.localId" />
          <AuthoritySearch v-else-if="page === 'search' && authority.binding" :context="context" :authority="authority.binding.localId"
            :initial-query="initialQuery" :provider-query="providerQuery" />
          <template v-else-if="tool">
            <p v-if="toolError || !implementation" role="alert">{{ tool.title }} could not be loaded.</p>
            <component v-else :is="implementation" :key="tool.name" :context="context" :provider="authority.provider"
              :binding="authority.binding" @search="openSearch" />
          </template>
          <p v-else role="status">{{ page === 'search' ? 'Search' : 'Codelists' }} requires a worldview binding.</p>
        </div>
      </section>
    </template>
  </section>
</template>
<style scoped>
.authorities { color: var(--klab-ink); background: var(--klab-surface); border: 1px solid var(--klab-border);
  border-radius: var(--klab-radius); padding: clamp(12px, 2.5vw, 32px); min-width: 0; line-height: 1.5; }
.authorities > .tabs { font-size: 1.05rem; }
.binding { display: flex; flex-wrap: wrap; gap: .5rem; margin: 1.2rem 0 .6rem; color: var(--klab-muted); }
.binding code { color: var(--klab-ink); overflow-wrap: anywhere; }
.page-body { padding-top: 1.5rem; min-width: 0; }
.authorities :deep(:focus-visible) { outline: 2px solid var(--klab-action); outline-offset: 2px; }
.authorities [role=alert] { color: var(--klab-danger); }
</style>
