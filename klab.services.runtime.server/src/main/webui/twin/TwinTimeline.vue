<script setup lang="ts">
import { computed, ref, shallowRef, watch } from "vue";
import type { ServiceApi } from "@klab-dashboard/services/api";
import { eventLabel, eventPeriodLabel, layoutLanes, periodLabel, selectEntry, timeTicks, typeLabel,
  type Mark, type Period, type TimelineEntry, type TimeSelection, type TwinHistory } from "./timeline";

const props = withDefaults(defineProps<{
  api: ServiceApi; path: string; revision: number; selection: TimeSelection | null;
  zoom?: boolean; resizable?: boolean; collapsed?: boolean; disabled?: boolean;
}>(), { zoom: true, resizable: true });
const emit = defineEmits<{ select: [TimeSelection | null, TimelineEntry?] }>();
const history = shallowRef<TwinHistory>();
const loading = ref(false), failed = ref(false), retry = ref(0);
const folded = ref(props.collapsed);
const opened = ref(!props.collapsed);
const height = ref<number>();
const root = ref<HTMLElement>(), ruler = ref<HTMLElement>(), width = ref(700);
const viewport = ref<Period | null>(null);
const draft = ref<Period | null>(null);
const menuTarget = shallowRef<HTMLElement>(), menu = ref(false);
const choices = shallowRef<TimelineEntry[]>([]), detail = shallowRef<TimelineEntry>();
const domain = computed<Period | null>(() => {
  const data = history.value;
  if (!data || data.start == null || data.end == null) return null;
  return { start: data.start, end: data.end };
});
const visible = computed(() => viewport.value || domain.value);
const zoomed = computed(() => !!viewport.value);
const period = computed(() => draft.value || props.selection);
const lanes = computed(() => visible.value && !folded.value
  ? layoutLanes(history.value?.events || [], visible.value, width.value) : []);
const ticks = computed(() => visible.value ? timeTicks(visible.value, width.value) : []);
const selectionStyle = computed(() => {
  const span = visible.value, p = period.value;
  if (!span || !p || p.end < span.start || p.start > span.end) return undefined;
  const fraction = (t: number) => Math.max(0, Math.min(1, (t - span.start) / Math.max(1, span.end - span.start)));
  return { left: fraction(p.start) * 100 + "%", width: (fraction(p.end) - fraction(p.start)) * 100 + "%" };
});
watch(() => props.collapsed, value => { folded.value = value; });
watch(folded, value => { if (!value) opened.value = true; });
watch(() => props.disabled, value => { if (value) menu.value = false; });
watch([() => opened.value ? props.path : null, () => props.revision, retry], async ([path], old, cleanup) => {
  if (path !== old?.[0]) { history.value = undefined; viewport.value = null; menu.value = false; }
  if (!path) return;
  const request = new AbortController();
  cleanup(() => request.abort());
  loading.value = true; failed.value = false;
  try {
    const data = await props.api.request<TwinHistory>(path + "/timeline", { signal: request.signal, cache: "no-store" });
    if (request.signal.aborted) return;
    // Marks are packed in display order; a time slice is a tick at its end.
    data.events.sort((a, b) => (a.type ? a.start : a.end) - (b.type ? b.start : b.end));
    history.value = data;
    if (viewport.value) setWindow(viewport.value.start, viewport.value.end - viewport.value.start);
  } catch { if (!request.signal.aborted) failed.value = true; }
  finally { if (!request.signal.aborted) loading.value = false; }
}, { immediate: true });
watch(ruler, (el, _, cleanup) => {
  if (!el) return;
  let frame = 0;
  const observer = new ResizeObserver(([entry]) => {
    cancelAnimationFrame(frame);
    frame = requestAnimationFrame(() => { width.value = entry.contentRect.width; });
  });
  observer.observe(el);
  cleanup(() => { observer.disconnect(); cancelAnimationFrame(frame); });
});

