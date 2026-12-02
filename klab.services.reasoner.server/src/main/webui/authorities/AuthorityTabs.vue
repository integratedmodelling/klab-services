<script setup lang="ts">
const props = defineProps<{
  label: string;
  panel: string;
  tabs: { id: string; title: string }[];
  selected: string;
}>();
const emit = defineEmits<{ select: [id: string] }>();

function navigate(event: KeyboardEvent, index: number) {
  const last = props.tabs.length - 1;
  let next: number;
  switch (event.key) {
    case "ArrowRight": next = index === last ? 0 : index + 1; break;
    case "ArrowLeft": next = index === 0 ? last : index - 1; break;
    case "Home": next = 0; break;
    case "End": next = last; break;
    default: return;
  }
  event.preventDefault();
  const button = event.currentTarget as HTMLButtonElement;
  button.parentElement?.querySelectorAll<HTMLButtonElement>('[role="tab"]')[next]?.focus();
  emit("select", props.tabs[next].id);
}
</script>
<template>
  <div class="tabs" role="tablist" :aria-label="label">
    <button v-for="(tab, index) in tabs" :key="tab.id" type="button" role="tab"
      :id="panel + '-' + tab.id" :aria-controls="panel" :aria-selected="tab.id === selected"
      :tabindex="tab.id === selected ? 0 : -1" @click="emit('select', tab.id)" @keydown="navigate($event, index)">
      {{ tab.title }}
    </button>
  </div>
</template>
<style scoped>
.tabs { display: flex; gap: .25rem; flex-wrap: wrap; border-bottom: 1px solid var(--klab-border); }
.tabs button { font: inherit; background: transparent; color: var(--klab-muted); min-height: 44px;
  padding: .5rem .85rem; border: 0; border-bottom: 3px solid transparent; overflow-wrap: anywhere; cursor: pointer; }
.tabs button:hover { color: var(--klab-ink); background: var(--klab-surface-alt); }
.tabs button[aria-selected=true] { border-color: var(--klab-action); color: var(--klab-action); font-weight: 600; }
.tabs button:focus-visible { outline: 2px solid var(--klab-action); outline-offset: -3px; }
</style>
