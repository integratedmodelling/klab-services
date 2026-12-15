<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef } from "vue";
import { diagramId, layoutChart, toSprotty, type FlowChart } from "@klab-dashboard/flowchart/model";
import { FlowChartViewer } from "@klab-dashboard/plugin-api";
import { createViewer } from "@klab-dashboard/flowchart/viewer";
import type { DashboardContext } from "@klab-dashboard/types";

interface GraphNode {
  id: string;
  name: string;
  kind: string;
  detail: string;
  openEO?: FlowChart | null;
}

interface TwinGraph {
  root: string | null;
  nodes: GraphNode[];
  links: { id: string; source: string; target: string; kind: string }[];
  truncated: boolean;
}

const props = defineProps<{ api: DashboardContext["api"]; url: string; kind: "dataflow" | "provenance"; backLabel?: string }>();
const emit = defineEmits<{ back: [] }>();
const title = computed(() => props.kind === "dataflow" ? "Dataflow" : "Provenance");
const id = diagramId("twin-graph");
const stage = ref<HTMLElement>();
const graph = shallowRef<TwinGraph>();
const selected = shallowRef<GraphNode>();
const processOpen = ref(false);

async function loadProcessChart(): Promise<FlowChart> {
  const chart = selected.value?.openEO;
  if (!chart) throw new Error("This actuator has no openEO graph");
  return chart;
}
const loading = ref(true);
const error = ref("");
const listOpen = ref(window.matchMedia("(min-width: 660px)").matches);
const query = ref("");
const filtered = computed(() => {
  const search = query.value.trim().toLowerCase();
  return graph.value?.nodes.filter(node =>
    [node.name, node.kind, node.detail].some(value => value.toLowerCase().includes(search)),
  ) ?? [];
});

let elements = new Map<string, GraphNode>();
let viewer: ReturnType<typeof createViewer> | undefined;
let controller: AbortController | undefined;
let observer: ResizeObserver | undefined;
let frame = 0;

function readLabel(kind: string) {
  const words = kind.toLowerCase().replaceAll("_", " ");
  return words.charAt(0).toUpperCase() + words.slice(1);
}

function select(id: string) {
  if (selected.value?.id !== id) processOpen.value = false;
  selected.value = elements.get(id);
}

async function focusNode(id: string) {
  if (!graph.value?.nodes.some(node => node.id === id)) return;
  select(id);
  await nextTick();
  await viewer?.focus(id);
}

async function reload() {
  if (!viewer) return;
  controller?.abort();
  const request = controller = new AbortController();
  const { signal } = request;
  loading.value = true;
  error.value = "";
  processOpen.value = false;
  selected.value = undefined;
  graph.value = undefined;
  elements.clear();
  try {
    await viewer.source.setModel({ type: "graph", id: `${id}-empty`, children: [] });
    if (signal.aborted) return;
    const result = await props.api.request<TwinGraph>(props.url, { signal });
    if (signal.aborted) return;
    if (result.nodes.length) {
      const chart: FlowChart = { root: {
        id: `${id}-layout`,
        children: result.nodes.map(node => ({ id: node.id, labels: [{ text: node.name }] })),
        edges: result.links.map(link => ({ id: link.id, sources: [link.source], targets: [link.target] })),
      } };
      const layout = await layoutChart(chart, signal);
      if (signal.aborted) return;
      const { model } = toSprotty(layout);
      elements = new Map(result.nodes.map(node => [node.id, node]));
      for (const link of result.links) {
        elements.set(link.id, {
          id: link.id,
          name: readLabel(link.kind),
          kind: "Relationship",
          detail: `${elements.get(link.source)?.name} → ${elements.get(link.target)?.name}`,
        });
      }
      model.children = model.children?.filter(element => element.id !== chart.root.id);
      await viewer.source.setModel(model);
      if (signal.aborted) return;
      await viewer.fit();
    }
    if (!signal.aborted) graph.value = result;
  } catch {
    if (!signal.aborted) error.value = `Could not load the ${title.value.toLowerCase()} graph.`;
  } finally {
    if (!signal.aborted) loading.value = false;
  }
}

