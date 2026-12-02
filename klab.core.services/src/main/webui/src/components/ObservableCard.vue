<script setup lang="ts">
import "../styles/theme.css";
import "../knowledge/knowledge.css";
import { computed, ref, watch } from "vue";
import { conceptReference, conceptLabel, conceptDocumentation, conceptMetadata, semanticColor, type Concept } from "../knowledge/model";
import { formatExpression, type AuthorityTerms } from "../knowledge/authorityTerms";
import { copyText } from "../knowledge/clipboard";
import { documentationMarkdown } from "../knowledge/markdown";
const props = withDefaults(defineProps<{
  concept: Concept;
  terms?: AuthorityTerms;
  relationships?: { label: string; concept: Concept; incoming?: boolean }[];
}>(), { relationships: () => [] });
const emit = defineEmits<{ select: [string] }>();
const documentation = computed(() => documentationMarkdown(conceptDocumentation(props.concept)));
const reference = computed(() => conceptReference(props.concept, props.terms));
const source = computed(() => formatExpression(props.concept.urn, props.terms, "source"));
const canonicalOnly = computed(() => reference.value !== source.value && source.value === props.concept.urn);
const card = ref<HTMLElement>(), copyStatus = ref("");
watch([source, () => props.concept.urn], () => { copyStatus.value = ""; });
async function copyExpression() {
  if (!card.value) return;
  const value = source.value, urn = props.concept.urn;
  try {
    await copyText(value, card.value);
    if (source.value === value && props.concept.urn === urn) copyStatus.value = "Copied";
  } catch {
    if (source.value === value && props.concept.urn === urn) copyStatus.value = "Select the expression to copy it.";
  }
}
const qualifiers = computed(() => {
  const concept = props.concept;
  const type = ["CONFIGURATION", "QUALITY", "SUBJECT", "AGENT", "RELATIONSHIP", "EVENT", "PROCESS", "EXTENT", "IDENTITY", "ATTRIBUTE", "REALM", "ROLE", "DOMAIN"].find(t => concept.type?.includes(t));
  return [(type || 'observable').toLowerCase(),
    concept.collective || concept.type?.includes('COLLECTIVE') ? 'collective' : '',
    concept.abstract || concept.type?.includes('ABSTRACT') ? 'abstract' : ''].filter(Boolean).join(' / ');
});
const metadata = computed(() => Object.entries(conceptMetadata(props.concept)).filter(([key, value]) =>
  !['@CLASS', 'delegate', 'dc:comment', 'rdfs:comment', 'dc:description', 'klab:displayLabel', 'dc:label', 'rdfs:label'].includes(key) &&
  !(key === 'klab:conceptDefinition' && value === props.concept.urn) &&
  ['string', 'number', 'boolean'].includes(typeof value) && String(value).trim()));
</script>
<template>
  <article ref="card" class="observable-card knowledge-ui" aria-label="Observable details">
    <header><h2 :style="{ color: `var(--semantic-${semanticColor(concept.type)})` }">{{ conceptLabel(concept, terms) }}</h2><span>{{ qualifiers }}</span>
    </header>
    <section v-if="!canonicalOnly" class="observable-source" aria-label="k.IM expression">
      <div><h3>k.IM expression</h3><button type="button" aria-label="Copy k.IM expression" @click="copyExpression">Copy</button>
        <span v-if="copyStatus" role="status">{{ copyStatus }}</span></div>
      <code>{{ source }}</code>
    </section>
    <details v-if="canonicalOnly || source !== concept.urn" :key="concept.urn" class="observable-canonical">
      <summary>Canonical identifier</summary><code>{{ concept.urn }}</code>
      <button v-if="canonicalOnly" type="button" aria-label="Copy k.IM expression" @click="copyExpression">Copy k.IM expression</button>
      <span v-if="canonicalOnly && copyStatus" role="status">{{ copyStatus }}</span>
    </details>
    <div v-if="documentation" class="concept-documentation" v-html="documentation" />
    <p v-for="(notification, index) in concept.notifications || []" :key="index" class="observable-notification">{{ notification.message }}</p>
    <dl v-if="metadata.length" class="observable-metadata"><template v-for="[key, value] in metadata" :key="key"><dt>{{ key }}</dt><dd>{{ typeof value === "string" ? formatExpression(value, terms) : value }}</dd></template></dl>
    <section v-if="relationships.length" class="observable-relationships" aria-label="Loaded relationships">
      <h3>Relationships</h3>
      <dl><template v-for="(relationship, index) in relationships" :key="index">
        <dt>{{ relationship.label }}<span v-if="relationship.incoming"> · incoming</span></dt>
        <dd><button type="button" :title="conceptReference(relationship.concept, terms)" @click="emit('select', relationship.concept.urn)"
          :style="{ color: `var(--semantic-${semanticColor(relationship.concept.type)})` }">{{ conceptLabel(relationship.concept, terms) }}</button></dd>
      </template></dl>
    </section>
  </article>
</template>
<style>
.observable-card { padding: 14px; background: var(--klab-surface); overflow-wrap: anywhere; }
.observable-card header { display: grid; gap: 6px; }
.observable-card h2 { margin: 0; font: 600 16px/1.35 var(--klab-font); }
.observable-card header > span { color: var(--klab-muted); }
.observable-card code { font-family: var(--klab-mono); font-size: 12px; white-space: pre-wrap; }
.observable-source { margin-block: 12px; }
.observable-source > div { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.observable-source h3 { margin: 0; font: 600 14px var(--klab-font); }
.observable-source code, .observable-canonical code { display: block; max-height: 8em; overflow: auto; margin-block: 4px; user-select: all; }
.observable-canonical summary { cursor: pointer; }
.concept-documentation { line-height: 1.55; max-width: 75ch; }
.concept-documentation :is(p,ul,ol,blockquote,pre) { margin: 10px 0; }
.concept-documentation :is(h3, h4) { font: 600 14px/1.4 var(--klab-font); margin: 14px 0 6px; }
.concept-documentation :is(ul,ol) { padding-left: 22px; }
.concept-documentation a { color: var(--klab-action); text-decoration: underline; }
.concept-documentation pre { white-space: pre-wrap; padding: 8px; background: var(--klab-surface-alt); }
.concept-documentation blockquote { margin-left: 0; padding-left: 12px; border-left: 1px solid var(--klab-field-border); }
.observable-card dl { display: grid; grid-template-columns: minmax(110px, auto) minmax(0, 1fr); gap: 6px 14px; margin: 12px 0 0; }
.observable-card dt { font-weight: 600; }
.observable-card dd { margin: 0; }
.observable-card dt span { font-weight: 400; color: var(--klab-muted); }
.observable-relationships h3 { font: 600 14px var(--klab-font); margin: 16px 0 0; }
.observable-relationships button { border: 0; padding: 0; min-height: 24px; text-align: left; background: transparent; }
@media (max-width: 520px) { .observable-card dl { grid-template-columns: 1fr; gap: 4px; } .observable-card dd { margin-bottom: 6px; } }
</style>