function setWindow(start: number, span: number) {
  const full = domain.value;
  if (!full || span >= full.end - full.start) { viewport.value = null; return; }
  span = Math.max(1, Math.round(span));
  start = Math.round(Math.max(full.start, Math.min(start, full.end - span)));
  viewport.value = { start, end: start + span };
}
function scale(factor: number, fraction = 0.5) {
  const range = visible.value;
  if (!range || !props.zoom) return;
  const span = range.end - range.start;
  setWindow(range.start + span * fraction * (1 - factor), span * factor);
}
function pan(direction: number) {
  const range = visible.value;
  if (range) setWindow(range.start + direction * (range.end - range.start) / 2, range.end - range.start);
}
function fractionAt(x: number) {
  const rect = ruler.value!.getBoundingClientRect();
  return Math.max(0, Math.min(1, (x - rect.left) / Math.max(1, rect.width)));
}
function timeAt(x: number) {
  const range = visible.value!;
  return Math.round(range.start + fractionAt(x) * (range.end - range.start));
}
let brush: { id: number; start: number } | undefined;
function startPeriod(e: PointerEvent) {
  if (!visible.value || !e.isPrimary || e.button !== 0) return;
  brush = { id: e.pointerId, start: timeAt(e.clientX) };
  ruler.value!.setPointerCapture(e.pointerId);
  dragPeriod(e);
}
function dragPeriod(e: PointerEvent) {
  if (!brush || e.pointerId !== brush.id) return;
  const end = timeAt(e.clientX);
  draft.value = { start: Math.min(brush.start, end), end: Math.max(brush.start, end) };
}
function finishPeriod(e: PointerEvent) {
  if (!brush || e.pointerId !== brush.id) return;
  dragPeriod(e);
  emit("select", { kind: "time", ...draft.value! });
  brush = undefined; draft.value = null;
}
let keyboardAnchor: number | undefined, keyboardEnd: number | undefined;
function keyPeriod(e: KeyboardEvent) {
  const range = visible.value;
  if (!range || !["ArrowLeft", "ArrowRight", "Home", "End"].includes(e.key)) return;
  e.preventDefault();
  const current = e.shiftKey && keyboardEnd !== undefined ? keyboardEnd : (props.selection?.end ?? range.end);
  const step = Math.max(1, Math.round((range.end - range.start) / 100));
  const end = e.key === "Home" ? range.start : e.key === "End" ? range.end :
    Math.min(range.end, Math.max(range.start, current + (e.key === "ArrowLeft" ? -step : step)));
  const anchor = e.shiftKey ? (keyboardAnchor ?? current) : end;
  keyboardAnchor = anchor; keyboardEnd = end;
  emit("select", { kind: "time", start: Math.min(anchor, end), end: Math.max(anchor, end) });
}
function select(entry: TimelineEntry) {
  detail.value = entry;
  emit("select", selectEntry(entry), entry);
}
function openMark(e: MouseEvent, mark: Mark) {
  menuTarget.value = e.currentTarget as HTMLElement;
  choices.value = mark.entries;
  detail.value = undefined;
  if (mark.entries.length === 1) select(mark.entries[0]);
  menu.value = true;
}
let resizeDrag: { id: number; y: number; height: number } | undefined;
function resizeBy(next: number) {
  if (!root.value) return;
  const limit = parseFloat(getComputedStyle(root.value).maxHeight);
  height.value = Math.max(60, Math.min(Number.isFinite(limit) ? limit : 260, next));
}
function startResize(e: PointerEvent) {
  if (!root.value || !e.isPrimary || e.button !== 0) return;
  resizeDrag = { id: e.pointerId, y: e.clientY, height: root.value.offsetHeight };
  (e.currentTarget as HTMLElement).setPointerCapture(e.pointerId);
}
function moveResize(e: PointerEvent) {
  if (resizeDrag && resizeDrag.id === e.pointerId) resizeBy(resizeDrag.height + resizeDrag.y - e.clientY);
}
function changeCount(entry: TimelineEntry) {
  return entry.changes + (entry.changes === 1 ? " changed observation" : " changed observations");
}
</script>

