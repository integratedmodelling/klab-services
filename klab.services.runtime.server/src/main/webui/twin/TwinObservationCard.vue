<script setup lang="ts">
import { ref, useId, watch } from "vue";
import MetadataCard from "@klab-dashboard/components/MetadataCard.vue";
import type { Metadata } from "@klab-dashboard/components/metadata-card";
import type { ServiceApi } from "@klab-dashboard/services/api";

const props = defineProps<{
  api: ServiceApi;
  endpoint?: string;
  id?: string;
  name: string;
  kind: "observation" | "cohort" | "observer";
  cohort?: string;
}>();
const emit = defineEmits<{ close: [] }>();
const titleId = useId();

interface Details {
  urn: string | null;
  observable: string | null;
  semanticType: string | null;
  resolved: boolean;
  inherited?: boolean;
  hasValues: boolean;
  dimensions: string[];
  perceivedDimensions: string[];
  metadata: Metadata;
}

const details = ref<Details>();
const loading = ref(false);
const error = ref(false);
const attempt = ref(0);

watch([() => props.endpoint, attempt], async ([endpoint], _, cleanup) => {
  details.value = undefined;
  error.value = false;
  loading.value = Boolean(endpoint);
  if (!endpoint) return;
  const request = new AbortController();
  cleanup(() => request.abort());
  try {
    const result = await props.api.request<Details>(endpoint, { signal: request.signal });
    if (!request.signal.aborted) details.value = result;
  } catch {
    if (!request.signal.aborted) error.value = true;
  } finally {
    if (!request.signal.aborted) loading.value = false;
  }
}, { immediate: true });
</script>

<template>
  <q-dialog :model-value="true" :aria-labelledby="titleId" @update:model-value="emit('close')">
    <q-card class="observation-card">
      <q-card-section class="observation-heading">
        <h2 :id="titleId">{{ name }}</h2>
        <q-btn flat round dense icon="close" aria-label="Close details" @click="emit('close')" />
      </q-card-section>
      <q-card-section class="observation-body">
        <dl v-if="id">
          <dt>{{ kind === 'observer' ? 'Observer ID' : kind === 'cohort' ? 'Cohort ID' : 'Observation ID' }}</dt>
          <dd>{{ id }}</dd>
          <template v-if="cohort"><dt>Cohort</dt><dd>{{ cohort }}</dd></template>
          <template v-if="details">
            <template v-if="details.inherited"><dt>Source</dt><dd>Template · read-only</dd></template>
            <template v-if="details.observable"><dt>Observable</dt><dd>{{ details.observable }}</dd></template>
            <template v-if="details.semanticType"><dt>Semantic type</dt><dd>{{ details.semanticType.toLowerCase().replaceAll('_', ' ') }}</dd></template>
            <template v-if="details.urn"><dt>URN</dt><dd>{{ details.urn }}</dd></template>
            <dt>Geometry</dt><dd>{{ details.dimensions.join(', ').toLowerCase() || 'None' }}</dd>
            <template v-if="kind === 'observer'">
              <dt>Perceived geometry</dt><dd>{{ details.perceivedDimensions.join(', ').toLowerCase() || 'None' }}</dd>
            </template>
            <dt>Resolution</dt><dd>{{ details.resolved ? 'Resolved' : 'Unresolved' }}</dd>
            <template v-if="details.hasValues"><dt>Values</dt><dd>Computed</dd></template>
          </template>
        </dl>
        <p v-if="loading" role="status">Loading details…</p>
        <p v-if="error" role="alert">Could not load details.
          <q-btn flat dense no-caps label="Retry" @click="attempt++" />
        </p>
        <MetadataCard v-if="details && Object.keys(details.metadata).length" :metadata="details.metadata"
          :options="{ title: 'Metadata', unsupportedValuePolicy: 'SHOW_AS_STRING' }" />
        <slot />
      </q-card-section>
    </q-card>
  </q-dialog>
</template>

<style scoped>
.observation-card { width: min(460px, 100%); color: var(--klab-ink); background: var(--klab-surface); border-radius: 12px; }
.observation-heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; border-bottom: 1px solid var(--klab-border); }
.observation-heading h2 { margin: 0; font-size: 1rem; line-height: 1.4; font-weight: 650; overflow-wrap: anywhere; }
.observation-body dl { display: grid; grid-template-columns: minmax(100px, 1fr) 2fr; gap: 6px 12px; margin: 0 0 12px; }
.observation-body dt { color: var(--klab-muted); }
.observation-body dd { margin: 0; min-width: 0; overflow-wrap: anywhere; }
.observation-body p { margin: 4px 0; }
</style>