onMounted(() => {
  viewer = createViewer(id, select, undefined, id => void focusNode(id));
  observer = new ResizeObserver(() => {
    cancelAnimationFrame(frame);
    frame = requestAnimationFrame(() => { if (!loading.value) void viewer?.fit(); });
  });
  if (stage.value) observer.observe(stage.value);
  void reload();
});

onBeforeUnmount(() => {
  controller?.abort();
  observer?.disconnect();
  cancelAnimationFrame(frame);
  viewer?.dispose();
  viewer = undefined;
});
</script>

<template>
  <section class="twin-graph" :aria-label="`${title} explorer`" :aria-busy="loading">
    <header class="graph-toolbar">
      <q-btn flat dense no-caps icon="arrow_back" :label="backLabel || 'Back to map'" @click="emit('back')" />
      <h2>{{ title }}</h2>
      <div class="graph-actions" role="group" aria-label="Graph actions">
        <q-btn flat dense icon="view_sidebar" aria-label="Browse elements" title="Browse elements"
          :aria-expanded="listOpen" @click="listOpen = !listOpen" />
        <q-btn flat dense icon="refresh" aria-label="Reload graph" title="Reload graph"
          :disable="loading" @click="reload" />
        <q-btn flat dense icon="fit_screen" aria-label="Fit graph" title="Fit graph"
          :disable="!graph?.nodes.length || loading" @click="viewer?.fit()" />
      </div>
    </header>
    <div class="graph-body" :class="{ 'has-list': listOpen }">
      <aside v-if="listOpen" class="graph-list" aria-label="Graph elements">
        <input v-model="query" type="search" aria-label="Filter graph elements" placeholder="Name or type" />
        <div class="graph-list-scroll">
          <button v-for="node in filtered" :key="node.id" type="button"
            :aria-pressed="selected?.id === node.id" @click="focusNode(node.id)">
            <span>{{ node.name }}</span><small v-if="node.id !== graph?.root">{{ node.kind }}</small>
          </button>
          <p v-if="query && !filtered.length && graph?.nodes.length">No matching elements.</p>
        </div>
      </aside>
      <div ref="stage" class="graph-stage">
        <div v-if="error" class="graph-message graph-error" role="alert">
          {{ error }} <button type="button" @click="reload">Retry</button>
        </div>
        <p v-else-if="loading" class="graph-message" role="status">Loading graph…</p>
        <p v-else-if="!graph?.links.length" class="graph-message" role="status">
          {{ kind === "dataflow" ? "No actuators recorded yet." : "No activities recorded yet." }}
        </p>
        <div :id="id" class="graph-canvas" tabindex="0"
          :aria-label="`${title} graph. Drag to pan. Scroll to zoom.`" />
        <div :id="`${id}-hidden`" class="graph-hidden" />
        <div :id="`${id}-popup`" />
        <div v-if="selected" class="graph-selection" aria-label="Selected graph element">
          <strong>{{ selected.name }}</strong><span>{{ selected.kind }}</span>
          <span v-if="selected.detail && selected.detail !== selected.name">{{ selected.detail }}</span>
          <q-btn v-if="selected.openEO" flat dense no-caps label="openEO processes"
            :aria-expanded="processOpen" @click="processOpen = !processOpen" />
        </div>
        <div v-if="processOpen && selected?.openEO" class="actuator-process-chart">
          <FlowChartViewer :key="selected.id" :url="selected.id" :load="loadProcessChart" />
        </div>
      </div>
    </div>
    <footer v-if="graph" class="graph-footer">
      <span>{{ graph.nodes.length }} elements · {{ graph.links.length }} relationships<span v-if="graph.truncated"> · Showing part of this graph</span></span>
      <span>Scroll to zoom · Drag to pan · Select to inspect</span>
    </footer>
  </section>
</template>