<template>
  <section ref="root" class="twin-timeline" :style="!folded && domain && height ? { height: height + 'px' } : {}"
    aria-label="Event timeline">
    <div v-if="resizable && !folded && domain" class="resize-strip" role="separator" aria-label="Resize timeline"
      aria-orientation="horizontal" tabindex="0" :aria-valuenow="Math.round(root?.offsetHeight || 0)"
      @pointerdown="startResize" @lostpointercapture="resizeDrag = undefined"
      @pointermove="moveResize"
      @keydown.up.prevent="resizeBy((root?.offsetHeight || 90) + 18)" @keydown.down.prevent="resizeBy((root?.offsetHeight || 90) - 18)"
      @dblclick="height = undefined" />
    <header class="timeline-heading">
      <button class="timeline-toggle" :aria-expanded="!folded" :aria-label="folded ? 'Expand timeline' : 'Minimize timeline'" @click="folded = !folded">
        <q-icon :name="folded ? 'expand_less' : 'expand_more'" /><strong>Timeline</strong>
      </button>
      <span class="time-caption" :title="period ? periodLabel(period) : domain ? periodLabel(domain) : ''">
        {{ !opened ? '' : failed ? 'History unavailable' : loading ? 'Loading history…' : period ? periodLabel(period) :
          domain ? periodLabel(domain) : 'No modeled events' }}
      </span>
      <div class="timeline-actions">
        <button v-if="selection" class="latest" title="Return to the latest map state" @click="emit('select', null)">Latest</button>
        <template v-if="zoom && !folded && domain">
          <button :disabled="!zoomed || visible!.start <= domain.start" aria-label="Pan earlier" title="Pan earlier" @click="pan(-1)"><q-icon name="chevron_left" /></button>
          <button :disabled="!zoomed" aria-label="Zoom out timeline" title="Zoom out" @click="scale(2)"><q-icon name="remove" /></button>
          <button :disabled="visible!.end - visible!.start <= 1" aria-label="Zoom in timeline" title="Zoom in" @click="scale(0.5)"><q-icon name="add" /></button>
          <button :disabled="!zoomed || visible!.end >= domain.end" aria-label="Pan later" title="Pan later" @click="pan(1)"><q-icon name="chevron_right" /></button>
          <button :disabled="!zoomed" aria-label="Fit entire history" title="Fit entire history" @click="viewport = null"><q-icon name="fit_screen" /></button>
        </template>
        <button v-if="opened" :disabled="loading" :class="{ retry: failed }" aria-label="Refresh timeline" title="Refresh timeline" @click="retry++"><q-icon name="refresh" /></button>
      </div>
    </header>
    <div v-if="!folded && visible" class="timeline-body" :class="{ 'auto-height': height === undefined }">
      <div class="time-row axis-row">
        <span class="lane-label axis-label">UTC</span>
        <div ref="ruler" class="ruler" role="slider" aria-label="Map time. Drag to select a period. Use arrow keys to select a time."
          tabindex="0" :aria-valuemin="visible.start" :aria-valuemax="visible.end"
          :aria-valuenow="Math.max(visible.start, Math.min(visible.end, period?.end ?? visible.end))"
          :aria-valuetext="periodLabel(period || visible)" @keydown="keyPeriod"
          @blur="keyboardEnd = keyboardAnchor = undefined"
          @pointerdown="startPeriod" @pointermove="dragPeriod" @pointerup="finishPeriod"
          @lostpointercapture="brush = undefined; draft = null"
          @wheel="zoom && ($event.preventDefault(), scale($event.deltaY < 0 ? 0.75 : 1.33, fractionAt($event.clientX)))">
          <span v-for="tick in ticks" :key="tick.at" class="axis-tick" :style="{ left: tick.position * 100 + '%' }">{{ tick.label }}</span>
          <i v-if="selectionStyle" class="time-band" :style="selectionStyle" />
        </div>
      </div>
      <div v-for="lane in lanes" :key="lane.type" class="time-row">
        <span class="lane-label" :title="lane.type || 'Consequential time slices'">{{ typeLabel(lane.type) }}</span>
        <div class="tracks">
          <i v-if="selectionStyle" class="time-band" :style="selectionStyle" />
          <div v-for="(track, i) in lane.tracks" :key="i" class="track">
            <button v-for="mark in track" :key="mark.entries[0].id" class="event-mark"
              :class="{ tick: !lane.type, selected: mark.entries.some(e => e.id === selection?.event) }"
              :style="{ left: mark.left * 100 + '%', width: (mark.right - mark.left) * 100 + '%' }"
              :aria-label="mark.entries.length > 1 ? mark.entries.length + ' overlapping ' + typeLabel(lane.type) + ' events' : eventLabel(mark.entries[0])"
              :aria-pressed="mark.entries.some(e => e.id === selection?.event)" @click="openMark($event, mark)">
              <span v-if="mark.entries.length > 1">{{ mark.entries.length }}</span>
              <span v-else-if="lane.type && (mark.right - mark.left) * width > 45">{{ eventLabel(mark.entries[0]) }}</span>
              <q-tooltip>{{ mark.entries.length > 1 ? mark.entries.length + ' overlapping events' :
                eventLabel(mark.entries[0]) + ' · ' + eventPeriodLabel(mark.entries[0]) + ' · ' + changeCount(mark.entries[0]) }}</q-tooltip>
            </button>
          </div>
        </div>
      </div>
    </div>
    <q-menu v-if="menuTarget" v-model="menu" :target="menuTarget" no-parent-event anchor="top middle" self="bottom middle" :offset="[0, 5]">
      <section class="event-inspector" aria-label="Event details">
        <header><strong>{{ detail ? eventLabel(detail) : choices.length + ' overlapping events' }}</strong>
          <button aria-label="Close event details" @click="menu = false"><q-icon name="close" /></button></header>
        <template v-if="detail">
          <p v-if="detail.type" class="event-type">{{ detail.type }}</p>
          <p>{{ eventPeriodLabel(detail) }}</p>
          <p>{{ changeCount(detail) }}</p>
          <button v-if="choices.length > 1" class="back" @click="detail = undefined">All {{ choices.length }} events</button>
        </template>
        <button v-for="entry in detail ? [] : choices" :key="entry.id" class="event-choice" @click="select(entry)">
          <strong>{{ eventLabel(entry) }}</strong><small>{{ eventPeriodLabel(entry) }}</small>
        </button>
      </section>
    </q-menu>
  </section>
