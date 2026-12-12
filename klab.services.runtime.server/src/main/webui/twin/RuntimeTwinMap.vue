<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, ref, shallowRef, useId, watch } from "vue";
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
import { eventLabel, eventPeriodLabel, type ExplorerParts, type TimeSelection, type TimelineEntry, type TwinSelection } from "./timeline";

const TwinTimeline = defineAsyncComponent(() => import("./TwinTimeline.vue"));
const TwinGraphView = defineAsyncComponent(() => import("./TwinGraphView.vue"));
const TwinObservationCard = defineAsyncComponent(() => import("./TwinObservationCard.vue"));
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
  timeless?: boolean;
  image?: { png: string; bounds: [number, number, number, number] };
}

const props = defineProps<{
  twinKey: string;
  context: { api: ServiceApi; auth: AuthState };
  embedded?: boolean;
  standalone?: boolean;
  publication?: boolean;
  parts?: ExplorerParts;
  selection?: TwinSelection;
  disabled?: boolean;
}>();
const emit = defineEmits<{ select: [TwinSelection]; title: [string] }>();
const hasMap = computed(() => props.parts?.map !== false);
const hasPanel = computed(() => !props.publication && props.parts?.panel !== false);
const hasComposer = computed(() => !props.publication && props.parts?.composer !== false);
const hasTimeline = computed(() => !props.publication && props.parts?.timeline !== false);
const needsView = computed(() => hasMap.value || hasComposer.value);
const authenticated = computed(() => !props.publication && !props.embedded && props.context.auth.authenticated);
const path = computed(() => props.publication ? `public/twin-publications/${props.twinKey}`
  : `${authenticated.value ? "" : "public/"}runtime-twin/${props.twinKey}`);
