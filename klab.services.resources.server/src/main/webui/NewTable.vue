<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from "vue";
import type { ServiceApi } from "@klab-dashboard/services/api";
import { catalogApi, customLicense, message, metadataFields, usageOptions, type LicensePreset } from "./resource-catalog";
import TableEditor from "./TableEditor.vue";

const props = defineProps<{ api: ServiceApi; presets: LicensePreset[] }>();
const emit = defineEmits<{ close: []; created: [urn: string] }>();
const api = catalogApi(props.api);
const error = ref("");
const catalog = ref<{ service:string; adapters:string[] }>();
const adapter = ref("");
const name = ref("");
const owner = ref("");
const namespace = ref("");
const urn = computed(() => [catalog.value?.service, owner.value, namespace.value, name.value].join(":"));
const file = shallowRef<File>();
const parameters = ref<Record<string,string>>({});
const metadata = ref<Record<string,string>>({});
const needsFile = computed(() => ["table.csv","table.excel"].includes(adapter.value));
const busy = ref(false);
const types: Record<string,string> = {"table.csv":"CSV", "table.excel":"Excel (XLS or XLSX)",
  "table.sql":"SQL","table.sdmx":"SDMX","table.sparql":"SPARQL"};
const missing = computed(() => {
  if (!adapter.value) return "Choose an adapter.";
  if (![owner.value, namespace.value, name.value].every(v => /^[a-z0-9][a-z0-9._-]*$/.test(v)))
    return "Complete the resource ID with lowercase letters, digits, dots, underscores or hyphens.";
  if (needsFile.value && !file.value) return "Choose a file.";
  if (!parameters.value.mapping) return "Define a mapping under Table setup.";
  if (metadataFields.some(f => f.required && !metadata.value[f.key]?.trim())) return "Complete the required metadata and license.";
  if (metadata.value["dc:license"] === customLicense && !metadata.value["im:license-text"]?.trim()) return "Enter your license terms.";
  return "";
});
onMounted(async () => {
  try {
    catalog.value = await api.tables();
    adapter.value = catalog.value.adapters[0] ?? "";
    if (!adapter.value) error.value = "No table adapters available. Use a local Resources service with the table component and creation permission.";
  } catch (e) { error.value=message(e); }
});
function selectAdapter(value:string) {
  file.value=undefined; adapter.value=value; parameters.value={}; error.value="";
}
function choose(event: Event) {
  const selected=(event.target as HTMLInputElement).files?.[0];
  if (!selected) return;
  file.value=selected;
  name.value ||= selected.name.replace(/\.[^.]+$/,"").toLowerCase().replace(/[^a-z0-9._-]/g,"_");
  metadata.value["dc:label"] ||= selected.name.replace(/\.[^.]+$/,"");
}
function license(value:string) {
  const preset=props.presets.find(p=>p.value===value);
  metadata.value["dc:license"]=value;
  metadata.value["im:usage"]=preset?.usage ?? "";
  metadata.value["im:license-url"]=preset?.url ?? "";
  delete metadata.value["im:license-text"];
}
async function create() {
  if (missing.value || busy.value) return;
  busy.value=true; error.value="";
  try {
    const saved=await api.createTable({urn:urn.value,version:"1.0.0",localName:name.value,
      metadata:metadata.value,previousTimestamp:0,temporary:false,
      draft:{adapter:adapter.value,parameters:parameters.value}},file.value);
    emit("created",saved);
  } catch (e) { error.value=message(e); }
  finally { busy.value=false; }
}
</script>
<template>
  <q-card class="new-table">
    <q-card-section><h2>New table</h2></q-card-section>
    <q-separator />
    <q-card-section class="scroll">
      <template v-if="catalog?.adapters.length">
        <fieldset :disabled="busy">
          <div class="fields">
            <q-select outlined label="Table adapter" emit-value map-options :model-value="adapter"
              :options="catalog.adapters.map(value=>({value,label:types[value]}))" @update:model-value="selectAdapter" />
            <label v-if="needsFile">Table file (up to 16 MiB)
              <input :key="adapter" type="file" :accept="adapter==='table.csv'?'.csv':'.xlsx,.xls'" @change="choose" />
            </label>
          </div>
          <h3>Resource ID</h3>
          <div class="fields">
            <q-input outlined label="Owner" v-model.trim="owner" />
            <q-input outlined label="Catalog" v-model.trim="namespace" />
            <q-input outlined label="Resource name" v-model.trim="name" />
          </div>
          <p>{{ urn }}</p>
          <h3>Table setup</h3>
          <TableEditor :key="adapter + ':' + (file?.name ?? '')" :api="props.api" :adapter="adapter"
            :file="file" :parameters="parameters" :readonly="false" :locked="busy" @change="parameters=$event" />
          <h3>Metadata and license</h3>
          <div class="fields">
            <q-input v-for="field in metadataFields.filter(f=>f.required && f.key.startsWith('dc:') && f.key!=='dc:license')"
              :key="field.key" outlined :label="field.label" v-model="metadata[field.key]" />
            <q-select outlined label="License" emit-value map-options :model-value="metadata['dc:license']"
              :options="[...presets,{value:customLicense,label:'Custom license'}]" @update:model-value="license" />
            <q-select outlined label="Usage" emit-value map-options :options="usageOptions" v-model="metadata['im:usage']" />
            <q-input v-if="metadata['dc:license']===customLicense" outlined label="License terms" v-model="metadata['im:license-text']" />
          </div>
        </fieldset>
      </template>
      <p v-else-if="!error" role="status">Finding available adapters…</p>
    </q-card-section>
    <q-separator />
    <q-card-actions>
      <span :role="error?'alert':'status'" :class="{'text-negative':error}">{{error || missing}}</span>
      <q-btn flat no-caps label="Cancel" :disable="busy" @click="emit('close')" />
      <q-btn unelevated no-caps color="primary" label="Create table" :disable="!!missing || busy" :loading="busy" @click="create" />
    </q-card-actions>
  </q-card>
</template>
<style scoped>
.new-table { width: min(880px, 96vw); max-width: 96vw; max-height: 94dvh; display:flex; flex-direction:column; color:var(--klab-ink); }
.new-table .scroll {min-height:0; overflow:auto}
.new-table h2,.new-table h3 {font-size:1.15rem; line-height:1.3; font-weight:650; margin:0}
.new-table h3 {font-size:1rem;margin:20px 0 10px}
fieldset {border:0; padding:0; margin:0; min-width:0}
.fields {display:grid;grid-template-columns:repeat(auto-fit,minmax(min(212px,100%),1fr));gap:12px}
.fields label {display:grid;gap:4px} input {width:100%}
span {flex:1 1 200px;overflow-wrap:anywhere;padding:4px 8px} p {overflow-wrap:anywhere}
</style>
