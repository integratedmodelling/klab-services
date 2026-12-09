<script setup lang="ts">
import { defineAsyncComponent } from "vue";
import type { DashboardContext } from "@klab-dashboard/types";
import RuntimeOverview from "./RuntimeOverview.vue";
import { twinWebKey } from "../twin/twin-links";

defineProps<{ context: DashboardContext; embedded?: boolean }>();
const twinId = new URLSearchParams(window.location.search).get("twin");
const RuntimeTwinMap = defineAsyncComponent(() => import("../twin/RuntimeTwinMap.vue"));
</script>

<template>
  <RuntimeTwinMap v-if="twinId" :twin-key="twinWebKey(twinId)" :context="context" :embedded="embedded" />
  <p v-else-if="embedded" role="status">Digital twin unavailable.</p>
  <RuntimeOverview v-else :context="context" />
</template>
