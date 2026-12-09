<script setup lang="ts">
import { onMounted, ref } from "vue";
import type { ServiceApi } from "@klab-dashboard/services/api";
import type { TwinPublicationContent } from "@klab-dashboard/workspaces/model";
import { twinPagePath } from "./twin-links";

type Settings = { revision: number; key: string | null; content: TwinPublicationContent | null;
  draft: TwinPublicationContent | null };
const props = defineProps<{ api: ServiceApi; path: string }>();
const emit = defineEmits<{ close: [] }>();
const settings = ref<Settings>();
const preview = ref<TwinPublicationContent>();
const title = ref("");
const summary = ref("");
const extent = ref("");
const facts = ref("");
const error = ref("");
const busy = ref(false);
const json = { "Content-Type": "application/json" };

function populate(content: TwinPublicationContent | null) {
  title.value = content?.title ?? "";
  summary.value = content?.summary ?? "";
  extent.value = content?.bounds?.join(", ") ?? "";
  facts.value = content?.facts?.map(fact => `${fact.label} | ${fact.value}`).join("\n") ?? "";
}

async function perform(action: () => Promise<void>) {
  busy.value = true;
  error.value = "";
  try {
    await action();
  } catch (failure) {
    error.value = (failure as Error).message;
  } finally {
    busy.value = false;
  }
}

function load() {
  return perform(async () => {
    const result = await props.api.get<Settings>(props.path, true, { cache: "no-store" });
    settings.value = result;
    preview.value = undefined;
    populate(result.content ?? result.draft);
  });
}

function prepare() {
  return perform(async () => {
    const bounds = extent.value.trim() ? extent.value.split(",").map(value => value.trim()) : [];
    if (bounds.length && (bounds.length !== 4 || bounds.some(value => !value || !Number.isFinite(Number(value))))) {
      throw new Error("Enter four comma-separated coordinates.");
    }
    const entries = facts.value.split("\n").filter(line => line.trim()).map(line => {
      const separator = line.indexOf("|");
      if (separator < 0) throw new Error("Separate each fact’s label and value with |.");
      return { label: line.slice(0, separator), value: line.slice(separator + 1) };
    });
    preview.value = await props.api.request<TwinPublicationContent>(props.path + "/preview", {
      method: "POST", headers: json, includeProblemDetail: true,
      body: JSON.stringify({ title: title.value, summary: summary.value, bounds: bounds.map(Number), facts: entries }),
    });
  });
}

function publish() {
  return perform(async () => {
    settings.value = await props.api.request<Settings>(props.path, {
      method: "PUT", headers: json, includeProblemDetail: true,
      body: JSON.stringify({ revision: settings.value?.revision, content: preview.value }),
    });
    preview.value = undefined;
  });
}

function revoke() {
  return perform(async () => {
    settings.value = await props.api.request<Settings>(props.path + "?revision=" + settings.value?.revision,
      { method: "DELETE", includeProblemDetail: true });
    preview.value = undefined;
  });
}

onMounted(load);
</script>

<template>
  <q-dialog :model-value="true" :persistent="busy" @update:model-value="emit('close')">
    <q-card class="publication-settings">
      <q-card-section>
        <h2>Read-only publication</h2>
        <p>Anyone with the link can see and copy the content shown in the preview.</p>
        <p v-if="settings?.key">
          <a :href="twinPagePath(settings.key)" target="_blank" rel="noopener noreferrer">Open public link</a>
        </p>
        <p v-if="error" role="alert">{{ error }}</p>
        <template v-if="preview">
          <h3>Guest preview</h3>
          <strong>{{ preview.title }}</strong>
          <p class="public-text">{{ preview.summary }}</p>
          <p v-if="preview.bounds?.length">Published bounds {{ preview.bounds.join(", ") }}</p>
          <dl v-if="preview.facts?.length">
            <template v-for="(fact, index) in preview.facts" :key="index">
              <dt>{{ fact.label }}</dt>
              <dd>{{ fact.value }}</dd>
            </template>
          </dl>
        </template>
        <div v-else-if="settings" class="publication-fields">
          <q-input v-model="title" label="Public title" maxlength="120" outlined dense />
          <q-input v-model="summary" label="Public summary" maxlength="2000" type="textarea" outlined dense />
          <q-input v-model="extent" label="Public bounds in WGS84 (optional)" hint="West, south, east, north" outlined dense />
          <q-input v-model="facts" label="Public facts (optional)" type="textarea"
            hint="One label and value per line, separated by |" outlined dense />
        </div>
      </q-card-section>
      <q-card-actions align="right">
        <q-btn flat no-caps label="Close" :disable="busy" @click="emit('close')" />
        <q-btn v-if="settings?.key" flat no-caps label="Revoke link" :disable="busy" @click="revoke" />
        <q-btn v-if="preview" flat no-caps label="Edit" :disable="busy" @click="preview = undefined" />
        <q-btn v-if="preview" color="primary" unelevated no-caps label="Publish view" :loading="busy" @click="publish" />
        <q-btn v-else-if="settings" color="primary" unelevated no-caps label="Preview public view"
          :disable="!title.trim()" :loading="busy" @click="prepare" />
        <q-btn v-else-if="error" flat no-caps label="Retry" :loading="busy" @click="load" />
      </q-card-actions>
    </q-card>
  </q-dialog>
</template>

<style scoped>
.publication-settings { width: min(520px, 100%); background: var(--klab-surface); color: var(--klab-ink); }
.publication-settings h2 { margin: 0 0 8px; font-size: 1.15rem; }
.publication-fields { display: grid; gap: 12px; }
.public-text { white-space: pre-wrap; overflow-wrap: anywhere; }
</style>
