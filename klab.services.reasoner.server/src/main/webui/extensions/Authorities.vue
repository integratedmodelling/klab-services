<script setup lang="ts">
import { computed, onActivated, onDeactivated, ref, useId, watch } from "vue";
import type { DashboardContext } from "@klab-dashboard/types";
import AuthorityTabs from "../authorities/AuthorityTabs.vue";
import AuthorityWorkspace from "../authorities/AuthorityWorkspace.vue";
import { authorityTabs } from "../authorities/authorityCatalog";

const props = defineProps<{ context: DashboardContext }>();
const authorities = computed(() => authorityTabs(props.context.capabilities));
const selected = ref(""), authorityPanel = useId();
const visible = ref(true);
onActivated(() => { visible.value = true; });
onDeactivated(() => { visible.value = false; });
const authority = computed(() => authorities.value.find(tab => tab.id === selected.value));
const retentionScope = computed(() => {
  const grants = props.context.capabilities?.permissions;
  return JSON.stringify([
    props.context.auth.username, props.context.capabilities?.worldviewId, props.context.capabilities?.semanticSessionId,
    Array.isArray(grants) ? [...grants].sort() : [],
    authorities.value.map(({ id, binding, provider }) => [
      id, binding?.sourceHash, binding?.rootIdentity, binding?.componentUrn, provider?.urn, provider?.searchable,
    ]),
    (props.context.config.authorityPages ?? []).map(({ name, component, providerUrn }) => [
      name, component, providerUrn, props.context.config.modules?.[component],
    ]),
  ]);
});
watch(authorities, tabs => {
  if (!tabs.some(tab => tab.id === selected.value)) selected.value = tabs[0]?.id ?? "";
}, { immediate: true });
</script>
<template>
  <section class="authorities">
    <p v-if="!context.capabilities" role="status">Loading authorities…</p>
    <p v-else-if="!authority" role="status">No authorities are available on this Reasoner.</p>
    <template v-else>
      <AuthorityTabs :panel="authorityPanel" label="Authorities" :tabs="authorities" :selected="selected" @select="selected = $event" />
      <section :id="authorityPanel" role="tabpanel" :aria-labelledby="authorityPanel + '-' + selected">
        <KeepAlive :key="retentionScope">
          <AuthorityWorkspace v-if="visible" :key="selected" :authority="authority" :context="context" />
        </KeepAlive>
      </section>
    </template>
  </section>
</template>
<style scoped>
.authorities { color: var(--klab-ink); background: var(--klab-surface); border: 1px solid var(--klab-border);
  border-radius: var(--klab-radius); padding: clamp(12px, 2.5vw, 32px); min-width: 0; line-height: 1.5; }
.authorities > .tabs { font-size: 1.05rem; }
.authorities :deep(:focus-visible) { outline: 2px solid var(--klab-action); outline-offset: -2px; }
.authorities :deep([role=alert]) { color: var(--klab-danger); }
</style>
