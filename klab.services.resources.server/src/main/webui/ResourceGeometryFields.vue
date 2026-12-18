<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, onMounted, ref, watch } from "vue";
import type { ServiceApi } from "@klab-dashboard/services/api";
import { label, message } from "./resource-catalog";

interface Timeline { start: number | null; end: number | null; type: string | null; unit: string | null; step: number | null; policy?: string | null }
interface Preview { encoding: string; time: Timeline | null; locator?: boolean; irregular?: boolean; hasSpace?: boolean; space: {
  west: number; south: number; east: number; north: number; grid: boolean; columns: number | null; rows: number | null;
} | null }
const ResourceExtentMap = defineAsyncComponent(() => import("./ResourceExtentMap.vue"));
const props = defineProps<{ api: ServiceApi; saved: string; temporalAvailability?: boolean; readonly: boolean; fieldId?: string; validationError?: string }>();
const emit = defineEmits<{ pending: [value: boolean] }>();
const encoding = defineModel<string>({ required: true });
const decoded = ref<Preview>();
const encodedTime = computed(() => decoded.value?.locator || decoded.value?.irregular);
const busy = ref(false);
const failure = ref("");
const start = ref("");
const end = ref("");
const type = ref<string | null>(null);
const unit = ref<string | null>(null);
const step = ref<string | number | null>(null);
const policy = ref("PHYSICAL");
const policies = [{ label: "Physical", value: "PHYSICAL" }, { label: "Logical", value: "LOGICAL" }];
const previousEnd = ref("");
const fixed = ref(false);
const canOpen = computed(() => ["GRID", "PHYSICAL", "LOGICAL"].includes(type.value ?? ""));
const logical = computed(() => type.value === "LOGICAL" || type.value === "GRID" && policy.value === "LOGICAL");
const rawPending = ref(false);
const original = ref<Timeline | null>();
let timer: ReturnType<typeof setTimeout> | undefined;
const badDate = ref({ start: false, end: false });
function dateChanged(field: "start" | "end", event: Event) {
  const input = event.target as HTMLInputElement;
  badDate.value[field] = input.validity.badInput;
  if (field === "end" && !input.value && !input.validity.badInput) fixed.value = false;
}
function openEnd(open: boolean) {
  fixed.value = !open;
  if (end.value) previousEnd.value = end.value;
  end.value = open ? "" : previousEnd.value;
  badDate.value.end = false;
}
const draft = computed<Timeline>(() => ({
  start: start.value ? Date.parse(start.value + "Z") : null,
  end: end.value ? Date.parse(end.value + "Z") : null,
  type: type.value, unit: unit.value,
  step: step.value == null || step.value === "" ? null : Number(step.value),
  policy: type.value === "GRID" ? policy.value : null,
}));
const fieldChanges = computed(() => {
  if (!decoded.value) return false;
  const t = decoded.value.time;
  const d = draft.value;
  return badDate.value.start || badDate.value.end || (fixed.value && !end.value && canOpen.value)
    || d.start !== (t?.start ?? null) || d.end !== (t?.end ?? null) || d.type !== (t?.type ?? null)
    || d.step !== (t?.step ?? null) || d.unit !== (t?.unit ?? null)
    || d.type === "GRID" && d.policy !== (t?.policy ?? "PHYSICAL");
});
watch(() => fieldChanges.value || rawPending.value, value => emit("pending", value), { flush: "sync" });
const problem = computed(() => {
  const t = draft.value;
  if (badDate.value.start || badDate.value.end || t.start != null && !Number.isFinite(t.start)
      || t.end != null && !Number.isFinite(t.end)) return "Enter a valid UTC date and time.";
  if (!t.type) return fieldChanges.value ? "Choose a time type." : "";
  if (t.type !== "LOGICAL" && t.start == null) return "Enter a start date.";
  if (canOpen.value && fixed.value && t.end == null) return "Enter an end date or choose Until last applicable time.";
  if (t.start != null && t.end != null && t.end <= t.start) return "End must be after start.";
  if (t.type === "GRID" && !t.unit) return "Choose a unit for this time grid.";
  if (t.step != null && (!Number.isFinite(t.step) || t.step <= 0 || !t.unit)) return "Enter a positive step and choose its unit.";
  if (t.type === "GRID" && t.step != null && t.unit) {
    const millis: Record<string, number> = { MILLISECOND: 1, SECOND: 1000, MINUTE: 60000,
      HOUR: 3600000, DAY: 86400000, WEEK: 604800000 };
    if (millis[t.unit] && !Number.isInteger(t.step * millis[t.unit])) return "Use a whole number of milliseconds.";
    if (!millis[t.unit] && !Number.isInteger(t.step)) return "Use a whole number of calendar units.";
  }
  return "";
});
function utc(value: number) {
  return dateInput(value).replace("T", " ").replace(/\.000$/, "").replace(/:00$/, "") + " UTC";
}
const explanation = computed(() => {
  if (decoded.value?.locator && decoded.value.time?.start != null)
    return "A single instant at " + utc(decoded.value.time.start) + ". It does not cover a time interval.";
  if (decoded.value?.irregular) return "Samples occur at the transition times listed in the encoding.";
  if (problem.value) return problem.value;
  const t = draft.value;
  if (!t.type) return "No time constraint is declared.";
  if (t.start == null) return "Logical time has no fixed start.";
  const interval = t.end == null ? "through the last applicable date" : "until " + utc(t.end) + " (exclusive)";
  const cadence = t.type === "GRID" ? (t.step ?? 1) === 1 ? "Every " + t.unit?.toLowerCase()
      : "Every " + t.step + " " + t.unit?.toLowerCase() + "s" : t.type === "REAL" ? "Real-time updates" : "Data";
  const rule = t.type === "REAL" ? "The clock follows real time." : logical.value
    ? "Missing dates use the last known state. Earlier dates need another source."
    : "Each interval needs coverage. Other models must fill any gaps.";
  return cadence + " from " + utc(t.start) + " " + (t.type === "REAL" && t.end == null ? "with no fixed end" : interval) + ". " + rule;
});
const change = computed(() => {
  const t = original.value;
  if (!t || problem.value) return "";
  if (t.end != null && draft.value.end == null && canOpen.value)
    return "Dates from " + utc(t.end) + " can now be considered. Availability is checked when you request data.";
  if (draft.value.end != null && t.end !== draft.value.end) return "Dates from " + utc(draft.value.end) + " are excluded.";
  if (t.step !== draft.value.step || t.unit !== unit.value) return "Changing the interval does not create new source data.";
  if (t.start !== draft.value.start) return "The start limits which source dates can be used.";
  return "";
});
const types = ["LOGICAL", "PHYSICAL", "GRID", "REAL"].map(value => ({ value, label: label(value) }));
const units = ["MILLENNIUM", "CENTURY", "DECADE", "YEAR", "MONTH", "WEEK", "DAY", "HOUR", "MINUTE", "SECOND", "MILLISECOND"]
  .map(value => ({ value, label: label(value) }));
