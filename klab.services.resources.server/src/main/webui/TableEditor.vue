<script setup lang="ts">
import { onMounted, onBeforeUnmount, ref, watch } from "vue";
import { mountTableEditor } from "../../../../klab.core.common/src/main/resources/klab/table-editor.js";
import type { ServiceApi } from "@klab-dashboard/services/api";
import { catalogApi } from "./resource-catalog";

const props = defineProps<{
  api: ServiceApi; adapter: string; urn?: string; parameters: Record<string,unknown>;
  schema?: string; filename?: string; file?: File; readonly: boolean; locked: boolean
}>();
const emit = defineEmits<{ change: [values: Record<string,string>] }>();
const host = ref<HTMLElement>();
let editor: ReturnType<typeof mountTableEditor> | undefined;
onMounted(() => {
  editor = mountTableEditor(host.value!, {
    adapter: props.adapter, parameters: props.parameters, schema: props.schema,
    filename: props.file?.name ?? props.filename, readOnly: props.readonly, autoRead: !!props.file
  }, values => emit("change",values), (parameters,invocation) => catalogApi(props.api).previewTable({
    adapter: props.adapter, existingUrn: props.urn ?? null, parameters, invocation
  },props.file));
  editor.lock(props.locked);
});
watch(() => props.locked, value => editor?.lock(value));
watch(() => props.file, file => editor?.setFile(file?.name ?? props.filename ?? ""));
onBeforeUnmount(() => editor?.destroy());
</script>

<template>
  <div ref="host" class="table-editor" />
</template>