</template>

<style scoped>
.twin-timeline { position: relative; flex: none; display: flex; flex-direction: column; min-width: 0; max-height: min(32cqh, 260px);
  color: var(--klab-ink); background: var(--klab-surface); border-top: 1px solid var(--klab-border); font: 12px/1.35 var(--klab-font); }
button { font: inherit; color: inherit; border: 0; background: transparent; cursor: pointer; }
button:focus-visible, [tabindex]:focus-visible { outline: 2px solid var(--klab-action); outline-offset: -2px; }
.timeline-heading, .timeline-actions, .timeline-toggle { display: flex; align-items: center; }
.timeline-heading { gap: 8px; padding: 3px 8px; min-height: 32px; flex: none; }
.timeline-toggle { gap: 4px; padding: 4px; }
.timeline-heading .q-icon, .event-inspector .q-icon { font-size: 16px; }
.time-caption { min-width: 0; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; color: var(--klab-muted); font-variant-numeric: tabular-nums; }
.timeline-actions { margin-left: auto; flex: none; gap: 1px; opacity: .78; transition: opacity 150ms ease-out; }
.twin-timeline:is(:hover, :focus-within) .timeline-actions { opacity: 1; }
.timeline-actions button, .event-inspector header button { min-width: 24px; height: 24px; padding: 2px; border-radius: 3px; }
.timeline-actions button:hover:enabled, .timeline-toggle:hover, .event-inspector button:hover { background: var(--klab-surface-alt); }
.timeline-actions button:disabled { opacity: .35; cursor: default; }
.latest, .retry, .back { color: var(--klab-action); }
.timeline-actions .latest { padding-inline: 5px; }
.resize-strip { position: absolute; z-index: 2; top: -5px; left: 20%; width: 60%; height: 10px; cursor: ns-resize; touch-action: none; }
.resize-strip::before { content: ''; display: block; width: 30px; height: 3px; margin: 3px auto; border-radius: 3px; background: var(--klab-field-border); }
.timeline-body { overflow: auto; overscroll-behavior: contain; scrollbar-width: thin; padding: 0 12px 5px; }
.timeline-body.auto-height { max-height: 112px; }
.time-row { display: grid; grid-template-columns: minmax(75px, 12%) minmax(0, 1fr); gap: 10px; align-items: center; }
.axis-row { position: sticky; top: 0; z-index: 1; background: var(--klab-surface); }
.axis-label, .ruler { font-size: 11px; }
.lane-label { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--klab-muted); }
.ruler { position: relative; height: 24px; border-bottom: 1px solid var(--klab-field-border);
  color: var(--klab-muted); font-variant-numeric: tabular-nums; cursor: crosshair; touch-action: none; user-select: none; }