<style scoped>
.twin-graph { position: absolute; inset: 0; display: flex; flex-direction: column; background: var(--klab-surface); font-size: 13px; }
.graph-toolbar { display: flex; align-items: center; flex-wrap: wrap; gap: 6px 12px; padding: 8px; border-bottom: 1px solid var(--klab-border); }
.graph-toolbar h2 { margin: 0; font-size: 16px; font-weight: 650; line-height: 1.4; }
.graph-actions { margin-left: auto; display: flex; gap: 4px; }
.graph-actions :deep(.q-btn) { width: 32px; height: 32px; border: 1px solid var(--klab-border); }
.graph-actions :deep(.q-btn[aria-expanded="true"]) { background: var(--klab-selection); }
.graph-actions :deep(.q-icon) { font-size: 18px; }
.graph-body { display: grid; grid-template-columns: minmax(0, 1fr); flex: 1; min-height: 0; }
.graph-body.has-list { grid-template-columns: minmax(170px, 22%) minmax(0, 1fr); }
.graph-list { display: flex; flex-direction: column; padding: 8px; gap: 8px; min-height: 0; border-right: 1px solid var(--klab-border); }
.graph-list input { box-sizing: border-box; width: 100%; min-height: 32px; padding: 5px 8px; color: var(--klab-ink); background: var(--klab-surface); border: 1px solid var(--klab-field-border); border-radius: var(--klab-radius); }
.graph-list-scroll { min-height: 0; overflow: auto; }
.graph-list-scroll button { display: grid; gap: 2px; width: 100%; padding: 5px 8px; color: inherit; background: transparent; border: 0; border-radius: 4px; text-align: left; overflow-wrap: anywhere; cursor: pointer; }
.graph-list-scroll button:is(:hover, [aria-pressed="true"]) { background: var(--klab-selection); }
.graph-list-scroll small, .graph-list-scroll p { color: var(--klab-muted); }
.graph-stage { position: relative; display: flex; flex-direction: column; min-height: 0; min-width: 0; background: var(--klab-background); }
.actuator-process-chart { flex: 0 1 auto; min-height: 0; max-height: 70%; overflow: auto; --klab-flowchart-height: 280px; }
.graph-canvas, .graph-stage :deep(.graph-canvas) { flex: 1; min-height: 0; overflow: hidden; }
.graph-stage :deep(.graph-canvas > svg) { display: block; width: 100%; height: 100%; }
.graph-hidden { position: absolute; visibility: hidden; width: 0; height: 0; overflow: hidden; }
.graph-stage :deep(.sprotty-node) { fill: var(--klab-surface); stroke: var(--klab-field-border); stroke-width: 1.3; rx: 4; }
.graph-stage :deep(.sprotty-node.selected) { stroke: var(--klab-action); stroke-width: 2.5; }
.graph-stage :deep(.sprotty-label) { fill: var(--klab-ink); stroke: none; font: 13px var(--klab-font); }
.graph-stage :deep(.sprotty-edge) { stroke: var(--klab-muted); stroke-width: 1.2; }
.graph-stage :deep(.sprotty-edge .arrow) { fill: var(--klab-muted); }
.graph-stage :deep(.sprotty-edge.selected) { stroke: var(--klab-action); stroke-width: 2.5; }
.graph-message { position: absolute; top: 8px; left: 8px; z-index: 1; margin: 0; padding: 6px 10px; color: var(--klab-muted); background: var(--klab-surface); border: 1px solid var(--klab-border); border-radius: 4px; }
.graph-error { color: var(--klab-danger); }
.graph-error button { color: inherit; background: transparent; border: 0; text-decoration: underline; cursor: pointer; }
.graph-selection, .graph-footer { display: flex; flex-wrap: wrap; gap: 4px 16px; padding: 7px 12px; color: var(--klab-muted); background: var(--klab-surface); border-top: 1px solid var(--klab-border); font-size: 12px; overflow-wrap: anywhere; }
.graph-selection strong { color: var(--klab-ink); }
.graph-footer { justify-content: space-between; }
@media (max-width: 520px) {
  .graph-body.has-list { grid-template-columns: minmax(112px, 37%) minmax(0, 1fr); }
  .graph-footer > span:last-child { display: none; }
}
</style>
