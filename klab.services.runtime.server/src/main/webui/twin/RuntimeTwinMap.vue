<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, onMounted, ref, watch } from "vue";
import L from "leaflet";
import "leaflet/dist/leaflet.css";
import SemanticComposer from "@klab-dashboard/components/SemanticComposer.vue";
import type { SemanticResponse } from "@klab-dashboard/knowledge/model";
import type { ServiceApi } from "@klab-dashboard/services/api";
import type { AuthState } from "@klab-dashboard/services/auth";
import type { TwinPublicationContent } from "@klab-dashboard/workspaces/model";
import { twinPagePath } from "./twin-links";
import { runtimeMapCenter, runtimeMapTiles, runtimeMapZoom } from "./runtime-map-defaults";
import TwinObservationTree from "./TwinObservationTree.vue";

const TwinGraphView = defineAsyncComponent(() => import("./TwinGraphView.vue"));
const PublicationSettings = defineAsyncComponent(() => import("./TwinPublicationSettings.vue"));

interface Observer {
  id: string;
  name: string;
  cohort: string;
}

interface MapView {
  name: string;
  observers: Observer[];
  observerId: string | null;
  observedGeoJson: string | null;
  canObserve: boolean;
  temporaryTemplate?: boolean;
}

interface ObservationLayer {
  name: string;
  geoJson: string | null;
  quality: boolean;
  image?: { png: string; bounds: [number, number, number, number] };
}

const props = defineProps<{
  twinKey: string;
  context: { api: ServiceApi; auth: AuthState };
  embedded?: boolean;
  standalone?: boolean;
  publication?: boolean;
}>();
const authenticated = computed(() => !props.publication && !props.embedded && props.context.auth.authenticated);
const path = computed(() => props.publication ? `public/twin-publications/${props.twinKey}`
  : `${authenticated.value ? "" : "public/"}runtime-twin/${props.twinKey}`);
const view = ref<MapView>();
const publicationData = ref<TwinPublicationContent>();
const publicationSettingsOpen = ref(false);
const error = ref("");
const mapError = ref("");
const layerStatus = ref("");
const observerChoice = ref<string | null>(null);
const focus = ref<string | null>(null);
const displayed = ref(new Set<string>());
const revision = ref(0);
const canvas = ref<HTMLElement>();
const basemap = ref(props.publication ? "none" : "street");
const panel = ref<"tree" | "observers" | null>(null);
const graphView = ref<"dataflow" | "provenance" | null>(null);
const pinned = ref(false);
const toolsOpen = ref(false);
const composerOpen = ref(false);
const scenariosOpen = ref(false);
const optionsOpen = ref(false);
const hoveredCorner = ref<"scenarios" | "options" | null>(null);
const showScenarios = computed(() => scenariosOpen.value || hoveredCorner.value === "scenarios");
const showOptions = computed(() => optionsOpen.value || hoveredCorner.value === "options");
const promotionEligible = ref(false);
const promotionBusy = ref(false);
const promotionFeedback = ref("");
const promotionPath = computed(() => showOptions.value && view.value?.temporaryTemplate
  && props.context.auth.authenticated && !props.publication ? path.value + "/promotion" : null);

watch(promotionPath, async (endpoint, _, onCleanup) => {
  promotionEligible.value = false;
  if (!endpoint) return;
  const request = new AbortController();
  onCleanup(() => request.abort());
  try {
    const result = await props.context.api.get<{ eligible: boolean }>(endpoint, true,
      { signal: request.signal, cache: "no-store" });
    if (!request.signal.aborted) {
      promotionEligible.value = result.eligible;
      promotionFeedback.value = "";
    }
  } catch {
    if (!request.signal.aborted) promotionFeedback.value = "Could not check whether you can keep this twin.";
  }
});

watch([path, () => props.context.auth.username], () => { promotionFeedback.value = ""; });