let pending: AbortController | undefined;

function dateInput(value?: number | null) {
  if (value == null || Math.abs(value) > 8640000000000000) return "";
  return new Date(value).toISOString().slice(0, 23);
}
function rawEdit(value: string | number | null) {
  pending?.abort();
  clearTimeout(timer);
  encoding.value = String(value ?? "");
  decoded.value = undefined;
  rawPending.value = true;
  failure.value = "";
  busy.value = false;
  timer = setTimeout(() => { void preview(); }, 350);
}
async function preview(applyTime = false) {
  clearTimeout(timer);
  if (applyTime && problem.value) { failure.value = problem.value; return false; }
  pending?.abort();
  const controller = new AbortController();
  pending = controller;
  busy.value = true; failure.value = "";
  try {
    const time = applyTime ? draft.value : undefined;
    const current = encoding.value;
    const response = await props.api.request<Preview>("api/v1/resource-catalog/geometry", {
      method: "POST", headers: { "Content-Type": "application/json" }, signal: controller.signal,
      body: JSON.stringify({ encoding: current, time }), includeProblemDetail: true,
    });
    if (controller.signal.aborted || current !== encoding.value) return;
    decoded.value = response;
    rawPending.value = false;
    if (current === props.saved && !applyTime) original.value = response.time;
    if (applyTime) encoding.value = response.encoding;
    start.value = dateInput(response.time?.start);
    end.value = dateInput(response.time?.end);
    fixed.value = !!end.value;
    if (end.value || !applyTime) previousEnd.value = end.value;
    badDate.value = { start: false, end: false };
    policy.value = response.time?.policy ?? "PHYSICAL";
    type.value = response.time?.type ?? null;
    unit.value = response.time?.unit ?? null;
    step.value = response.time?.step ?? null;
    await nextTick();
    return true;
  } catch (error) {
    if (!controller.signal.aborted) failure.value = message(error);
  } finally {
    if (!controller.signal.aborted) busy.value = false;
  }
}
onMounted(() => { void preview(); });
onBeforeUnmount(() => { clearTimeout(timer); pending?.abort(); });
defineExpose({ apply: () => preview(!rawPending.value) });
</script>