const view = ref<MapView>();
watch(() => view.value?.name, name => { if (props.standalone) emit("title", name || ""); });
const publicationData = ref<TwinPublicationContent>();
const publicationSettingsOpen = ref(false);
const error = ref("");
const mapError = ref("");
const layerStatus = ref("");
const observerChoice = ref<string | null>(null);
const focus = ref<string | null>(null);
const displayed = ref(new Set<string>());
const revision = ref(0);
const period = shallowRef<TimeSelection | null>(null);
const selectedEntry = shallowRef<TimelineEntry>();
const canvas = ref<HTMLElement>();
const mapReady = ref(false);
const surface = ref<HTMLElement>();
const basemap = ref(props.publication ? "none" : "street");
const panelOpen = ref(false);
const panelId = useId();
const notificationTitleId = useId();
const graphView = ref<"dataflow" | "provenance" | null>(null);
const composerOpen = ref(false);
const composerField = ref<HTMLElement>();
const composerOptionsOpen = ref(false);
const optionsOpen = ref(false);
const observerOpen = ref(false);
const inspected = ref<{ id: string; name: string; kind: "observation" | "cohort"; parentId?: string | null }>();
const position = ref({ x: 12, y: 62 });
const proximity = ref(new Set<string>());
const controls = new Map<string, Element>();
let drag: { id: number; x: number; y: number; left: number; top: number; maxX: number; maxY: number } | undefined;
const promotionEligible = ref(false);
const promotionBusy = ref(false);
const promotionFeedback = ref("");
const promotionPath = computed(() => hasMap.value && props.parts?.maptools !== false && optionsOpen.value && view.value?.temporaryTemplate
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
const activeObserver = computed(() => view.value?.observers.find(({ id }) => id === view.value?.observerId));
const observerLabel = computed(() => activeObserver.value?.name || "Observer");
const controlPanelStyle = computed(() => ({
  "--panel-x": `${position.value.x}px`,
  "--panel-y": `${position.value.y}px`,
}));
const notices = ref<{ id: number; message: string; time: Date }[]>([]);
const currentNotice = ref<typeof notices.value[number]>();
const historyOpen = ref(false);
let noticeTimer: number | undefined;
let nextNotice = 0;

function dismissNotice() {
  window.clearTimeout(noticeTimer);
  currentNotice.value = undefined;
}

for (const status of [error, mapError, layerStatus, submissionStatus, promotionFeedback]) {
  watch(status, message => {
    if (!message || props.publication) return;
    const notice = { id: ++nextNotice, message, time: new Date() };
    notices.value = [notice, ...notices.value].slice(0, 100);
    dismissNotice();
    currentNotice.value = notice;
    noticeTimer = window.setTimeout(dismissNotice, 6000);
  }, { flush: "sync" });
}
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
const timeless = new Set<string>();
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
  if (!needsView.value) return;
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
    if (!hasMap.value) {
      const canObserve = authenticated.value && await props.context.api.request<boolean>(path.value + "/can-observe",
        { signal: request.signal, cache: "no-store" });
      if (!request.signal.aborted) view.value = { name: "", observers: [], observerId: null, observedGeoJson: null, canObserve };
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

function trackProximity(event: PointerEvent) {
  if (event.pointerType !== "mouse" || drag || !controls.size || !surface.value) return;
  const nearby = new Set<string>();
  const area = surface.value.getBoundingClientRect();
  for (const [name, element] of controls) {
    if (name === "options" ? event.clientY < area.bottom - 110 : event.clientY > area.top + 100) continue;
    const rect = element.getBoundingClientRect();
    if (event.clientX >= rect.left - 32 && event.clientX <= rect.right + 32 &&
        event.clientY >= rect.top - 32 && event.clientY <= rect.bottom + 32) nearby.add(name);
  }
  if (nearby.size !== proximity.value.size || [...nearby].some(name => !proximity.value.has(name))) {
    proximity.value = nearby;
  }
}

function bindControl(name: string, element: unknown) {
  if (element instanceof Element) controls.set(name, element);
  else controls.delete(name);
}

async function openComposer() {
  composerOpen.value = true;
  await nextTick();
  composerField.value?.querySelector("input")?.focus();
}

function startDrag(event: PointerEvent) {
  if (!hasMap.value || event.button !== 0 || !event.isPrimary || !surface.value) return;
  const handle = event.currentTarget as HTMLElement;
  const panel = handle.closest(".control-panel")!.getBoundingClientRect();
  const area = surface.value.getBoundingClientRect();
  drag = { id: event.pointerId, x: event.clientX, y: event.clientY,
    left: panel.left - area.left, top: panel.top - area.top,
    maxX: area.width - panel.width - 12, maxY: area.height - panel.height - 74 };
  handle.setPointerCapture(event.pointerId);
  event.preventDefault();
}

function movePanel(event: PointerEvent) {
  if (!drag || drag.id !== event.pointerId) return;
  position.value = {
    x: Math.max(12, Math.min(drag.maxX, drag.left + event.clientX - drag.x)),
    y: Math.max(12, Math.min(drag.maxY, drag.top + event.clientY - drag.y)),
  };
}

function movePanelWithKey(event: KeyboardEvent) {
  const directions: Record<string, [number, number]> = {
    ArrowLeft: [-16, 0], ArrowRight: [16, 0], ArrowUp: [0, -16], ArrowDown: [0, 16],
  };
  if (!Object.hasOwn(directions, event.key) || !surface.value) return;
  const handle = event.currentTarget as HTMLElement;
  const panel = handle.closest(".control-panel")!.getBoundingClientRect();
  const area = surface.value.getBoundingClientRect();
  const [dx, dy] = directions[event.key];
  position.value = {
    x: Math.max(12, Math.min(area.width - panel.width - 12, panel.left - area.left + dx)),
    y: Math.max(12, Math.min(area.height - panel.height - 74, panel.top - area.top + dy)),
  };
  event.preventDefault();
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
    timeless.delete(id);
    return;
  }

  displayed.value.add(id);
  if (map) await loadLayer(id, true);
}

async function loadLayer(id: string, fit: boolean) {
  observationRequests.get(id)?.abort();
  observationLayers.get(id)?.remove();
  observationLayers.delete(id);
  const request = new AbortController();
  observationRequests.set(id, request);
  const query = new URLSearchParams();
  if (period.value) {
    query.set("from", String(period.value.start)); query.set("to", String(period.value.end));
    if (period.value.revision) query.set("revision", period.value.revision);
  }
  try {
    const observation = await props.context.api.request<ObservationLayer>(
      `${path.value}/observations/${encodeURIComponent(id)}/geometry` + (query.size ? "?" + query : ""), { signal: request.signal },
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
      // Keep the requested layer checked. It may have a value again in another period.
      if (period.value) {
        layerStatus.value = `No spatial state for ${observation.name} in this period.`;
        return;
      }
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
    if (observation.timeless) timeless.add(id);
    if (fit && !graphView.value && !map.getBounds().intersects(bounds)) {
      map.fitBounds(bounds, { padding: [35, 35], maxZoom: 14, animate: false });
    }
  } catch {
    if (!request.signal.aborted) {
      if (!period.value) displayed.value.delete(id);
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
  timeless.clear();
  displayed.value.clear();
  layerStatus.value = "";
}

function choose(value: TwinSelection, entry?: TimelineEntry) {
  if (props.disabled) return;
  applySelection(value, entry);
  emit("select", value);
}

function applySelection(value: TwinSelection, entry?: TimelineEntry) {
  if (value === null || value.kind === "time") {
    if (value?.event === period.value?.event && value?.start === period.value?.start && value?.end === period.value?.end
        && value?.revision === period.value?.revision && value?.activity === period.value?.activity
        && value?.observation === period.value?.observation) return;
    selectedEntry.value = entry;
    period.value = value;
    if (map) for (const id of displayed.value) if (!timeless.has(id)) void loadLayer(id, false);
  } else if (value.kind === "display") void setDisplayed(value.id, value.visible);
  else if (value.kind === "focus") focus.value = value.id;
  else if (value.kind === "location" && map) map.panTo([value.lat, value.lon]);
}

watch([period, mapReady, path], async ([time, ready, endpoint], _, cleanup) => {
  if (!time?.activity || !time.observation || !ready || !map) return;
  const request = new AbortController();
  let layer: L.GeoJSON | undefined;
  cleanup(() => { request.abort(); layer?.remove(); });
  try {
    const data = await props.context.api.request<ObservationLayer>(
      `${endpoint}/timeline/${encodeURIComponent(time.activity)}/${encodeURIComponent(time.observation)}/geometry`,
      { signal: request.signal });
    if (!data.geoJson || request.signal.aborted || !map) return;
    const style = { pane: observationPane, color: "#805c1d", weight: 2, fillOpacity: 0.3 };
    layer = L.geoJSON(JSON.parse(data.geoJson), { pane: observationPane, style,
      pointToLayer: (_, point) => L.circleMarker(point, { ...style, radius: 7 }) });
    const content = document.createElement("div");
    const title = document.createElement("strong");
    title.textContent = selectedEntry.value ? eventLabel(selectedEntry.value) : "Selected event";
    content.append(title, document.createElement("br"), eventPeriodLabel(time));
    if (selectedEntry.value) {
      const { changes, type } = selectedEntry.value;
      if (type) content.append(document.createElement("br"), type);
      content.append(document.createElement("br"), changes + (changes === 1 ? " changed observation" : " changed observations"));
    }
    layer.bindTooltip(content).bindPopup(content.cloneNode(true) as HTMLElement).addTo(map);
    const bounds = layer.getBounds();
    if (bounds.isValid() && !map.getBounds().intersects(bounds)) map.fitBounds(bounds, { padding: [35, 35], maxZoom: 14 });
  } catch {
    if (!request.signal.aborted) layerStatus.value = "Could not load the event footprint.";
  }
}, { flush: "post" });

function stopJob() {
  submissionRequest?.abort();
  window.clearTimeout(jobTimer);
  busy.value = false;
}

async function observe(expression: SemanticResponse) {
  if (props.disabled || !view.value?.canObserve || !authenticated.value || busy.value) return;
  const urn = expression.observable?.urn || expression.declaration;
  if (!urn) return;
  emit("select", { kind: "observable", urn });
  if (!map) return;
  const request = submissionRequest = new AbortController();
  const bounds = map.getBounds();
  busy.value = true;
  submissionStatus.value = "Submitting observation…";
  try {
    const job = await props.context.api.request<number>(`${path.value}/observe`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        expression: urn,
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
watch([path, () => props.context.auth.username, hasMap, needsView], (_, __, onCleanup) => {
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
  period.value = null;
  selectedEntry.value = undefined;
  panelOpen.value = false;
  graphView.value = null;
  inspected.value = undefined;
  observerOpen.value = false;
  composerOptionsOpen.value = false;
  optionsOpen.value = false;
  historyOpen.value = false;
  notices.value = [];
  dismissNotice();
  clearObservationLayers();
  submissionStatus.value = "";
  composerOpen.value = false;
  if (observerChoice.value === null) void loadView();
  else observerChoice.value = null;
  if (!authenticated.value || !hasMap.value) return;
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

watch([() => props.selection, path], ([value]) => {
  if (value !== undefined) applySelection(value);
}, { immediate: true, flush: "post" });

watch(() => props.disabled, disabled => {
  if (!disabled) return;
  inspected.value = undefined;
  observerOpen.value = historyOpen.value = publicationSettingsOpen.value = false;
});
watch(() => hasPanel.value && props.parts?.graphs !== false, enabled => { if (!enabled) graphView.value = null; });

watch(graphView, async (next) => {
  if (!next) {
    await nextTick();
    map?.invalidateSize();
  }
});

watch(canvas, (el, _, cleanup) => {
  if (!el) return;
  map = L.map(el, { zoomControl: false, worldCopyJump: true })
    .setView(runtimeMapCenter, runtimeMapZoom);
  map.createPane(observationPane).style.zIndex = "410";
  map.attributionControl.setPrefix(false);
  const zoom = L.control.zoom({ position: "bottomleft" });
  const stopZoom = watch(() => props.parts?.maptools !== false, show => {
    if (show) zoom.addTo(map!); else zoom.remove();
  }, { immediate: true });
  street = L.tileLayer(runtimeMapTiles, {
    maxZoom: 19,
    attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors',
  });
  setBasemap();
  map.on("click", (e: L.LeafletMouseEvent) => {
    if (!props.disabled) emit("select", { kind: "location", lat: e.latlng.lat, lon: e.latlng.wrap().lng });
  });
  for (const id of displayed.value) void loadLayer(id, false);
  if (view.value) drawGeometry(view.value.observedGeoJson);
  if (props.selection?.kind === "location") map.panTo([props.selection.lat, props.selection.lon]);
  mapReady.value = true;
  let frame = 0;
  resize = new ResizeObserver(() => {
    cancelAnimationFrame(frame);
    frame = requestAnimationFrame(() => map?.invalidateSize({ pan: false }));
  });
  resize.observe(el);
  cleanup(() => {
    mapReady.value = false;
    stopZoom(); cancelAnimationFrame(frame); resize?.disconnect();
    clearObservationLayers(); map?.remove(); map = undefined; lastGeometry = undefined;
  });
}, { flush: "post" });

onBeforeUnmount(() => {
  viewRequest?.abort();
  clearObservationLayers();
  stopJob();
  dismissNotice();
  locationRequest++;
});
</script>

<template>
  <section class="twin-map" :class="{ embedded, standalone, 'parts-only': !hasMap, 'actor-panel': parts }"
    :aria-label="view?.name || 'Digital twin'" :inert="disabled">
    <div v-if="hasMap || hasPanel || hasComposer" ref="surface" class="map-stage"
    @pointermove="trackProximity" @pointerleave="proximity = new Set()">
    <div v-if="hasMap" v-show="!graphView" ref="canvas" class="map-canvas" aria-label="Observed geometry map" />
    <TwinGraphView v-if="graphView" :key="graphView" :api="context.api"
      :kind="graphView" :back-label="hasMap ? 'Back to map' : 'Back to observations'" :url="`${path}/graphs/${graphView}`" @back="graphView = null" />

    <section v-if="hasPanel && (hasMap ? panelOpen && view : true)" v-show="!graphView" :id="panelId"
      class="control-panel overlay" aria-label="Digital twin control panel" :style="controlPanelStyle">
      <header class="tool-heading">
        <div class="panel-handle" @pointerdown="startDrag" @pointermove="movePanel" @lostpointercapture="drag = undefined"
          @dblclick="position = { x: 12, y: 62 }">
          <button v-if="hasMap" type="button" class="move-handle" aria-label="Move control panel with arrow keys"
            @keydown="movePanelWithKey" @click="position = { x: 12, y: 62 }" title="Drag or use arrow keys to move. Click to reset.">
            <q-icon name="drag_indicator" aria-hidden="true" />
          </button>
          <h2>Observations</h2>
        </div>
        <q-btn v-if="parts?.graphs !== false" flat round dense size="sm" icon="schema" aria-label="Dataflow" @click="graphView = 'dataflow'">
          <q-tooltip>Dataflow</q-tooltip>
        </q-btn>
        <q-btn v-if="parts?.graphs !== false" flat round dense size="sm" icon="history" aria-label="Provenance" @click="graphView = 'provenance'">
          <q-tooltip>Provenance</q-tooltip>
        </q-btn>
        <q-btn v-if="hasMap" flat round dense size="sm" icon="close" aria-label="Close control panel" @click="panelOpen = false" />
      </header>
      <div class="panel-body">
        <TwinObservationTree :api="context.api" :path="`${path}/observations`" :focus="focus"
          :displayed="displayed" :revision="revision" @focus="id => choose({ kind: 'focus', id })"
          @display="(id, visible) => choose({ kind: 'display', id, visible })" @inspect="inspected = $event" />
      </div>
    </section>

    <template v-if="!graphView">
      <template v-if="!publication">
        <div v-if="hasMap && hasPanel" :ref="(el: unknown) => bindControl('panel', el)" class="map-tools map-control"
          :class="{ near: proximity.has('panel') }">
          <q-btn flat dense icon="account_tree" aria-label="Digital twin control panel" :aria-controls="panelId"
            :aria-expanded="panelOpen" :disable="!view" @click="panelOpen = !panelOpen">
            <q-tooltip>Digital twin control panel</q-tooltip>
          </q-btn>
        </div>

        <div v-if="hasComposer" :ref="(el: unknown) => bindControl('composer', el)" class="composer-overlay"
          :class="{ near: proximity.has('composer'), revealed: composerOptionsOpen }">
          <div class="composer-bar map-control">
            <q-btn v-if="parts?.searchoptions !== false" flat dense class="composer-brand" aria-label="Search options" :aria-expanded="composerOptionsOpen"
              @click="composerOptionsOpen = !composerOptionsOpen">
              <img src="klab-logo.svg" alt="" width="24" height="24" />
              <q-icon name="expand_more" size="14px" />
            </q-btn>
            <q-btn v-if="!composerOpen && hasMap" flat dense no-caps class="compose-trigger" label="Search knowledge" aria-label="Compose an observation"
              :disable="!view?.canObserve" @click="openComposer" />
            <div v-else ref="composerField" class="composer-field">
              <SemanticComposer :api="composerApi" :disabled="disabled || busy || !view?.canObserve"
                placeholder="Search knowledge" :submit-label="hasMap ? 'Observe confirmed expression' : 'Select confirmed expression'" @select="observe" />
            </div>
            <q-btn v-if="composerOpen" flat dense icon="close" aria-label="Close composer" @click="composerOpen = false" />
          </div>
          <section v-if="composerOptionsOpen && parts?.searchoptions !== false" class="search-options tool-panel overlay" aria-label="Search options">
            <h2>Search mode</h2>
            <label><input type="radio" name="twin-search-mode" checked /> Semantics</label>
          </section>
        </div>

        <div v-if="hasMap && parts?.observer !== false" :ref="(el: unknown) => bindControl('observer', el)" class="observer-overlay map-control"
          :class="{ near: proximity.has('observer'), 'active-observer': view?.observerId }">
          <q-btn flat dense :icon="view?.observerId ? 'person' : 'person_outline'" :aria-label="observerLabel"
            aria-haspopup="dialog" :disable="!view" @click="observerOpen = true">
            <q-tooltip>{{ view?.observerId ? observerLabel : 'Choose an observer' }}</q-tooltip>
          </q-btn>
        </div>

        <div v-if="hasMap && parts?.maptools !== false" class="options-overlay" @keydown.esc.stop="optionsOpen = false">
          <section v-if="optionsOpen" class="tool-panel overlay" aria-label="Map options">
            <h2>Base layer</h2>
            <label><input v-model="basemap" type="radio" value="street" /> OpenStreetMap</label>
            <label><input v-model="basemap" type="radio" value="none" /> No base map</label>
            <div class="options-actions">
              <q-btn v-if="!view?.observedGeoJson" flat dense no-caps icon="my_location" label="Use my location" @click="locate(true)" />
              <q-btn flat dense no-caps icon="notifications_none" label="Notification history"
                @click="historyOpen = true; optionsOpen = false" />
              <q-btn v-if="view?.canObserve && standalone" flat dense no-caps icon="share" label="Read-only publication"
                @click="publicationSettingsOpen = true" />
              <q-btn v-if="promotionEligible" flat dense no-caps icon="bookmark_add" label="Keep this twin"
                :loading="promotionBusy" @click="keepTwin" />
            </div>
          </section>
          <div :ref="(el: unknown) => bindControl('options', el)" class="map-control"
            :class="{ near: proximity.has('options'), revealed: optionsOpen }">
            <q-btn flat dense icon="tune" aria-label="Options" :aria-expanded="optionsOpen" @click="optionsOpen = !optionsOpen">
              <q-tooltip>Options</q-tooltip>
            </q-btn>
          </div>
        </div>
      </template>

      <div v-if="publication || embedded || (standalone && !view?.observedGeoJson) || error || (needsView && !view)"
        class="map-caption overlay" :class="{ 'publication-caption': publication }">
        <strong v-if="!standalone || publication">{{ view?.name || "Digital twin" }}</strong>
        <p v-if="publicationData?.summary">{{ publicationData.summary }}</p>
        <dl v-if="publicationData?.facts?.length">
          <template v-for="(fact, index) in publicationData.facts" :key="index">
            <dt>{{ fact.label }}</dt>
            <dd>{{ fact.value }}</dd>
          </template>
        </dl>
        <a v-if="embedded" :href="twinPagePath(twinKey)" target="_blank" rel="noopener">Open in Runtime</a>
        <p v-if="error || (publication && mapError)" role="alert">{{ error || mapError }}</p>
        <p v-else-if="!view" role="status">Loading digital twin…</p>
        <p v-else-if="standalone && !publication && !view.observedGeoJson">No observed geometry yet</p>
      </div>
    </template>

    <div v-if="!publication" class="notification-area" role="status" aria-atomic="true">
      <div v-if="currentNotice" class="notification overlay">
        <span>{{ currentNotice.message }}</span>
        <q-btn flat round dense size="sm" icon="close" aria-label="Dismiss notification" @click="dismissNotice" />
      </div>
    </div>

    <TwinObservationCard v-if="inspected" v-bind="inspected" :api="context.api"
      :endpoint="inspected.kind === 'observation' ? `${path}/observations/${encodeURIComponent(inspected.id)}/details` : undefined"
      @close="inspected = undefined">
      <dl v-if="inspected.parentId"><dt>Parent ID</dt><dd>{{ inspected.parentId }}</dd></dl>
      <q-btn v-if="inspected.kind === 'observation'" flat dense no-caps
        :label="displayed.has(inspected.id) ? 'Hide on map' : 'Show on map'"
        @click="choose({ kind: 'display', id: inspected.id, visible: !displayed.has(inspected.id) })" />
    </TwinObservationCard>
    <TwinObservationCard v-if="observerOpen && view" :name="view.observerId ? observerLabel : 'Observers'" kind="observer"
      :api="context.api" :id="view.observerId ?? undefined" :cohort="activeObserver?.cohort"
      :endpoint="view.observerId ? `${path}/observations/${encodeURIComponent(view.observerId)}/details` : undefined"
      @close="observerOpen = false">
      <p v-if="!groupedObservers.length">No observers are available.</p>
      <template v-else>
        <h3 class="observer-picker-heading">Choose an observer</h3>
        <section v-for="[cohort, observers] in groupedObservers" :key="cohort" class="observer-group">
          <h4>{{ cohort }}</h4>
          <button v-for="observer in observers" :key="observer.id" class="observer-row" type="button"
            :aria-pressed="view.observerId === observer.id" @click="selectObserver(observer.id)">
            <q-icon :name="view.observerId === observer.id ? 'person' : 'person_outline'" />
            {{ observer.name }}
          </button>
        </section>
      </template>
    </TwinObservationCard>

    <q-dialog v-model="historyOpen" :aria-labelledby="notificationTitleId">
      <q-card class="history-card">
        <q-card-section class="tool-heading">
          <h2 :id="notificationTitleId">Notification history</h2>
          <q-btn flat round dense icon="close" aria-label="Close notification history" @click="historyOpen = false" />
        </q-card-section>
        <q-card-section>
          <p v-if="!notices.length">No notifications yet.</p>
          <ol v-else>
            <li v-for="notice in notices" :key="notice.id">
              <time :datetime="notice.time.toISOString()">{{ notice.time.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }) }}</time>
              <span>{{ notice.message }}</span>
            </li>
          </ol>
        </q-card-section>
      </q-card>
    </q-dialog>
    <PublicationSettings v-if="publicationSettingsOpen" :api="context.api" :path="path + '/publication'"
      @close="publicationSettingsOpen = false" />
    </div>
    <TwinTimeline v-if="hasTimeline && (!needsView || view)" v-show="!graphView" :key="path + ':' + context.auth.username"
      :path="path" :api="context.api" :selection="period" :revision="revision" :zoom="parts?.zoom"
      :resizable="parts?.resizable" :collapsed="parts?.collapsed" :disabled="disabled" @select="choose" />
  </section>
</template>

<style scoped>
.twin-map { position: relative; isolation: isolate; display: flex; flex-direction: column; container-type: size; min-width: 0; min-height: 440px; height: min(74vh, 850px); color: var(--klab-ink); border: 1px solid var(--klab-border); border-radius: var(--klab-radius); overflow: hidden; background: var(--klab-surface); }
.map-stage { position: relative; min-height: 0; flex: 1; }
.twin-map.actor-panel { width: 100%; min-height: 180px; height: min(56vh, 540px); }
.twin-map.parts-only { container-type: inline-size; height: auto; min-height: 0; overflow: visible; }
.parts-only .twin-timeline { max-height: min(40vh, 260px); }
.parts-only .map-stage { display: flex; flex-direction: column; }
.parts-only .control-panel, .parts-only .composer-overlay { position: relative; inset: auto; width: 100%; max-height: 320px; transform: none; box-shadow: none; border: 0; }
.parts-only .panel-handle { cursor: auto; }
.parts-only .composer-overlay { order: -1; }
.parts-only .composer-bar { opacity: 1; }
.parts-only .map-stage:has(.twin-graph) { min-height: 320px; }
.twin-map.embedded { margin: 0; width: 100%; height: 100dvh; min-height: 0; border: 0; border-radius: 0; }
.twin-map.standalone { flex: 1; height: auto; min-height: 320px; border: 0; border-radius: 0; }
.publication-caption { max-height: 65%; max-width: min(440px, 85%); overflow: auto; white-space: pre-wrap; overflow-wrap: anywhere; }
.publication-caption dd { margin: 0 0 6px; }
.map-canvas { position: absolute; inset: 0; background: var(--klab-ground, #e6ebe8); }
.overlay { background: var(--klab-surface); border: 1px solid var(--klab-border); border-radius: 10px; }
.map-tools, .composer-overlay, .observer-overlay, .options-overlay, .map-caption, .control-panel {
  position: absolute;
  z-index: 600;
}
.map-control {
  display: flex;
  align-items: center;
  min-height: 38px;
  padding: 2px;
  background: var(--klab-surface);
  border: 1px solid var(--klab-border);
  border-radius: 9px;
  opacity: .31;
  transition: opacity 180ms ease-out;
}
.map-control > .q-btn { min-width: 32px; min-height: 32px; }
.map-control.near, .composer-overlay.near .map-control { opacity: .72; }
.map-control:is(:hover, .revealed, :has(:focus-visible)), .composer-overlay:is(:focus-within, .revealed) .map-control { opacity: 1; }
.map-tools { top: 12px; left: 12px; z-index: 640; }
.composer-overlay {
  top: 12px;
  left: 50%;
  z-index: 640;
  width: min(280px, calc(100% - 116px));
  transform: translateX(-50%);
}
.composer-overlay:has(.composer-field) { width: min(460px, calc(100% - 116px)); }
.parts-only .composer-overlay:has(.composer-field) { width: 100%; }
.map-stage :deep(.leaflet-control-zoom) { opacity: .38; transition: opacity 150ms ease-out; }
.map-stage :deep(.leaflet-bottom.leaflet-left:hover .leaflet-control-zoom),
.map-stage :deep(.leaflet-control-zoom:focus-within) { opacity: 1; }
.composer-bar { gap: 2px; padding-inline: 5px; }
.composer-brand { flex: none; gap: 2px; }
.compose-trigger { flex: 1; min-width: 0; color: var(--klab-ink); }
.compose-trigger :deep(.q-btn__content) { justify-content: flex-start; text-align: left; }
.composer-field { flex: 1; min-width: 0; }
.composer-field :deep(.semantic-field) { padding: 1px; border: 0; border-radius: 5px; }
.composer-field :deep(.semantic-expression input) { min-width: 90px; }
.composer-field :deep(.semantic-expression input::placeholder) { font-family: var(--klab-sans, system-ui); }
.composer-field :deep(.semantic-overlay) { max-height: min(55vh, 360px); }
.search-options { position: absolute; top: calc(100% + 6px); left: 0; }
.control-panel {
  --panel-top: clamp(12px, var(--panel-y), max(62px, calc(100% - 154px)));
  left: clamp(12px, var(--panel-x), calc(100% - min(320px, 100% - 24px) - 12px));
  top: var(--panel-top);
  width: min(320px, calc(100% - 24px));
  max-height: min(390px, calc(100% - var(--panel-top) - 74px));
  display: flex;
  flex-direction: column;
  z-index: 620;
  box-shadow: 0 5px 20px rgb(22 46 47 / .11);
}
.tool-heading { display: flex; align-items: center; gap: 2px; padding: 6px 8px; border-bottom: 1px solid var(--klab-border); }
.tool-heading h2, .tool-panel h2 { margin: 0; font-size: .875rem; line-height: 1.4; font-weight: 650; }
.tool-heading .q-btn { min-width: 29px; min-height: 29px; }
.panel-handle { display: flex; align-items: center; gap: 4px; flex: 1; align-self: stretch; cursor: grab; touch-action: none; user-select: none; }
.panel-handle:active { cursor: grabbing; }
.panel-handle .q-icon { color: var(--klab-muted); font-size: 17px; }
.move-handle { border: 0; border-radius: 4px; background: transparent; padding: 3px 0; cursor: inherit; }
.move-handle:focus-visible { outline: 2px solid var(--klab-action); }
.panel-body { padding: 8px; overflow: auto; overscroll-behavior: contain; font-size: .8125rem; }
.tool-panel { width: min(220px, 75vw); max-height: min(320px, 55vh); overflow: auto; padding: 10px 12px; font-size: .8125rem; }
.tool-panel label { display: block; margin-block: 5px; }
.tool-panel input { accent-color: var(--klab-action); }
.options-overlay { bottom: 26px; right: 12px; display: grid; justify-items: end; gap: 6px; z-index: 630; }
.options-actions { display: grid; align-items: start; justify-items: start; }
.options-actions .q-btn { text-align: left; }
.observer-overlay { top: 12px; right: 12px; z-index: 640; }
.active-observer { color: var(--klab-action); opacity: .63; }
.observer-picker-heading { margin: 12px 0 6px; font-size: .875rem; font-weight: 650; }
.observer-group h4 { margin: 8px 0 3px; color: var(--klab-muted); font-size: .75rem; font-weight: 600; }
.observer-row { display: flex; align-items: center; gap: 8px; min-height: 32px; text-align: left; width: 100%; border: 0; border-radius: 5px; padding: 5px 7px; background: transparent; color: inherit; cursor: pointer; }
.observer-row:is(:hover, [aria-pressed="true"]) { background: color-mix(in srgb, var(--klab-action) 13%, transparent); }
.observer-row[aria-pressed="true"] .q-icon { color: var(--klab-action); }
.map-caption { bottom: 74px; left: 12px; max-width: min(290px, 62%); padding: 5px 9px; font-size: .75rem; overflow-wrap: anywhere; }
.map-caption :is(strong, a) { display: block; }
.map-caption p { margin: 2px 0 0; }
.publication-caption { bottom: 26px; left: 54px; max-width: min(440px, calc(100% - 66px)); }
.notification-area { position: absolute; z-index: 650; bottom: 26px; left: 50%; width: min(460px, calc(100% - 194px)); transform: translateX(-50%); pointer-events: none; }
.notification { display: flex; align-items: center; justify-content: space-between; gap: 8px; padding: 6px 8px 6px 12px; font-size: .8125rem; pointer-events: auto; overflow-wrap: anywhere; }
.notification span { min-width: 0; }
.history-card { width: min(460px, 100%); background: var(--klab-surface); color: var(--klab-ink); }
.history-card h2 { flex: 1; }
.history-card ol { margin: 0; padding: 0; list-style: none; max-height: 50vh; overflow: auto; }
.history-card li { display: grid; grid-template-columns: auto 1fr; gap: 12px; padding: 8px 0; border-bottom: 1px solid var(--klab-border); }
.history-card li:last-child { border-bottom: 0; }
.history-card time { color: var(--klab-muted); font-variant-numeric: tabular-nums; white-space: nowrap; }
@media (max-width: 520px) {
  .composer-overlay { left: 60px; right: 60px; transform: none; width: auto; }
  .notification-area { width: calc(100% - 24px); bottom: 74px; }
  .embedded .map-caption { bottom: 130px; }
}
@media (hover: none) {
  .map-control { opacity: .88; }
  .map-stage :deep(.leaflet-control-zoom) { opacity: 1; }
}
@media (prefers-reduced-motion: reduce) {
  .map-control { transition: none; }
}
</style>