async function keepTwin() {
  const endpoint = promotionPath.value;
  const twinPath = path.value;
  const username = props.context.auth.username;
  if (!endpoint || promotionBusy.value) return;
  promotionBusy.value = true;
  promotionFeedback.value = "";
  try {
    await props.context.api.request(endpoint, { method: "POST", cache: "no-store" });
    if (path.value !== twinPath || props.context.auth.username !== username) return;
    if (view.value) view.value = { ...view.value, temporaryTemplate: false };
    promotionFeedback.value = "This twin is permanent.";
  } catch {
    if (path.value !== twinPath || props.context.auth.username !== username) return;
    promotionEligible.value = false;
    promotionFeedback.value = "Could not keep this twin. Reopen Options to check whether it is still eligible.";
  } finally {
    promotionBusy.value = false;
  }
}
const submissionStatus = ref("");
const busy = ref(false);
const groupedObservers = computed(() => {
  const groups = new Map<string, Observer[]>();
  for (const observer of view.value?.observers ?? []) {
    if (!groups.has(observer.cohort)) groups.set(observer.cohort, []);
    groups.get(observer.cohort)!.push(observer);
  }
  return [...groups];
});

let map: L.Map | undefined;
let street: L.TileLayer | undefined;
let observed: L.GeoJSON | undefined;
const observationPane = "twin-observations";
const observationLayers = new Map<string, L.Layer>();
const observationRequests = new Map<string, AbortController>();
let resize: ResizeObserver | undefined;
let viewRequest: AbortController | undefined;
let submissionRequest: AbortController | undefined;
let jobTimer: number | undefined;
let locationRequest = 0;
let lastGeometry: string | null | undefined;

function setBasemap() {
  if (!map || !street) return;
  if (basemap.value === "street") street.addTo(map);
  else street.remove();
}

function locate(prompt: boolean) {
  if (!navigator.geolocation || !map || view.value?.observedGeoJson) return;
  const current = ++locationRequest;
  void (async () => {
    if (!prompt && (!navigator.permissions ||
      (await navigator.permissions.query({ name: "geolocation" }).catch(() => null))?.state !== "granted")) return;
    if (current !== locationRequest) return;
    navigator.geolocation.getCurrentPosition(position => {
      if (map && current === locationRequest && !view.value?.observedGeoJson) {
        map.setView([position.coords.latitude, position.coords.longitude], 12);
        mapError.value = "";
      }
    }, () => {
      if (prompt && current === locationRequest) mapError.value = "Location unavailable. The map is centered near Bilbao.";
    }, { timeout: 6000 });
  })();
}

function drawGeometry(geoJson: string | null) {
  if (!map || geoJson === lastGeometry) return;
  lastGeometry = geoJson;
  locationRequest++;
  observed?.remove();
  observed = undefined;
  mapError.value = "";
  if (geoJson) {
    try {
      observed = L.geoJSON(JSON.parse(geoJson), {
        style: { color: "#086e69", weight: 2, fillColor: "#22aaa0", fillOpacity: 0.19 },
        pointToLayer: (_, point) => L.circleMarker(point, { radius: 6, color: "#086e69", fillOpacity: 0.8 }),
        interactive: false,
      }).addTo(map);
      const bounds = observed.getBounds();
      if (bounds.isValid()) {
        map.fitBounds(bounds, { padding: [35, 35], maxZoom: 14, animate: false });
        return;
      }
    } catch {
      mapError.value = "The observer’s geometry could not be displayed.";
    }
  }
  map.setView(runtimeMapCenter, runtimeMapZoom);
  if (!geoJson && !props.publication) locate(false);
}

