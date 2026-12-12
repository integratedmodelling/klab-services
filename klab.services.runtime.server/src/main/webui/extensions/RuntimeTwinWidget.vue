<script setup lang="ts">
import { computed, defineAsyncComponent } from "vue";
import type { DashboardContext } from "@klab-dashboard/types";
import type { UiNode } from "@klab-dashboard/services/application-ui";
import { isTwinPublicationKey, twinWebKey } from "../twin/twin-links";
import type { ExplorerParts, TwinSelection } from "../twin/timeline";

const Explorer = defineAsyncComponent(() => import("../twin/RuntimeTwinMap.vue"));
const props = defineProps<{ node: UiNode; context: DashboardContext; twinId?: string; disabled?: boolean }>();
const emit = defineEmits<{ select: [TwinSelection] }>();
const key = computed(() => {
  const id = props.node.properties.twin || props.twinId;
  return id ? twinWebKey(id) : undefined;
});
const parts = computed<ExplorerParts>(() => {
  const p = props.node.properties, type = props.node.type, all = type === "explorer";
  return {
    map: p.map ?? (all || type === "twinmap"), timeline: p.timeline ?? (all || type === "timeline"),
    panel: p.panel ?? (all || type === "twincontrols"), composer: p.composer ?? (all || type === "semanticcomposer"),
    observer: p.observer ?? all, maptools: p.maptools ?? true, graphs: p.graphs, searchoptions: p.searchoptions,
    zoom: p.zoom ?? true, resizable: p.resizable ?? true, collapsed: p.collapsed ?? false,
  };
});
</script>
<template>
  <Explorer v-if="key" :key="key" :twin-key="key" :context="context" :parts="parts" :disabled="disabled"
    :style="node.properties.height != null ? { height: '100%', minHeight: 0 } : undefined"
    :publication="isTwinPublicationKey(key)" :selection="node.properties.value" @select="emit('select', $event)" />
  <p v-else role="status">Choose a digital twin for this panel.</p>
</template>
