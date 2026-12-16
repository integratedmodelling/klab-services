<script setup lang="ts">
import { defineAsyncComponent, onBeforeUnmount, onMounted, ref } from "vue";
import type { ServiceApi } from "@klab-dashboard/services/api";
import { label, message } from "./resource-catalog";

interface Timeline { start: number | null; end: number | null; type: string | null; unit: string | null; step: number | null }
interface Preview { encoding: string; time: Timeline | null; space: {
  west: number; south: number; east: number; north: number; grid: boolean; columns: number | null; rows: number | null;
} | null }
const ResourceExtentMap = defineAsyncComponent(() => import("./ResourceExtentMap.vue"));
const props = defineProps<{ api: ServiceApi; readonly: boolean; fieldId?: string; validationError?: string }>();
const encoding = defineModel<string>({ required: true });
const decoded = ref<Preview>();
const busy = ref(false);
const failure = ref("");
const start = ref("");
const end = ref("");
const type = ref<string | null>(null);
const unit = ref<string | null>(null);
const step = ref<string | number | null>(null);
const types = ["LOGICAL", "PHYSICAL", "GRID", "REAL"].map(value => ({ value, label: label(value) }));
const units = ["MILLENNIUM", "CENTURY", "DECADE", "YEAR", "MONTH", "WEEK", "DAY", "HOUR", "MINUTE", "SECOND", "MILLISECOND"]
  .map(value => ({ value, label: label(value) }));
let pending: AbortController | undefined;

function dateInput(value?: number | null) {
  if (value == null || Math.abs(value) > 8640000000000000) return "";
  return new Date(value).toISOString().slice(0, 23);
}
async function preview(applyTime = false) {
  pending?.abort();
  const controller = new AbortController();
  pending = controller;
  busy.value = true; failure.value = "";
  try {
    const time = applyTime ? {
      start: start.value ? Date.parse(start.value + "Z") : null,
      end: end.value ? Date.parse(end.value + "Z") : null,
      type: type.value, unit: unit.value, step: step.value == null || step.value === "" ? null : Number(step.value),
    } : undefined;
    const current = encoding.value;
    const response = await props.api.request<Preview>("api/v1/resource-catalog/geometry", {
      method: "POST", headers: { "Content-Type": "application/json" }, signal: controller.signal,
      body: JSON.stringify({ encoding: current, time }), includeProblemDetail: true,
    });
    if (controller.signal.aborted || current !== encoding.value) return;
    decoded.value = response;
    if (applyTime) encoding.value = response.encoding;
    start.value = dateInput(response.time?.start);
    end.value = dateInput(response.time?.end);
    type.value = response.time?.type ?? null;
    unit.value = response.time?.unit ?? null;
    step.value = response.time?.step ?? null;
  } catch (error) {
    if (!controller.signal.aborted) failure.value = message(error);
  } finally {
    if (!controller.signal.aborted) busy.value = false;
  }
}
onMounted(() => { void preview(); });
onBeforeUnmount(() => pending?.abort());
</script>

<template>
  <div class="geometry-fields">
    <div class="geometry-details">
      <section aria-label="Spatial extent">
        <h3>Spatial extent</h3>
        <template v-if="decoded?.space">
          <ResourceExtentMap :key="JSON.stringify(decoded.space)" :space="decoded.space" />
          <p v-if="decoded.space.grid">
            {{ decoded.space.columns && decoded.space.rows ? `${decoded.space.columns} × ${decoded.space.rows} cells` : 'Regular grid' }}
            · Grid shown schematically.
          </p>
        </template>
        <p v-else-if="busy">Loading spatial extent…</p>
        <p v-else>No geographic bounds are encoded.</p>
      </section>
      <section aria-label="Time dimension">
        <h3>Time dimension</h3>
        <div class="time-fields">
          <q-select v-model="type" outlined label="Time type" :options="types" emit-value map-options :readonly="readonly || busy" />
          <q-select v-model="unit" outlined label="Time unit" :options="units" emit-value map-options
            :clearable="!readonly && !busy" :readonly="readonly || busy" />
          <q-input v-model="start" outlined label="Start (UTC)" type="datetime-local" step="0.001" stack-label :readonly="readonly || busy" />
          <q-input v-model="end" outlined label="End (UTC)" type="datetime-local" step="0.001" stack-label :readonly="readonly || busy" />
          <q-input v-model="step" outlined label="Step" type="number" step="any" :readonly="readonly || busy" />
        </div>
        <q-btn v-if="!readonly" outline no-caps label="Apply time changes" :disable="busy || !type" @click="preview(true)" />
      </section>
    </div>
    <q-banner v-if="failure" class="geometry-error" role="alert">{{ failure }}</q-banner>
    <q-input v-model="encoding" outlined type="textarea" rows="3" label="Encoded geometry"
      class="geometry-encoding" :for="fieldId" :error="!!validationError" :error-message="validationError" :readonly="readonly || busy" />
    <q-btn v-if="!readonly" flat no-caps color="primary" label="Preview encoding" :loading="busy" @click="preview()" />
  </div>
</template>

<style scoped>
.geometry-fields { display: grid; justify-items: start; gap: 12px; }
.geometry-details { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 18px; width: 100%; }
.geometry-details h3 { margin: 0 0 10px; font-size: 1rem; line-height: 1.4; font-weight: 650; }
.geometry-details p { color: var(--klab-muted); margin: 8px 0 0; }
.time-fields { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; margin-bottom: 12px; }
.geometry-encoding { width: 100%; }
.geometry-encoding :deep(textarea) { font-family: var(--klab-mono); }
.geometry-error { width: 100%; background: var(--klab-danger-bg); color: var(--klab-danger); }
@media (max-width: 930px) { .geometry-details { grid-template-columns: minmax(0, 1fr); } }
@media (max-width: 520px) { .time-fields { grid-template-columns: minmax(0, 1fr); } }
</style>