async function loadView() {
  viewRequest?.abort();
  const request = viewRequest = new AbortController();
  error.value = "";
  try {
    if (props.publication) {
      const content = await props.context.api.get<TwinPublicationContent>(path.value, false,
        { signal: request.signal, cache: "no-store" });
      if (request.signal.aborted) return;
      publicationData.value = content;
      const [west, south, east, north] = content.bounds ?? [];
      const observedGeoJson = west === undefined ? null : JSON.stringify({
        type: "Polygon", coordinates: [[[west, south], [east, south], [east, north], [west, north], [west, south]]],
      });
      view.value = { name: content.title, observers: [], observerId: null, observedGeoJson, canObserve: false };
      drawGeometry(observedGeoJson);
      return;
    }
    const query = observerChoice.value === null ? "" : `?observer=${encodeURIComponent(observerChoice.value)}`;
    const result = await props.context.api.request<MapView>(path.value + query, { signal: request.signal });
    if (!request.signal.aborted) {
      view.value = result;
      drawGeometry(result.observedGeoJson);
    }
  } catch {
    if (!request.signal.aborted) error.value = view.value
      ? "Could not switch observers. Try again."
      : "Digital twin unavailable.";
  }
}

function showPanel(next: "tree" | "observers") {
  if (panel.value === next) {
    panel.value = null;
    pinned.value = false;
  } else {
    panel.value = next;
  }
}

function toggleTools() {
  toolsOpen.value = !toolsOpen.value;
  if (!toolsOpen.value && !pinned.value) panel.value = null;
}

function showComposer() {
  if (view.value?.canObserve) composerOpen.value = true;
}

function hoverCorner(corner: "scenarios" | "options", event: PointerEvent) {
  if (event.pointerType === "mouse") hoveredCorner.value = corner;
}

function dismissTools(event: PointerEvent) {
  const dock = event.currentTarget as HTMLElement;
  if (event.pointerType === "mouse" && !pinned.value && !toolsOpen.value &&
      !dock.contains(document.activeElement)) panel.value = null;
}

function selectObserver(observer: string | null) {
  if (observerChoice.value === observer && view.value?.observerId !== observer) void loadView();
  else observerChoice.value = observer;
}

async function setDisplayed(id: string, show: boolean) {
  if (displayed.value.has(id) === show) return;
  layerStatus.value = "";
  if (!show) {
    displayed.value.delete(id);
    observationRequests.get(id)?.abort();
    observationRequests.delete(id);
    observationLayers.get(id)?.remove();
    observationLayers.delete(id);
    return;
  }

  displayed.value.add(id);
  const request = new AbortController();
  observationRequests.set(id, request);
  try {
    const observation = await props.context.api.request<ObservationLayer>(
      `${path.value}/observations/${encodeURIComponent(id)}/geometry`, { signal: request.signal },
    );
    if (request.signal.aborted || !map) return;
    let layer: L.GeoJSON | L.ImageOverlay;
    if (observation.quality && observation.image) {
      const [west, south, east, north] = observation.image.bounds;
      layer = L.imageOverlay(`data:image/png;base64,${observation.image.png}`, [[south, west], [north, east]], {
        pane: observationPane,
        interactive: true,
        opacity: 0.82,
        alt: observation.name,
      });
    } else if (!observation.quality && observation.geoJson) {
      const style: L.PathOptions = { color: "#1d5aa3", weight: 2, fillOpacity: 0.13 };
      layer = L.geoJSON(JSON.parse(observation.geoJson), {
        pane: observationPane,
        style,
        pointToLayer: (_, point) => L.circleMarker(point, { ...style, pane: observationPane, radius: 5, fillOpacity: 0.65 }),
      });
    } else {
      displayed.value.delete(id);
      layerStatus.value = observation.quality
        ? `No computed spatial values are available for ${observation.name}.`
        : `${observation.name} has no geometry to show on the map.`;
      return;
    }

    const bounds = layer.getBounds();
    if (!bounds.isValid()) throw new Error("Invalid observation bounds");
    const label = document.createElement("span");
    label.textContent = observation.name;
    layer.bindTooltip(label).addTo(map);
    observationLayers.set(id, layer);
    if (!graphView.value && !map.getBounds().intersects(bounds)) {
      map.fitBounds(bounds, { padding: [35, 35], maxZoom: 14, animate: false });
    }
  } catch {
    if (!request.signal.aborted) {
      displayed.value.delete(id);
      layerStatus.value = "Could not show the observation on the map. Try again.";
    }
  } finally {
    if (observationRequests.get(id) === request) observationRequests.delete(id);
  }
}

