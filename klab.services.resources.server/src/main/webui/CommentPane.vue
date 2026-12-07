<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from "vue";
import type { DashboardContext } from "@klab-dashboard/types";
import type { ReviewGlyph, Source } from "@klab-dashboard/workspaces/model";
import type { ReviewAnchor } from "@klab-dashboard/workspaces/project-review";
import { reviewError } from "@klab-dashboard/services/review-errors";

interface CommentMessage { id: string; author: string; timestamp: string; text: string }
interface CommentAnchor { revision: string; start: number; end: number }
interface CommentThread {
  id: string;
  anchor?: CommentAnchor;
  original: CommentMessage;
  replies: CommentMessage[];
  resolution?: { author: string; timestamp: string };
}
interface Entry { thread: CommentThread; canResolve: boolean }

const props = defineProps<{
  context: DashboardContext;
  endpoint: string;
  canComment: boolean;
  source?: Source;
  dirty: boolean;
  visibleLines?: [number, number];
  selection: () => ReviewAnchor | undefined;
  jump: (start: number, end: number) => void;
}>();
const emit = defineEmits<{ changed: []; glyphs: [ReviewGlyph[]] }>();
const entries = ref<Entry[]>([]);
const history = ref(false);
const draft = ref("");
const selection = ref<CommentAnchor>();
const replyTo = ref("");
const reply = ref("");
const error = ref("");
const loading = ref(false);
const busy = ref(false);
const list = ref<HTMLElement>();
let request = 0;

const lineStarts = computed(() => {
  const starts = [0];
  const text = props.source?.text ?? "";
  for (const match of text.matchAll(/\r\n|\r|\n/g)) starts.push(match.index + match[0].length);
  return starts;
});
function line(thread: CommentThread) {
  const anchor = thread.anchor;
  if (!anchor || !props.source || props.dirty || anchor.revision !== props.source.revision) return;
  let low = 0, high = lineStarts.value.length;
  while (low + 1 < high) {
    const middle = Math.floor((low + high) / 2);
    if (lineStarts.value[middle] <= anchor.start) low = middle;
    else high = middle;
  }
  return low + 1;
}
const threads = computed(() => entries.value.map(({ thread, canResolve }) => ({ thread, canResolve, line: line(thread) }))
  .sort((left, right) => (left.line ?? Infinity) - (right.line ?? Infinity)));
const glyphs = computed(() => threads.value.flatMap(({ thread, line }) => !thread.resolution && line
  ? [{ id: thread.id, line, tooltip: "Comment by " + thread.original.author }] : []));
watch(glyphs, value => emit("glyphs", value), { immediate: true });

function reveal(id: string) {
  const container = list.value;
  const item = container?.querySelector<HTMLElement>('[data-thread="' + CSS.escape(id) + '"]');
  if (!container || !item) return;
  const frame = container.getBoundingClientRect();
  const bounds = item.getBoundingClientRect();
  if (bounds.top < frame.top || bounds.bottom > frame.bottom)
    container.scrollTop += bounds.top - frame.top;
}
watch([() => props.visibleLines, threads], async ([range]) => {
  if (!range) return;
  const first = threads.value.find(entry => entry.line !== undefined && entry.line >= range[0] && entry.line <= range[1]);
  if (first) { await nextTick(); reveal(first.thread.id); }
}, { flush: "post" });

function endpoint(action = "") {
  const [base, query] = props.endpoint.split("?", 2);
  return base + action + "?" + query;
}
async function refresh() {
  const generation = ++request;
  loading.value = true;
  error.value = "";
  try {
    const result = await props.context.api.get<Entry[]>(props.endpoint + (history.value ? "&includeResolved=true" : ""));
    if (generation === request) entries.value = result;
  } catch (reason) {
    if (generation === request) error.value = reviewError(reason);
  } finally {
    if (generation === request) loading.value = false;
  }
}
watch(history, refresh, { immediate: true });
onBeforeUnmount(() => { request++; });

async function write(action: string, body: unknown, onSuccess: () => void) {
  if (busy.value) return;
  busy.value = true;
  error.value = "";
  try {
    const result = await props.context.api.request<Entry>(endpoint(action), {
      method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body), includeProblemDetail: true,
    });
    entries.value = entries.value.filter(entry => entry.thread.id !== result.thread.id);
    if (history.value || !result.thread.resolution) entries.value.push(result);
    onSuccess();
    emit("changed");
  } catch (reason) { error.value = reviewError(reason); }
  finally { busy.value = false; }
}
function attach() {
  const range = props.selection();
  if (range && props.source && !props.dirty)
    selection.value = { start: range.start, end: range.end, revision: props.source.revision };
}
function post() {
  if (!props.canComment || !draft.value.trim()) return;
  void write("", { text: draft.value, anchor: selection.value }, () => {
    draft.value = "";
    selection.value = undefined;
  });
}
function postReply(id: string) {
  if (!props.canComment || !reply.value.trim()) return;
  void write("/" + id + "/replies", { text: reply.value }, () => { reply.value = replyTo.value = ""; });
}
function resolve(id: string) {
  void write("/" + id + "/resolve", {}, () => {
    if (replyTo.value === id) reply.value = replyTo.value = "";
  });
}
function discard() { draft.value = reply.value = replyTo.value = ""; selection.value = undefined; }
defineExpose({ reveal, discard, isDirty: () => Boolean(draft.value.trim() || reply.value.trim()), isBusy: () => busy.value });
</script>

