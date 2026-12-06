<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from "vue";
import * as L from "leaflet";
import "leaflet/dist/leaflet.css";

const props = defineProps<{ space: { west: number; south: number; east: number; north: number;
  grid: boolean; columns: number | null; rows: number | null } }>();
const element = ref<HTMLDivElement>();
let map: L.Map | undefined;
let resize: ResizeObserver | undefined;
onMounted(() => {
  if (!element.value) return;
  const { west, south, east, north, grid, columns, rows } = props.space;
  const bounds = L.latLngBounds([south, west], [north, east]);
  map = L.map(element.value, {
    attributionControl: true, zoomControl: false, dragging: false, keyboard: false,
    touchZoom: false, doubleClickZoom: false, scrollWheelZoom: false, boxZoom: false,
    zoomAnimation: false, fadeAnimation: false, maxZoom: 13,
  });
  map.attributionControl.setPrefix(false);
  L.tileLayer("https://tile.openstreetmap.org/{z}/{x}/{y}.png", {
    attribution: '© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap contributors</a>',
    noWrap: true, keepBuffer: 0,
  }).addTo(map);
  const color = "#2056a9";
  if (west === east && south === north) L.circleMarker([south, west], { radius: 5, color }).addTo(map);
  else L.rectangle(bounds, { color, weight: 2, fillOpacity: 0.13 }).addTo(map);
  if (grid) {
    const across = Math.min(8, columns ?? 5), down = Math.min(8, rows ?? 5);
    for (let i = 1; i < across; i++) {
      const lon = west + (east - west) * i / across;
      L.polyline([[south, lon], [north, lon]], { color, weight: 1, opacity: 0.65 }).addTo(map);
    }
    for (let i = 1; i < down; i++) {
      const lat = south + (north - south) * i / down;
      L.polyline([[lat, west], [lat, east]], { color, weight: 1, opacity: 0.65 }).addTo(map);
    }
  }
  const fit = () => map?.invalidateSize({ pan: false }).fitBounds(bounds, { padding: [24, 24], maxZoom: 12, animate: false });
  fit();
  resize = new ResizeObserver(fit);
  resize.observe(element.value);
});
onBeforeUnmount(() => { resize?.disconnect(); map?.remove(); });
</script>

<template>
  <div ref="element" class="extent-map" role="region" aria-label="Map of the resource’s spatial extent"></div>
</template>

<style scoped>
.extent-map { height: 245px; overflow: hidden; border: 1px solid var(--klab-border); background: var(--klab-surface-alt); border-radius: var(--klab-radius); }
.extent-map :deep(.leaflet-control-attribution) { background: var(--klab-surface); color: var(--klab-ink); }
.extent-map :deep(.leaflet-control-attribution a) { color: var(--klab-action); }
</style>