function clearObservationLayers() {
  for (const request of observationRequests.values()) request.abort();
  for (const layer of observationLayers.values()) layer.remove();
  observationRequests.clear();
  observationLayers.clear();
  displayed.value.clear();
  layerStatus.value = "";
}

function stopJob() {
  submissionRequest?.abort();
  window.clearTimeout(jobTimer);
  busy.value = false;
}

async function observe(expression: SemanticResponse) {
  if (!map || !view.value?.canObserve || !authenticated.value || busy.value) return;
  const request = submissionRequest = new AbortController();
  const bounds = map.getBounds();
  busy.value = true;
  submissionStatus.value = "Submitting observation…";
  try {
    const job = await props.context.api.request<number>(`${path.value}/observe`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        expression: expression.observable?.urn || expression.declaration,
        observer: view.value.observerId,
        focus: focus.value,
        bounds: [Math.max(-180, bounds.getWest()), Math.max(-90, bounds.getSouth()),
          Math.min(180, bounds.getEast()), Math.min(90, bounds.getNorth())],
      }),
      includeProblemDetail: true,
      signal: request.signal,
    });
    if (request.signal.aborted) return;
    submissionStatus.value = "Observation in progress…";
    const check = async () => {
      try {
        const status = await props.context.api.request<{ status: string }>(`jobs/status/${job}`, { signal: request.signal });
        if (request.signal.aborted) return;
        if (["WAITING", "STARTED", "CHANGED"].includes(status.status)) {
          jobTimer = window.setTimeout(check, 2000);
          return;
        }
        busy.value = false;
        if (status.status === "FINISHED") {
          const result = await props.context.api.request<{ empty?: boolean }>(`jobs/retrieve/${job}`, { signal: request.signal });
          if (request.signal.aborted) return;
          submissionStatus.value = result && !result.empty ? "Observation completed." : "No observation was resolved.";
          revision.value++;
          void loadView();
        } else {
          submissionStatus.value = "The observation did not complete.";
        }
      } catch {
        if (!request.signal.aborted) {
          busy.value = false;
          submissionStatus.value = "Observation status unavailable.";
        }
      }
    };
    jobTimer = window.setTimeout(check, 1000);
  } catch (cause) {
    if (!request.signal.aborted) {
      busy.value = false;
      submissionStatus.value = `Could not submit the observation. ${(cause as Error).message}`;
    }
  }
}

const composerApi: ServiceApi = {
  get: (...args) => props.context.api.get(...args),
  request: (route, options) => props.context.api.request(
    `${path.value}/${route.replace(/^api\/v1\//, "")}`, options,
  ),
};

watch(basemap, setBasemap);
watch(observerChoice, () => void loadView());
watch([path, () => props.context.auth.username], (_, __, onCleanup) => {
  viewRequest?.abort();
  view.value = undefined;
  publicationData.value = undefined;
  publicationSettingsOpen.value = false;
  observed?.remove();
  observed = undefined;
  map?.setView(runtimeMapCenter, runtimeMapZoom);
  lastGeometry = undefined;
  locationRequest++;
  focus.value = null;
  graphView.value = null;
  clearObservationLayers();
  submissionStatus.value = "";
  composerOpen.value = false;
  if (observerChoice.value === null) void loadView();
  else observerChoice.value = null;
  if (!authenticated.value) return;
  const request = new AbortController();
  const pulse = () => {
    if (document.hidden || !view.value?.temporaryTemplate) return;
    void props.context.api.request(`runtime-dashboard/twins/${props.twinKey}/presence`,
      { method: "POST", signal: request.signal }).catch(() => {});
  };
  const timer = window.setInterval(pulse, 30_000);
  const initial = watch(view, (value) => { if (value) { pulse(); initial(); } });
  document.addEventListener("visibilitychange", pulse);
  onCleanup(() => {
    request.abort();
    stopJob();
    initial();
    window.clearInterval(timer);
    document.removeEventListener("visibilitychange", pulse);
  });
}, { immediate: true });