.axis-tick { position: absolute; bottom: 3px; transform: translateX(-50%); white-space: nowrap; }
.axis-tick:first-of-type { transform: none; }
.axis-tick:last-of-type:not(:first-of-type) { transform: translateX(-100%); }
.tracks { position: relative; border-bottom: 1px solid var(--klab-border); }
.track { position: relative; height: 21px; }
.time-band { position: absolute; top: 0; bottom: 0; min-width: 2px; border-inline: 1px solid var(--klab-action); background: color-mix(in srgb, var(--klab-action) 10%, transparent); pointer-events: none; }
.event-mark { position: absolute; top: 3px; height: 15px; border-radius: 3px; background: color-mix(in srgb, var(--semantic-EVENT) 20%, var(--klab-surface));
  color: var(--klab-ink); border: 1px solid color-mix(in srgb, var(--semantic-EVENT) 60%, var(--klab-surface)); padding: 0 2px; line-height: 13px; font-size: 11px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.event-mark.tick { background: transparent; border: 0; color: var(--klab-muted); }
.tick::before { content: ''; position: absolute; left: 0; top: 4px; height: 8px; width: 2px; background: currentColor; }
.event-mark:is(:hover, .selected) { background: var(--klab-selection); border-color: var(--klab-action); color: var(--klab-action); }
.event-inspector { padding: 10px 12px; max-width: min(360px, 88vw); max-height: 40vh; overflow: auto; color: var(--klab-ink); background: var(--klab-surface); font: 12px/1.45 var(--klab-font); overflow-wrap: anywhere; }
.event-inspector header { display: flex; justify-content: space-between; align-items: center; gap: 18px; }
.event-inspector p { margin: 3px 0; }
.event-type, .event-choice small { color: var(--klab-muted); }
.event-choice { display: block; width: 100%; padding: 5px 0; text-align: left; }
.event-choice small { display: block; }
@media (hover: none) { .timeline-actions { opacity: 1; } .timeline-actions button { min-width: 28px; height: 28px; } .track { height: 26px; } .event-mark { height: 20px; } }
@media (prefers-reduced-motion: reduce) { .timeline-actions { transition: none; } }
</style>
