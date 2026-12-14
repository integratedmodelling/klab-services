<script setup lang="ts">
import { computed, ref, useId, watch } from "vue";
import type { DigitalTwinDefinition, TwinInitializationPlan } from "@klab-dashboard/workspaces/model";

defineProps<{ editable: boolean; behaviors: string[]; plan?: TwinInitializationPlan; checking: boolean; previewError: string; authoring?: boolean }>();
defineEmits<{ preview: [] }>();
const definition = defineModel<DigitalTwinDefinition | null>({ required: true });
const dependencyText = ref("");
const id = useId();
const mode = computed(() => definition.value?.template?.hierarchical ? "hierarchical"
  : definition.value?.template ? "template" : definition.value ? "direct" : "none");
const timeoutPolicy = (policy: string | null | undefined) => policy === "IDLE_TIMEOUT" || policy === "REINITIALIZED_ON_TIMEOUT";
const policies = [
  ["EXPLICIT_ACTION", "Until explicitly deleted"], ["IDLE_TIMEOUT", "Delete after inactivity"],
  ["REINITIALIZED_ON_TIMEOUT", "Reset after inactivity"], ["SERVICE_SHUTDOWN", "Until Runtime shuts down"],
  ["ONE_OFF", "Until the scope ends"],
];

function field(event: Event) { return (event.target as HTMLInputElement).value; }
function parseDependencies(value: string) { return value.split(/[\s,]+/).filter(Boolean); }
function patch(change: Partial<DigitalTwinDefinition>) {
  if (definition.value) definition.value = { ...definition.value, ...change };
}
function changeDependencies(event: Event) {
  dependencyText.value = field(event);
  patch({ dependencies: parseDependencies(dependencyText.value) });
}
watch(() => definition.value?.dependencies, projects => {
  const typed = parseDependencies(dependencyText.value);
  if (!projects || typed.length !== projects.length || typed.some((project, index) => project !== projects[index])) {
    dependencyText.value = projects?.join("\n") ?? "";
  }
}, { immediate: true });
function changeMode(event: Event) {
  const choice = field(event);
  const { name, description, behaviorUrn, publicationDraft, dependencies } = definition.value ?? {};
  const template = definition.value?.template ?? { idleTimeoutMinutes: 60, persistentUsers: [], persistentGroups: [] };
  definition.value = choice === "none" ? null : choice === "template" || choice === "hierarchical"
    ? { name, description, behaviorUrn, publicationDraft, dependencies, template: { ...template, hierarchical: choice === "hierarchical" } }
    : { name, description, behaviorUrn, publicationDraft, dependencies, persistence: "EXPLICIT_ACTION" };
}
function patchPublication(change: { title?: string; summary?: string }) {
  patch({ publicationDraft: { title: "", ...definition.value?.publicationDraft, ...change } });
}
function changePersistence(event: Event) {
  const persistence = field(event);
  const timeout = timeoutPolicy(persistence) ? definition.value?.idleTimeoutMinutes ?? 60 : null;
  patch({ persistence, idleTimeoutMinutes: timeout });
}
function changeTimeout(event: Event) {
  const value = (event.target as HTMLInputElement).valueAsNumber;
  const idleTimeoutMinutes = Number.isFinite(value) ? value : null;
  const template = definition.value?.template;
  patch(template ? { template: { ...template, idleTimeoutMinutes } } : { idleTimeoutMinutes });
}
function changePrincipals(key: "persistentUsers" | "persistentGroups", event: Event) {
  const template = definition.value?.template;
  if (!template) return;
  const names = field(event).split(/[\n,]/).map(value => value.trim()).filter(Boolean);
  patch({ template: { ...template, [key]: [...new Set(names)].sort() } });
}
</script>

