<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from "vue";
import L from "leaflet";
import "leaflet/dist/leaflet.css";
import { runtimeMapCenter, runtimeMapTiles, runtimeMapZoom } from "../twin/runtime-map-defaults";

const canvas = ref<HTMLElement>();
const output = ref<HTMLInputElement>();
const extent = ref("");
const status = ref("");
let map: L.Map | undefined;

function updateExtent() {
  const bounds = map?.getBounds();
  if (!bounds) return;
  const west = bounds.getWest();
  const east = bounds.getEast();
  if (west < -180 || east > 180) {
    extent.value = "";
    status.value = "Zoom in or move the map until the view fits within ±180° longitude.";
    return;
  }
  extent.value = [west, bounds.getSouth(), east, bounds.getNorth()]
    .map(value => value.toFixed(5)).join(",");
  status.value = "";
}

async function copyExtent() {
  try {
    await navigator.clipboard.writeText(extent.value);
    status.value = "Extent copied. Paste it into the CLI.";
  } catch {
    output.value?.select();
    status.value = "Copy the selected coordinates and paste them into the CLI.";
  }
}

onMounted(() => {
  if (!canvas.value) return;
  map = L.map(canvas.value, {
    maxBounds: [[-85, -180], [85, 180]],
    maxBoundsViscosity: 1,
  }).setView(runtimeMapCenter, runtimeMapZoom);
  L.tileLayer(runtimeMapTiles, {
    attribution: '© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap contributors</a>',
    noWrap: true,
    maxZoom: 19,
  }).addTo(map);
  map.on("moveend resize", updateExtent);
  updateExtent();
});
onBeforeUnmount(() => map?.remove());
</script>

<template>
  <main class="deployment-extent">
    <header>
      <h1>Select the twin’s spatial extent</h1>
      <p>Pan and zoom to frame the area, then copy the map bounds into the CLI.</p>
    </header>
    <div ref="canvas" class="extent-map" aria-label="Map for choosing spatial extent"></div>
    <div class="extent-controls">
      <label for="deployment-bounds">West, south, east, north (WGS84)</label>
      <div class="extent-value">
        <input id="deployment-bounds" ref="output" :value="extent" readonly />
        <q-btn color="primary" label="Copy extent" unelevated no-caps :disable="!extent" @click="copyExtent" />
      </div>
      <p role="status">{{ status }}</p>
    </div>
  </main>
</template>

<style scoped>
.deployment-extent {
  width: min(100% - 2rem, 64rem);
  margin: 0 auto;
  padding-block: 1.5rem;
  display: grid;
  gap: 1rem;
}
.deployment-extent h1 { font-size: 1.35rem; letter-spacing: -.02em; line-height: 1.25; margin: 0 0 .4rem; }
.deployment-extent p { margin: 0; }
.extent-map { min-height: 19rem; height: min(58dvh, 36rem); border: 1px solid var(--dashboard-border, #a4b2b4); }
.extent-controls { display: grid; width: min(34rem, 100%); gap: .4rem; }
.extent-value { display: flex; gap: .75rem; flex-wrap: wrap; }
.extent-value input {
  flex: 1 1 14rem;
  min-width: 0;
  color: inherit;
  background: transparent;
  border: 1px solid var(--dashboard-border, #a4b2b4);
  border-radius: 4px;
  padding: .5rem;
  font-variant-numeric: tabular-nums;
}
.extent-controls [role="status"] { min-height: 1.5em; }
@media (max-width: 32rem) {
  .extent-value { display: grid; justify-items: start; }
  .extent-value input { width: 100%; }
}
</style>