watch(graphView, async (next) => {
  if (!next) {
    await nextTick();
    map?.invalidateSize();
  }
});

onMounted(() => {
  if (!canvas.value) return;
  map = L.map(canvas.value, { zoomControl: false, worldCopyJump: true })
    .setView(runtimeMapCenter, runtimeMapZoom);
  map.createPane(observationPane).style.zIndex = "410";
  map.attributionControl.setPrefix(false);
  L.control.zoom({ position: "bottomleft" }).addTo(map);
  street = L.tileLayer(runtimeMapTiles, {
    maxZoom: 19,
    attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors',
  });
  setBasemap();
  if (view.value) drawGeometry(view.value.observedGeoJson);
  resize = new ResizeObserver(() => map?.invalidateSize({ pan: false }));
  resize.observe(canvas.value);
});

onBeforeUnmount(() => {
  viewRequest?.abort();
  clearObservationLayers();
  stopJob();
  locationRequest++;
  resize?.disconnect();
  map?.remove();
  map = undefined;
});
</script>

<template>
  <section class="twin-map" :class="{ embedded, standalone }" :aria-label="view?.name || 'Digital twin'">
    <div v-show="!graphView" ref="canvas" class="map-canvas" aria-label="Observed geometry map" />

    <TwinGraphView v-if="graphView" :key="graphView" :api="context.api"
      :kind="graphView" :url="`${path}/graphs/${graphView}`" @back="graphView = null" />

    <template v-else>
      <div v-if="!publication" class="map-tools" :class="{ 'tools-open': toolsOpen }" @pointerleave="dismissTools">
        <div class="map-actions overlay">
          <q-btn flat round dense icon="widgets" aria-label="Twin tools" :aria-expanded="toolsOpen"
            @click="toggleTools" />
          <div class="tool-buttons">
            <q-btn flat round dense icon="account_tree" aria-label="Observation tree" :aria-pressed="panel === 'tree'"
              :disable="!view" @click="showPanel('tree')"><q-tooltip>Observation tree</q-tooltip></q-btn>
            <q-btn flat round dense icon="schema" aria-label="Dataflow" :disable="!view"
              @click="graphView = 'dataflow'"><q-tooltip>Dataflow</q-tooltip></q-btn>
            <q-btn flat round dense icon="history" aria-label="Provenance" :disable="!view"
              @click="graphView = 'provenance'"><q-tooltip>Provenance</q-tooltip></q-btn>
            <q-btn flat round dense icon="people_outline" aria-label="Observers" :aria-pressed="panel === 'observers'"
              :disable="!view" @click="showPanel('observers')"><q-tooltip>Observers</q-tooltip></q-btn>
          </div>
        </div>
        <section v-if="panel && view" class="tool-panel overlay" :aria-label="panel === 'tree' ? 'Observations' : 'Observer selection'">
          <header class="tool-heading">
            <h2>{{ panel === "tree" ? "Observations" : "Observers" }}</h2>
            <q-btn flat round dense :icon="pinned ? 'push_pin' : 'o_push_pin'" :aria-pressed="pinned"
              aria-label="Pin overlay" @click="pinned = !pinned" />
            <q-btn flat round dense icon="close" aria-label="Close overlay" @click="panel = null; pinned = false" />
          </header>
          <TwinObservationTree v-if="panel === 'tree'" :api="context.api" :path="`${path}/observations`"
            :focus="focus" :displayed="displayed" :revision="revision" @focus="focus = $event" @display="setDisplayed" />
          <template v-else>
            <p v-if="!groupedObservers.length">No observers yet.</p>
            <section v-for="[cohort, observers] in groupedObservers" :key="cohort" class="observer-group">
              <h3>{{ cohort }}</h3>
              <button v-for="observer in observers" :key="observer.id" class="observer-row" type="button"
                :aria-pressed="view.observerId === observer.id" @click="selectObserver(observer.id)">
                <q-icon :name="view.observerId === observer.id ? 'person' : 'person_outline'" />
                {{ observer.name }}
              </button>
            </section>
          </template>
        </section>
      </div>

      <div v-if="!publication" class="composer-overlay overlay" @mouseenter="showComposer">
        <q-btn v-if="!composerOpen" flat dense no-caps icon="search" label="Compose an observation"
          :disable="!view?.canObserve" @click="composerOpen = true" />
        <template v-else>
          <div class="composer-heading">
            <span>Observe</span>
            <q-btn flat round dense icon="close" aria-label="Close composer" @click="composerOpen = false" />
          </div>
          <SemanticComposer :api="composerApi" :disabled="busy" submit-label="Observe confirmed expression" @select="observe" />
        </template>
      </div>

      <div v-if="!publication" class="scenarios-overlay" @pointerenter="hoverCorner('scenarios', $event)"
        @pointerleave="hoveredCorner = null">
        <q-btn flat dense no-caps class="overlay" icon="alt_route" label="Scenarios" :aria-expanded="showScenarios"
          @click="scenariosOpen = !scenariosOpen" />
        <section v-if="showScenarios" class="tool-panel overlay" aria-label="Scenarios">
          <h2>Scenarios</h2>
          <p>Scenario selection is under development.</p>
        </section>
      </div>

      <div v-if="!publication" class="options-overlay" @pointerenter="hoverCorner('options', $event)"
        @pointerleave="hoveredCorner = null">
        <section v-if="showOptions" class="tool-panel overlay" aria-label="Map options">
          <h2>Base layer</h2>
          <label><input v-model="basemap" type="radio" value="street" /> OpenStreetMap</label>
          <label><input v-model="basemap" type="radio" value="none" /> No base map</label>
          <q-btn v-if="!view?.observedGeoJson" flat dense no-caps icon="my_location" label="Use my location" @click="locate(true)" />
          <q-btn v-if="view?.canObserve && standalone" flat dense no-caps icon="share" label="Read-only publication"
            @click="publicationSettingsOpen = true" />
          <q-btn v-if="promotionEligible" flat dense no-caps icon="bookmark_add" label="Keep this twin"
            :loading="promotionBusy" @click="keepTwin" />
          <p v-if="promotionFeedback" role="status">{{ promotionFeedback }}</p>
        </section>
        <q-btn flat dense no-caps class="overlay" icon="tune" label="Options" :aria-expanded="showOptions"
          @click="optionsOpen = !optionsOpen" />
      </div>

      <div class="map-caption overlay" :class="{ 'publication-caption': publication }">
        <strong>{{ view?.name || "Digital twin" }}</strong>
        <p v-if="publicationData?.summary">{{ publicationData.summary }}</p>
        <dl v-if="publicationData?.facts?.length">
          <template v-for="(fact, index) in publicationData.facts" :key="index">
            <dt>{{ fact.label }}</dt>
            <dd>{{ fact.value }}</dd>
          </template>
        </dl>
        <span v-if="view?.observerId">{{ view.observers.find(observer => observer.id === view?.observerId)?.name }}</span>
        <a v-if="embedded" :href="twinPagePath(twinKey)" target="_blank" rel="noopener">Open in Runtime</a>
        <p v-if="error || mapError" role="alert">{{ error || mapError }}</p>
        <p v-else-if="!view" role="status">Loading digital twin…</p>
        <p v-else-if="submissionStatus" role="status">{{ submissionStatus }}</p>
        <p v-else-if="!publication">{{ view.observedGeoJson ? "Observed geometry" : "No observed geometry yet" }}</p>
        <p v-if="layerStatus" role="status">{{ layerStatus }}</p>
      </div>
    </template>
    <PublicationSettings v-if="publicationSettingsOpen" :api="context.api" :path="path + '/publication'"
      @close="publicationSettingsOpen = false" />
  </section>
