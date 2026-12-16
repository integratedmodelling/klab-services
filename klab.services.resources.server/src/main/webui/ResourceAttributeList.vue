<script setup lang="ts">
interface Attribute {
  name: string;
  type: string;
  key: boolean;
  optional: boolean;
  index: number;
}

const props = defineProps<{ label: string; attributes: Attribute[]; readonly: boolean; fieldId: string; errorFor: (key: string) => string | undefined }>();
const emit = defineEmits<{ change: [attributes: Attribute[]] }>();

function update(index: number, patch: Partial<Attribute>) {
  emit("change", props.attributes.map((attribute, row) => row === index ? { ...attribute, ...patch } : attribute));
}
function add() {
  const index = Math.max(-1, ...props.attributes.map(attribute => attribute.index ?? -1)) + 1;
  emit("change", [...props.attributes, { name: "", type: "NUMBER", key: false, optional: false, index }]);
}
function remove(index: number) {
  emit("change", props.attributes.filter((_, row) => row !== index));
}
</script>

<template>
  <div class="attributes" :id="fieldId" tabindex="-1">
    <p v-if="errorFor('')" class="text-negative">{{ errorFor('') }}</p>
    <div class="attributes-heading">
      <h3>{{ label }}</h3>
      <q-btn v-if="!readonly" flat no-caps color="primary" icon="add" :label="'Add ' + label.toLowerCase().slice(0, -1)" @click="add" />
    </div>
    <p v-if="!attributes.length">No {{ label.toLowerCase() }} defined.</p>
    <div v-for="(attribute, index) in attributes" :key="index" class="attribute-row">
      <q-input outlined dense label="Name" :for="fieldId + '.' + index + '.name'"
        :error="!!errorFor('.' + index + '.name')" :error-message="errorFor('.' + index + '.name')" :model-value="attribute.name" :readonly="readonly"
        @update:model-value="update(index, { name: String($event ?? '') })" />
      <q-input outlined dense label="Artifact type" :for="fieldId + '.' + index + '.type'"
        :error="!!errorFor('.' + index + '.type')" :error-message="errorFor('.' + index + '.type')" :model-value="attribute.type" :readonly="readonly"
        @update:model-value="update(index, { type: String($event ?? '').toUpperCase() })" />
      <q-input outlined dense type="number" label="Index" :model-value="attribute.index" :readonly="readonly"
        @update:model-value="update(index, { index: Number($event ?? 0) })" />
      <div class="attribute-options">
        <q-checkbox dense label="Key" :model-value="attribute.key" :disable="readonly"
          @update:model-value="update(index, { key: $event })" />
        <q-checkbox dense label="Optional" :id="fieldId + '.' + index + '.optional'"
          :class="{ 'text-negative': errorFor('.' + index + '.optional') }"
          :aria-describedby="errorFor('.' + index + '.optional') ? fieldId + '.' + index + '.optional-error' : undefined" :model-value="attribute.optional" :disable="readonly"
          @update:model-value="update(index, { optional: $event })" />
        <small v-if="errorFor('.' + index + '.optional')" :id="fieldId + '.' + index + '.optional-error'" class="text-negative">
          {{ errorFor('.' + index + '.optional') }}
        </small>
        <q-btn v-if="!readonly" flat round dense icon="delete_outline" color="negative"
          :aria-label="'Remove ' + (attribute.name || label.toLowerCase().slice(0, -1))" @click="remove(index)" />
      </div>
    </div>
  </div>
</template>

<style scoped>
.attributes { min-width: 0; border-top: 1px solid var(--klab-border); padding-top: 8px; }
.attributes-heading { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 6px; min-height: 36px; }
.attributes h3 { margin: 0; font-size: 1rem; line-height: 1.4; font-weight: 650; }
.attributes p { margin: 4px 0 0; color: var(--klab-muted); }
.attribute-row { display: grid; grid-template-columns: minmax(0, 2fr) minmax(0, 1fr) minmax(70px, .55fr) auto; gap: 10px; align-items: center; padding: 8px 0; }
.attribute-options { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; }
@media (max-width: 780px) {
  .attribute-row { grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); }
}
@media (max-width: 480px) {
  .attribute-row { grid-template-columns: minmax(0, 1fr); }
}
</style>