<template>
  <section class="twin-settings" :aria-labelledby="`${id}-title`">
    <h4 :id="`${id}-title`">Digital twin deployment</h4>
    <label>Deployment mode
      <select :value="mode" :disabled="!editable" @change="changeMode">
        <option v-if="!authoring" value="none">Disabled</option>
        <option value="direct">Digital twin</option>
        <option value="template">Independent template</option>
        <option value="hierarchical">Hierarchical template</option>
      </select>
    </label>
    <p v-if="mode === 'hierarchical'">You maintain a live parent twin. Visitors can read its current and future
      observations and receive events. Each visitor’s changes stay in their own sandbox.</p>
    <p v-else-if="mode === 'template'">Run initialization separately for each visitor.</p>
    <template v-if="definition">
      <label>Display name <input :value="definition.name ?? ''" :disabled="!editable" @input="patch({ name: field($event) })"/></label>
      <label>Description <textarea :value="definition.description ?? ''" :disabled="!editable" rows="2" @input="patch({ description: field($event) })"/></label>
      <label>Behavior URN
        <input :value="definition.behaviorUrn ?? ''" :list="`${id}-behaviors`" :disabled="!editable"
               @input="patch({ behaviorUrn: field($event) })"/>
        <datalist :id="`${id}-behaviors`"><option v-for="urn in behaviors" :key="urn" :value="urn"/></datalist>
      </label>
      <label>Dependency project URNs
        <textarea :value="dependencyText" :disabled="!editable" rows="2" @input="changeDependencies" />
      </label>
      <label v-if="!definition.publicationDraft">
        <button type="button" class="twin-preview" :disabled="!editable" @click="patchPublication({ title: '' })">
          Add public view draft
        </button>
      </label>
      <template v-else>
        <label>Suggested public title
          <input :value="definition.publicationDraft.title" :disabled="!editable" maxlength="120"
                 @input="patchPublication({ title: field($event) })" />
        </label>
        <label>Suggested public summary
          <textarea :value="definition.publicationDraft.summary ?? ''" :disabled="!editable" maxlength="2000"
                    rows="2" @input="patchPublication({ summary: field($event) })" />
        </label>
        <small>The Runtime owner can review and publish this draft after deployment.</small>
        <button type="button" class="twin-preview" :disabled="!editable" @click="patch({ publicationDraft: null })">
          Remove public view draft
        </button>
      </template>
      <div v-if="!definition.template" class="twin-field">
        <label :for="`${id}-persistence`">Persistence</label>
        <select :id="`${id}-persistence`" :value="definition.persistence ?? 'EXPLICIT_ACTION'" :disabled="!editable" @change="changePersistence">
          <option v-for="[value, label] in policies" :key="value" :value="value">{{ label }}</option>
        </select>
      </div>
      <label v-if="definition.template || timeoutPolicy(definition.persistence)">Idle timeout (minutes)
        <input type="number" min="1" max="2147483647" step="1" required :disabled="!editable"
               :value="(definition.template ? definition.template.idleTimeoutMinutes : definition.idleTimeoutMinutes) ?? ''"
               @input="changeTimeout"/>
      </label>
      <template v-if="definition.template">
        <label>Users allowed to keep their twins
          <textarea :value="definition.template.persistentUsers.join('\n')" rows="2" :disabled="!editable"
                    @change="changePrincipals('persistentUsers', $event)"/>
        </label>
        <label>Groups allowed to keep their twins
          <textarea :value="definition.template.persistentGroups.join('\n')" rows="2" :disabled="!editable"
                    @change="changePrincipals('persistentGroups', $event)"/>
        </label>
        <small>Enter one name per line or use commas.</small>
      </template>
      <button v-if="!authoring" type="button" class="twin-preview" :disabled="checking" @click="$emit('preview')">
        {{ checking ? "Checking initialization…" : "Check saved initialization" }}
      </button>
      <p v-if="previewError" role="alert">{{ previewError }}</p>
      <div v-else-if="plan" aria-live="polite">
        <p v-if="!plan.rootPresent">{{ plan.rootNamespace ? `Root namespace ${plan.rootNamespace} is absent.` : "This project name has no root namespace." }}</p>
        <template v-else>
          <p>{{ plan.rootNamespace }}</p>
          <ul v-if="plan.diagnostics.length" role="alert">
            <li v-for="item in plan.diagnostics" :key="`${item.offset}-${item.message}`">{{ item.message }} <small v-if="item.offset >= 0">Character {{ item.offset + 1 }}</small></li>
          </ul>
          <ol v-else-if="plan.steps.length">
            <li v-for="step in plan.steps" :key="`${step.offset}-${step.urn}`">{{ step.urn }} <small>{{ step.kind.toLowerCase() }} · order {{ step.order }}</small></li>
          </ol>
          <p v-else>No initialization declarations.</p>
        </template>
      </div>
    </template>
  </section>
</template>

<style scoped>
.twin-settings { display: grid; gap: 8px; max-width: 46rem; margin-block: 16px; }
.twin-settings h4, .twin-settings p { margin: 0; }
.twin-settings h4 { font-size: 1rem; font-weight: 650; line-height: 1.4; }
.twin-settings label, .twin-field { display: grid; gap: 4px; }
.twin-settings :is(input, select, textarea) { width: 100%; color: inherit; background: var(--klab-surface); border: 1px solid var(--klab-field-border); border-radius: var(--klab-radius); padding: 6px 8px; font: inherit; }
.twin-settings textarea { resize: vertical; }
.twin-settings small { color: var(--klab-muted); }
.twin-preview { justify-self: start; }
</style>