<template>
  <section class="discussion" aria-label="Comments">
    <header class="discussion-controls">
      <h3>Comments</h3>
      <label><input v-model="history" type="checkbox" :disabled="busy"/> Show resolved</label>
      <button type="button" aria-label="Refresh comments" :disabled="busy || loading" @click="refresh">
        <q-icon name="refresh" size="16px"/>
      </button>
    </header>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-else-if="loading" role="status">Loading comments…</p>
    <form v-if="canComment" class="discussion-form" @submit.prevent="post">
      <label>New comment <textarea v-model="draft" rows="2" maxlength="16000" :disabled="busy"/></label>
      <div class="discussion-controls">
        <button v-if="source && !selection" type="button" :disabled="dirty || busy" @click="attach">Attach selection</button>
        <button v-else-if="selection" type="button" @click="selection = undefined">Remove selection</button>
        <button type="submit" :disabled="busy || loading || !draft.trim()">Post comment</button>
      </div>
    </form>
    <div ref="list" class="discussion-threads">
      <p v-if="!loading && !threads.length">{{ history ? "No comments yet." : "No open comments." }}</p>
      <article v-for="entry in threads" :key="entry.thread.id" :data-thread="entry.thread.id">
        <header class="discussion-controls">
          <strong>{{ entry.thread.original.author }}</strong>
          <time :datetime="entry.thread.original.timestamp">{{ entry.thread.original.timestamp.replace("T", " ").slice(0, 16) }}</time>
          <button v-if="entry.line && entry.thread.anchor" type="button"
                  @click="jump(entry.thread.anchor.start, entry.thread.anchor.end)">Line {{ entry.line }}</button>
        </header>
        <p>{{ entry.thread.original.text }}</p>
        <ol v-if="entry.thread.replies.length">
          <li v-for="message in entry.thread.replies" :key="message.id">
            <strong>{{ message.author }}</strong>
            <time :datetime="message.timestamp">{{ message.timestamp.replace("T", " ").slice(0, 16) }}</time>
            <p>{{ message.text }}</p>
          </li>
        </ol>
        <p v-if="entry.thread.resolution">Resolved by {{ entry.thread.resolution.author }}
          <time :datetime="entry.thread.resolution.timestamp">{{ entry.thread.resolution.timestamp.replace("T", " ").slice(0, 16) }}</time>
        </p>
        <div v-else class="discussion-controls">
          <button v-if="canComment && replyTo !== entry.thread.id" type="button" :disabled="busy || Boolean(reply.trim())"
                  @click="replyTo = entry.thread.id">Reply</button>
          <button v-if="entry.canResolve" type="button" :disabled="busy" @click="resolve(entry.thread.id)">Resolve</button>
        </div>
        <form v-if="replyTo === entry.thread.id && !entry.thread.resolution" class="discussion-form" @submit.prevent="postReply(entry.thread.id)">
          <label>Reply <textarea v-model="reply" rows="2" maxlength="16000" :disabled="busy"/></label>
          <div class="discussion-controls">
            <button type="submit" :disabled="busy || !reply.trim()">Post reply</button>
            <button type="button" :disabled="busy" @click="reply = replyTo = ''">Cancel</button>
          </div>
        </form>
      </article>
    </div>
  </section>
</template>

<style scoped>
.discussion { display: flex; flex-direction: column; flex: 1; min-height: 0; gap: 8px; overflow-wrap: anywhere; }
.discussion-controls { display: flex; flex-wrap: wrap; align-items: baseline; gap: 8px; }
.discussion-controls h3 { margin: 0 auto 0 0; }
.discussion-threads { flex: 1; min-height: 0; overflow: auto; }
.discussion-threads article { border-block-start: 1px solid var(--klab-border); padding: 10px 0; }
.discussion-form label { display: grid; gap: 4px; }
.discussion-form textarea { width: 100%; resize: vertical; font: inherit; margin-block-end: 6px; }
.discussion time { color: var(--klab-muted); font-size: 12px; }
.discussion p { white-space: pre-wrap; margin: 6px 0; }
.discussion ol { border-inline-start: 1px solid var(--klab-border); list-style: none; padding-inline-start: 12px; }
.discussion li time { margin-inline-start: 8px; }
</style>
