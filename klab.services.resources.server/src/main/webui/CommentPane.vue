<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from "vue";
import type { DashboardContext } from "@klab-dashboard/types";
import type { ReviewGlyph, Source } from "@klab-dashboard/workspaces/model";
import { reviewError } from "@klab-dashboard/services/review-errors";

interface CommentMessage { id: string; author: string; timestamp: string; text: string }
interface StatementLocation { revision: string; label: string; start: number; end: number }
interface CommentThread {
  id: string;
  statementUrn?: string;
  original: CommentMessage;
  replies: CommentMessage[];
  resolution?: { author: string; timestamp: string };
}
interface Entry { thread: CommentThread; canResolve: boolean; orphaned: boolean; statement?: StatementLocation }

const props = defineProps<{
  context: DashboardContext;
  endpoint: string;
  canComment: boolean;
  source?: Source;
  dirty: boolean;
  visibleLines?: [number, number];
  statementLine?: string;
  cursor: () => { revision: string; offset: number } | undefined;
  jump: (start: number, end: number) => void;
}>();
const emit = defineEmits<{ changed: []; glyphs: [ReviewGlyph[]] }>();
const entries = ref<Entry[]>([]);
const history = ref(false);
const draft = ref("");
const showOrphaned = ref(false);
const expanded = ref(new Set<string>());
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
function lineAt(offset: number) {
  let low = 0, high = lineStarts.value.length;
  while (low + 1 < high) {
    const middle = Math.floor((low + high) / 2);
    if (lineStarts.value[middle] <= offset) low = middle;
    else high = middle;
  }
  return low + 1;
}
const threads = computed(() => entries.value.map(entry => {
  const statement = entry.statement;
  const lines: [number, number] | undefined = statement && !props.dirty && statement.revision === props.source?.revision
    ? [lineAt(statement.start), lineAt(statement.end - 1)] : undefined;
  return { ...entry, lines };
}).sort((left, right) => (left.lines?.[0] ?? Infinity) - (right.lines?.[0] ?? Infinity)));
const glyphs = computed(() => threads.value.flatMap(({ thread, lines }) => !thread.resolution && lines
  ? [{ id: thread.id, line: lines[0], tooltip: "Comment by " + thread.original.author }] : []));
watch(glyphs, value => emit("glyphs", value), { immediate: true });

function scrollToThread(id: string) {
  const container = list.value;
  const item = container?.querySelector<HTMLElement>('[data-thread="' + CSS.escape(id) + '"]');
  if (!container || !item) return;
  const frame = container.getBoundingClientRect();
  const bounds = item.getBoundingClientRect();
  if (bounds.top < frame.top || bounds.bottom > frame.bottom)
    container.scrollTop += bounds.top - frame.top;
}
function isOpen(id: string) { return expanded.value.has(id) || replyTo.value === id; }
function toggle(id: string) {
  if (replyTo.value === id) return;
  if (expanded.value.has(id)) expanded.value.delete(id);
  else expanded.value.add(id);
}
async function reveal(id: string) {
  expanded.value.add(id);
  await nextTick();
  scrollToThread(id);
}
watch([() => props.visibleLines, threads], async ([range], previous) => {
  if (!range || props.dirty) return;
  const showing = threads.value.filter(entry => entry.lines && entry.lines[0] <= range[1] && entry.lines[1] >= range[0]);
  const arriving = new Set(showing.map(entry => entry.thread.id));
  const previousRange = previous[0];
  const previousEntries = previous[1] ?? [];
  const departing = new Set(previousRange ? previousEntries.filter(entry => entry.lines
    && entry.lines[0] <= previousRange[1] && entry.lines[1] >= previousRange[0]).map(entry => entry.thread.id) : []);
  const focused = document.activeElement?.closest<HTMLElement>("[data-thread]")?.dataset.thread;
  for (const id of departing) if (!arriving.has(id) && id !== focused) expanded.value.delete(id);
  const added = showing.filter(entry => !departing.has(entry.thread.id));
  for (const entry of added) expanded.value.add(entry.thread.id);
  if (added.length && !replyTo.value && !list.value?.contains(document.activeElement)) {
    await nextTick();
    scrollToThread(added[0].thread.id);
  }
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
    const result = await props.context.api.get<Entry[]>(props.endpoint
      + (history.value ? "&includeResolved=true" : "") + (showOrphaned.value ? "&includeOrphaned=true" : ""));
    if (generation === request) entries.value = result;
  } catch (reason) {
    if (generation === request) error.value = reviewError(reason);
  } finally {
    if (generation === request) loading.value = false;
  }
}
watch([history, showOrphaned, () => props.source?.revision], refresh, { immediate: true });
onBeforeUnmount(() => { request++; });

