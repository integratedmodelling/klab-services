<script setup lang="ts">
import { shallowRef, ref, watch } from "vue";
import { QMenu } from "quasar";
import type { AuthState } from "@klab-dashboard/services/auth";
import { submittedTextHistory } from "./submitted-text-history";

const props = defineProps<{ auth: AuthState; field?: string }>();
const emit = defineEmits<{ use: [value: string] }>();
const anchor = shallowRef<HTMLInputElement | HTMLTextAreaElement>();
const options = shallowRef<string[]>([]);
const open = ref(false);
const menu = ref<HTMLElement>();
watch(() => [props.auth.authenticated, props.auth.username, props.field], () => { open.value = false; });

function show(event: KeyboardEvent) {
  if (!props.field || event.isComposing || !event.ctrlKey || event.altKey || event.shiftKey
      || event.code !== "Space") return;
  const input = event.target;
  if (!(input instanceof HTMLTextAreaElement || input instanceof HTMLInputElement)
      || input.readOnly || input.matches(":disabled")) return;
  const entries = submittedTextHistory(props.auth).recent(props.field);
  if (!entries.length) return;
  event.preventDefault();
  event.stopPropagation();
  anchor.value = input;
  options.value = entries;
  open.value = true;
}

function preview(value: string) {
  const line = value.trim().replace(/\s+/g, " ");
  return line.length > 100 ? line.slice(0, 100) + "…" : line;
}

function navigate(event: KeyboardEvent) {
  if (event.key !== "ArrowDown" && event.key !== "ArrowUp") return;
  const items = Array.from(menu.value?.querySelectorAll<HTMLButtonElement>("button") ?? []);
  if (!items.length) return;
  event.preventDefault();
  const current = items.indexOf(document.activeElement as HTMLButtonElement);
  const step = event.key === "ArrowDown" ? 1 : -1;
  items[(current + step + items.length) % items.length]?.focus();
}

function select(value: string) {
  emit("use", value);
  open.value = false;
}
</script>

<template>
  <div class="submitted-text-field" :title="field ? 'Ctrl+Space for recent submissions' : undefined"
    @keydown="show">
    <slot />
    <q-menu v-if="anchor" v-model="open" :target="anchor" no-parent-event anchor="bottom start" self="top start"
      @show="menu?.querySelector('button')?.focus()">
      <div ref="menu" class="submitted-text-menu" role="group" aria-label="Recent submissions" @keydown="navigate">
        <p>Recent submissions</p>
        <button v-for="value in options" :key="value" type="button" @click="select(value)">
          {{ preview(value) }}
        </button>
      </div>
    </q-menu>
  </div>
</template>

<style scoped>
.submitted-text-field { min-width: 0; }
.submitted-text-menu { min-width: min(15rem, 85vw); max-width: min(28rem, 85vw); padding: 4px; background: var(--klab-surface); }
.submitted-text-menu p { margin: 4px 8px; color: var(--klab-muted); font-weight: 600; font-size: .82rem; }
.submitted-text-menu button {
  display: block; width: 100%; padding: 8px; border: 0; background: transparent; color: var(--klab-ink);
  text-align: start; font: inherit; overflow-wrap: anywhere; cursor: pointer;
}
.submitted-text-menu button:hover, .submitted-text-menu button:focus-visible { background: var(--klab-selection); }
.submitted-text-menu button:focus-visible { outline: 2px solid var(--klab-action); outline-offset: -2px; }
</style>