<template>
  <div class="geometry-fields">
    <section class="geometry-summary" aria-label="What this geometry means">
      <h3>What this geometry means</h3>
      <div role="status" aria-live="polite" aria-atomic="true">
        <template v-if="decoded">
          <strong>{{ fieldChanges ? "Pending changes" : encoding === saved ? "Saved" : "Applied, unsaved" }}</strong>
          <p v-if="decoded.space">
            {{ decoded.space.columns && decoded.space.rows ? `A grid of ${decoded.space.columns} columns and ${decoded.space.rows} rows` : "The area" }}
            spans {{ +decoded.space.west.toFixed(5) }}° to {{ +decoded.space.east.toFixed(5) }}° longitude
            and {{ +decoded.space.south.toFixed(5) }}° to {{ +decoded.space.north.toFixed(5) }}° latitude.
          </p>
          <p v-else-if="decoded.hasSpace === false">No spatial constraint is declared.</p>
          <p v-else>Geographic bounds are unavailable.</p>
          <p>{{ explanation }}</p>
          <p v-if="!encodedTime && canOpen && !logical && !fixed && !problem && !temporalAvailability" class="geometry-error">
            This adapter cannot verify available dates. Set an end before publishing.
          </p>
          <p v-else-if="!encodedTime && change">{{ change }}</p>
        </template>
        <p v-else>{{ failure ? "Check the encoded geometry below." : "Reading geometry…" }}</p>
      </div>
    </section>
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
        <p v-else-if="decoded">No geographic preview is available.</p>
      </section>
      <section aria-label="Time dimension">
        <h3>Time dimension</h3>
        <p v-if="encodedTime">Use the encoded geometry to edit these times.</p>
        <div v-else class="time-fields">
          <q-select v-model="type" outlined label="Time type" :options="types" emit-value map-options :readonly="readonly || busy || !decoded" />
          <q-select v-if="type === 'GRID'" v-model="policy" outlined label="How to use time" :options="policies"
            emit-value map-options :readonly="readonly || busy || !decoded" />
          <q-select v-model="unit" outlined label="Time unit" :options="units" emit-value map-options
            :clearable="!readonly && !busy" :readonly="readonly || busy || !decoded" />
          <q-input v-model="step" outlined label="Step" type="number" step="any" :readonly="readonly || busy || !decoded" />
          <q-input v-model="start" outlined label="Start (UTC)" type="datetime-local" step="0.001" stack-label
            @input="dateChanged('start', $event)" :readonly="readonly || busy || !decoded" />
          <q-input v-model="end" outlined label="End (UTC)" type="datetime-local" step="0.001" stack-label
            @input="dateChanged('end', $event)" :disable="canOpen && !fixed" :readonly="readonly || busy || !decoded" />
          <q-checkbox v-if="canOpen" :model-value="!fixed" label="Until last applicable time"
            :disable="readonly || busy || !decoded" @update:model-value="openEnd" />
        </div>
        <q-btn v-if="!readonly && !encodedTime" outline no-caps label="Apply time changes" :disable="busy || !type || !decoded || !!problem" @click="preview(true)" />
      </section>
    </div>
    <q-banner v-if="failure" class="geometry-error" role="alert">{{ failure }}</q-banner>
    <q-input :model-value="encoding" @update:model-value="rawEdit" outlined type="textarea" rows="3" label="Encoded geometry"
      class="geometry-encoding" :for="fieldId" :error="!!validationError" :error-message="validationError" :readonly="readonly || fieldChanges" />
    <q-btn v-if="!readonly" flat no-caps color="primary" label="Preview encoding" :disable="fieldChanges" :loading="busy" @click="preview()" />
  </div>
</template>

<style scoped>
.geometry-fields { display: grid; justify-items: start; gap: 12px; }
.geometry-summary { width: 100%; line-height: 1.45; }
.geometry-summary [role="status"] { display: grid; grid-template-columns: auto 1fr; column-gap: 16px; }
.geometry-summary p { grid-column: 2; }
.geometry-summary strong { padding-top: 3px; }
.geometry-summary h3 { margin: 0 0 6px; font-size: 1rem; }
.geometry-summary p { margin: 3px 0; }
.geometry-summary strong { color: var(--klab-muted); font-weight: 600; }
.geometry-details { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 18px; width: 100%; }
.geometry-details h3 { margin: 0 0 10px; font-size: 1rem; line-height: 1.4; font-weight: 650; }
.geometry-details p { color: var(--klab-muted); margin: 8px 0 0; }
.time-fields { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; margin-bottom: 12px; }
.geometry-encoding { width: 100%; }
.geometry-encoding :deep(textarea) { font-family: var(--klab-mono); }
.geometry-error { width: 100%; background: var(--klab-danger-bg); color: var(--klab-danger); }
@media (max-width: 930px) { .geometry-details { grid-template-columns: minmax(0, 1fr); } }
@media (max-width: 520px) {
  .time-fields { grid-template-columns: 1fr; }
  .geometry-summary [role="status"] { display: block; }
}
</style>