async function write(action: string, body: unknown, onSuccess: (entry: Entry) => void) {
  if (busy.value) return;
  busy.value = true;
  error.value = "";
  try {
    const result = await props.context.api.request<Entry>(endpoint(action), {
      method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body), includeProblemDetail: true,
    });
    entries.value = entries.value.filter(entry => entry.thread.id !== result.thread.id);
    if ((history.value || !result.thread.resolution) && (showOrphaned.value || !result.orphaned)) entries.value.push(result);
    onSuccess(result);
    emit("changed");
  } catch (reason) { error.value = reviewError(reason); }
  finally { busy.value = false; }
}
function post() {
  if (!props.canComment || !draft.value.trim() || props.dirty) return;
  const cursor = props.source ? props.cursor() : undefined;
  if (props.source && !cursor) {
    error.value = "Wait for the editor to finish opening before posting.";
    return;
  }
  void write("", { text: draft.value, cursor }, entry => {
    draft.value = "";
    void reveal(entry.thread.id);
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
function discard() { draft.value = reply.value = replyTo.value = ""; }
defineExpose({ reveal, discard, isDirty: () => Boolean(draft.value.trim() || reply.value.trim()), isBusy: () => busy.value });
</script>

<template>
  <section class="discussion" aria-label="Comments">
    <div class="discussion-controls discussion-filters">
      <label><input v-model="history" type="checkbox" :disabled="busy"/> Show resolved</label>
      <label v-if="source"><input v-model="showOrphaned" type="checkbox" :disabled="busy"/> Show orphaned</label>
      <button type="button" aria-label="Refresh comments" :disabled="busy || loading" @click="refresh">
        <q-icon name="refresh" size="16px"/>
      </button>
    </div>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-else-if="loading" role="status">Loading comments…</p>
    <form v-if="canComment" class="discussion-form" @submit.prevent="post">
      <label for="workspace-comment-draft">New comment</label>
      <p v-if="source?.document.urn || statementLine" id="workspace-comment-target" class="discussion-target"
         :title="statementLine || source?.document.urn">{{ statementLine || source?.document.urn }}</p>
      <textarea id="workspace-comment-draft" v-model="draft" rows="2" maxlength="16000" :disabled="busy"
                :aria-describedby="source?.document.urn || statementLine ? 'workspace-comment-target' : undefined"/>
      <div class="discussion-controls">
        <span v-if="dirty" class="discussion-meta">Save the document before posting.</span>
        <button type="submit" :disabled="dirty || busy || loading || !draft.trim()">Post comment</button>
      </div>
    </form>
    <div ref="list" class="discussion-threads">
      <p v-if="!loading && !threads.length">{{ history || showOrphaned ? "No matching comments." : "No open comments." }}</p>
      <article v-for="entry in threads" :key="entry.thread.id" :data-thread="entry.thread.id">
        <button type="button" class="discussion-summary" :aria-expanded="isOpen(entry.thread.id)"
                :aria-controls="'comment-' + entry.thread.id" @click="toggle(entry.thread.id)">
          <q-icon :name="isOpen(entry.thread.id) ? 'expand_more' : 'chevron_right'" size="17px"/>
          <span class="discussion-summary-text">
            <strong :title="entry.thread.statementUrn">{{ entry.statement?.label || entry.thread.statementUrn || (source ? "Document" : "Project") }}</strong>
            <span class="discussion-meta">{{ entry.thread.original.author }}<template v-if="entry.orphaned"> · Orphaned</template><template v-if="entry.thread.resolution"> · Resolved</template></span>
            <span v-if="!isOpen(entry.thread.id)" class="discussion-preview">{{ entry.thread.original.text }}</span>
          </span>
        </button>
        <div v-show="isOpen(entry.thread.id)" :id="'comment-' + entry.thread.id" class="discussion-body">
          <div class="discussion-controls">
            <time :datetime="entry.thread.original.timestamp">{{ entry.thread.original.timestamp.replace("T", " ").slice(0, 16) }}</time>
            <button v-if="entry.lines && entry.statement" type="button"
                    @click="jump(entry.statement.start, entry.statement.end)">Go to statement</button>
          </div>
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
        </div>
      </article>
    </div>
  </section>
</template>

<style scoped>
.discussion { display: flex; flex-direction: column; flex: 1; min-height: 0; gap: 8px; overflow-wrap: anywhere; }
.discussion-controls { display: flex; flex-wrap: wrap; align-items: baseline; gap: 8px; }
.discussion-filters { align-items: center; }
.discussion-filters label { display: inline-flex; gap: 5px; align-items: center; }
.discussion-filters button { margin-inline-start: auto; }
.discussion-threads { flex: 1; min-height: 0; overflow: auto; }
.discussion-threads article { border-block-start: 1px solid var(--klab-border); }
.discussion .discussion-summary {
  display: flex; width: 100%; align-items: flex-start; justify-content: flex-start; gap: 6px;
  padding: 8px 4px; background: transparent; border: 0; text-align: start;
}
.discussion-summary:hover, .discussion-summary[aria-expanded="true"] { background: var(--klab-selection); }
.discussion-summary:focus-visible { outline: 2px solid var(--klab-action); outline-offset: -2px; }
.discussion-summary-text { display: grid; min-width: 0; gap: 2px; }
.discussion-summary-text strong, .discussion-preview { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.discussion-body { padding: 8px 8px 12px 27px; }
.discussion-form label { display: grid; gap: 4px; }
.discussion-form textarea { width: 100%; resize: vertical; font: inherit; margin-block-end: 6px; }
.discussion time, .discussion-meta { color: var(--klab-muted); font-size: 12px; }
.discussion p { white-space: pre-wrap; margin: 6px 0; }
.discussion .discussion-target {
  color: var(--klab-muted); font: 12px/1.5 var(--klab-mono);
  margin: 2px 0 6px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}
.discussion ol { border-inline-start: 1px solid var(--klab-border); list-style: none; padding-inline-start: 12px; }
.discussion li time { margin-inline-start: 8px; }
@media (pointer: coarse) {
  .discussion .discussion-summary, .discussion-filters label { min-height: 44px; }
}
</style>
