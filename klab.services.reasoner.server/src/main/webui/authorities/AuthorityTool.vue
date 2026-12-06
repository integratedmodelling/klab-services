<script setup lang="ts">
import { computed, onErrorCaptured, ref } from "vue";
import type { AuthorityPage, DashboardAuthorityBinding, DashboardAuthorityProvider, DashboardContext } from "@klab-dashboard/types";
import { resolveExtension } from "@klab-dashboard/services/extensions";

const props = defineProps<{
  context: DashboardContext;
  tool: AuthorityPage;
  provider?: DashboardAuthorityProvider;
  binding?: DashboardAuthorityBinding;
}>();
const emit = defineEmits<{ search: [query: string, publishedName?: string] }>();
const implementation = computed(() => resolveExtension(props.tool.component, props.context.config));
const failed = ref(false);
onErrorCaptured(() => { failed.value = true; return false; });
</script>

<template>
  <p v-if="failed || !implementation" role="alert">{{ tool.title }} could not be loaded.</p>
  <component v-else :is="implementation" :context="context" :provider="provider" :binding="binding"
    @search="(query: string, name?: string) => emit('search', query, name)" />
</template>