</template>

<style scoped>
.twin-map { position: relative; isolation: isolate; min-height: 440px; height: min(74vh, 850px); color: var(--klab-ink); border: 1px solid var(--klab-border); border-radius: var(--klab-radius); overflow: hidden; background: var(--klab-surface); }
.twin-map.embedded { margin: 0; width: 100%; height: 100dvh; min-height: 0; border: 0; border-radius: 0; }
.twin-map.standalone { flex: 1; height: auto; min-height: 320px; border: 0; border-radius: 0; }
.publication-caption { max-height: 65%; max-width: min(440px, 85%); overflow: auto; white-space: pre-wrap; overflow-wrap: anywhere; }
.publication-caption dd { margin: 0 0 6px; }
.map-canvas { position: absolute; inset: 0; background: var(--klab-ground, #e6ebe8); }
.overlay { background: color-mix(in srgb, var(--klab-surface) 90%, transparent); border: 1px solid var(--klab-border); border-radius: 8px; backdrop-filter: blur(12px); }
.map-tools, .composer-overlay, .scenarios-overlay, .options-overlay, .map-caption { position: absolute; z-index: 600; }
.map-tools { top: 12px; left: 12px; max-width: calc(100% - 24px); }
.map-actions, .tool-buttons { display: flex; gap: 2px; }
.map-actions { width: max-content; padding: 3px; }
.tool-buttons { display: none; }
.map-tools:is(:hover, :focus-within, .tools-open) .tool-buttons { display: flex; }
.tool-panel { width: min(320px, 80vw); max-height: min(380px, 55vh); overflow: auto; box-sizing: border-box; padding: 10px 12px; margin-top: 6px; font-size: 13px; }
.tool-panel h2, .tool-panel h3 { font-size: 14px; font-weight: 650; line-height: 1.4; margin: 0; }
.tool-panel h3 { font-size: 12px; margin: 8px 0 4px; }
.tool-panel p { margin: 6px 0; }
.tool-heading, .composer-heading { display: flex; align-items: center; gap: 3px; margin-bottom: 5px; }
.tool-heading h2, .composer-heading span { flex: 1; }
.observer-row { text-align: left; width: 100%; border: 0; border-radius: 5px; padding: 5px 7px; background: transparent; color: inherit; cursor: pointer; }
.observer-row:hover, .observer-row[aria-pressed="true"] { background: color-mix(in srgb, var(--q-primary) 13%, transparent); }
.composer-overlay { top: 12px; left: 50%; transform: translateX(-50%); padding: 3px; z-index: 610; }
.composer-overlay:has(.composer-heading) { width: min(430px, 64%); padding: 7px; }
.composer-heading { font-size: 13px; font-weight: 650; padding-inline-start: 5px; }
.scenarios-overlay { top: 12px; right: 12px; text-align: right; }
.scenarios-overlay .tool-panel { text-align: left; }
.options-overlay { bottom: 26px; right: 12px; display: grid; justify-items: end; gap: 6px; }
.options-overlay .tool-panel { width: 178px; }
.options-overlay label { display: block; margin: 4px 0; }
.map-caption { bottom: 30px; left: 54px; max-width: min(290px, 62%); padding: 5px 9px; font-size: 12px; overflow-wrap: anywhere; }
.map-caption :is(strong, span, a) { display: block; }
.map-caption p { margin: 2px 0 0; }
@media (max-width: 650px) {
  .composer-overlay { top: 57px; }
  .composer-overlay:has(.composer-heading) { width: calc(100% - 24px); }
  .map-tools:has(.tool-panel), .map-tools:has(.tool-buttons:hover) { z-index: 620; }
  .map-caption { bottom: 76px; left: 12px; max-width: 64%; }
}
</style>
