<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from "vue";
import { getAdapterSettings, saveAdapterSettings, type AdapterSettings } from "../services/administration";

const adapters = ref<AdapterSettings[]>([]);
const selected = ref("");
const drafts = ref<Record<string, Record<string, string>>>({});
const loading = ref(true);
const saving = ref(false);
const error = ref("");
const saved = ref("");
const controller = new AbortController();
const activeIndex = computed(() => adapters.value.findIndex(adapter => adapter.id === selected.value));
const active = computed(() => adapters.value[activeIndex.value]);
const changed = computed(() => active.value?.fields.some(field =>
  drafts.value[selected.value]?.[field.name] !== field.value));

async function load() {
  error.value = "";
  loading.value = true;
  try {
    adapters.value = await getAdapterSettings(controller.signal);
    for (const adapter of adapters.value) {
      drafts.value[adapter.id] = Object.fromEntries(adapter.fields.map(field => [field.name, field.value]));
    }
    selected.value = adapters.value[0]?.id ?? "";
  } catch (failure) {
    if (!controller.signal.aborted) error.value = `Could not load adapter settings. ${(failure as Error).message}`;
  } finally {
    loading.value = false;
  }
}

async function save() {
  const adapter = active.value;
  if (!adapter || saving.value || !changed.value) return;
  const index = activeIndex.value;
  const draft = drafts.value[adapter.id];
  const values = Object.fromEntries(adapter.fields
    .filter(field => draft[field.name] !== field.value)
    .map(field => [field.name, draft[field.name]]));
  error.value = "";
  saved.value = "";
  saving.value = true;
  try {
    const updated = await saveAdapterSettings(adapter.id, values, controller.signal);
    adapters.value[index] = updated;
    drafts.value[updated.id] = Object.fromEntries(updated.fields.map(field => [field.name, field.value]));
    saved.value = "Saved. The next adapter call will use these settings.";
  } catch (failure) {
    if (!controller.signal.aborted) error.value = `Could not save adapter settings. ${(failure as Error).message}`;
  } finally {
    saving.value = false;
  }
}

function select(id: string) {
  selected.value = id;
  saved.value = "";
  error.value = "";
}

onMounted(load);
onUnmounted(() => controller.abort());
</script>

<template>
  <p v-if="loading" role="status">Loading adapter settings…</p>
  <div v-else-if="!active && error">
    <q-banner class="error-banner" role="alert">{{ error }}</q-banner>
    <q-btn flat no-caps label="Retry" @click="load" />
  </div>
  <p v-else-if="!active">No installed resource adapters expose settings on this service.</p>
  <div v-else class="component-settings">
    <q-tabs :model-value="selected" vertical align="left" no-caps active-color="primary"
      class="adapter-tabs" aria-label="Configurable adapters" aria-orientation="vertical"
      @update:model-value="select">
      <q-tab v-for="(adapter, index) in adapters" :key="adapter.id" :name="adapter.id"
        :id="`adapter-tab-${index}`" :disable="saving" aria-controls="adapter-settings-form">
        <span>{{ adapter.adapter }}</span>
        <small>{{ adapter.component }} · {{ adapter.version }}</small>
      </q-tab>
    </q-tabs>
    <section id="adapter-settings-form" class="adapter-settings-form" role="tabpanel"
      :aria-labelledby="`adapter-tab-${activeIndex}`">
      <h2>{{ active.adapter }}</h2>
      <form :key="active.id" @submit.prevent="save">
        <div v-for="(field, index) in active.fields" :key="field.name" class="adapter-field">
          <q-toggle v-if="field.type === 'BOOLEAN'" :label="field.name" :disable="saving"
            :aria-describedby="field.description ? `adapter-field-description-${index}` : undefined"
            :model-value="drafts[active.id][field.name] === 'true'"
            @update:model-value="value => drafts[active.id][field.name] = String(value)" />
          <q-input v-else outlined dense :label="field.name" :disable="saving"
            :aria-describedby="field.description ? `adapter-field-description-${index}` : undefined"
            :type="field.type === 'NUMBER' ? 'number' : 'text'"
            :step="field.type === 'NUMBER' ? 'any' : undefined"
            :required="field.type === 'NUMBER'" :model-value="drafts[active.id][field.name]"
            @update:model-value="value => drafts[active.id][field.name] = String(value ?? '')" />
          <p v-if="field.description" :id="`adapter-field-description-${index}`">{{ field.description }}</p>
        </div>
        <q-banner v-if="error" class="error-banner" role="alert">{{ error }}</q-banner>
        <q-btn unelevated color="primary" no-caps label="Save settings" type="submit"
          :disable="!changed" :loading="saving" />
        <p v-if="saved" class="save-status" role="status">{{ saved }}</p>
      </form>
    </section>
  </div>
</template>

<style scoped>
.component-settings {
  display: grid;
  grid-template-columns: minmax(12rem, 17rem) minmax(0, 1fr);
  gap: clamp(16px, 3vw, 32px);
  align-items: start;
}
.adapter-tabs {
  height: auto;
  border: 1px solid var(--klab-border);
  border-radius: 12px;
}
.adapter-tabs :deep(.q-tab__content) { align-items: flex-start; text-align: left; min-width: 0; }
.adapter-tabs :deep(.q-tab) { justify-content: flex-start; white-space: normal; overflow-wrap: anywhere; }
.adapter-tabs :deep(.q-tab:focus-visible) { outline: 2px solid var(--klab-action); outline-offset: -3px; }
.adapter-tabs small, .adapter-field p { color: var(--klab-muted); }
.adapter-settings-form { max-width: 40rem; }
.adapter-settings-form h2 { margin: 0 0 16px; font-size: 1.25rem; font-weight: 600; line-height: 1.3; }
.adapter-settings-form form { display: grid; gap: 16px; justify-items: start; }
.adapter-field { width: 100%; }
.adapter-field p, .save-status { margin: 6px 0 0; }
@media (max-width: 640px) {
  .component-settings { grid-template-columns: minmax(0, 1fr); }
}
</style>
