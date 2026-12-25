# Worldview explorer components

`SemanticComposer`, `WorldviewBrowser` and `ObservableCard` are independent Vue 3 components exported from
the stable `@klab/webui` browser module (`src/plugin-api.ts`). They take an authenticated
`ServiceApi`, without depending on dashboard context, Quasar, or a global store. Include
the host's shared `assets/flowchart-viewer.css` when using the browser module outside the
dashboard; it also carries the knowledge components' styles. Both inherit the shared theme
tokens and `[data-theme="light|dark"]`.

```vue
<script setup lang="ts">
import { ref } from 'vue';
import { SemanticComposer, WorldviewBrowser } from '@klab/webui';
import type { ServiceApi, SemanticResponse } from '@klab/webui';
defineProps<{ api: ServiceApi }>();
const focus = ref('earth:Landscape');
function locate(response: SemanticResponse) {
  const concept = response.observable?.semantics || response.currentConcept;
  if (concept) focus.value = concept.urn;
}
</script>
<template>
  <SemanticComposer :api="api" @change="locate" @select="locate" />
  <WorldviewBrowser :api="api" :focus="focus" :show-tree="false" />
</template>
```

This is also the embedding boundary for custom k.Actors component UIs: import these
components in the custom Vue UI and forward their events through the host's UI event
contract. This change does not add new built-in k.Actors widget types or language verbs.

## Composer

Props: `api`, optional `authorities` (catalog authority descriptors), and `disabled`.
Events: `change` for every server-confirmed snapshot, `select` for the arrow/Ctrl+Enter
host action, and `error`. Exposed methods: `focus()` and `submit()`.

Focusing or clicking the input opens the overlay immediately, before typing. An initial
read-only TOKEN request supplies default suggestions; repeated focus/click events do not
duplicate it. Typing debounces subsequent search by 350 ms. Arrow keys move through matches;
Enter chooses the highlighted match or accepts a requested literal; exact-match Space
also chooses. Backspace on the empty pending field undoes one confirmed step. Parentheses
operate on scopes when permitted. Escape closes suggestions. Confirmed tokens retain the
server's colors, font styles, whitespace and documentation; the editable suffix is ordinary
text. The overlay closes on selection, focus leaving the component, or Escape.

The composer requests version 1 value expressions. Pending responses describe the
active operand, bearer and closing action. Copy and editor insertion accept confirmed
fragments. For an observation host use `:require-executable="true"` to restrict selection
to complete, executable observables. The Runtime also checks eligibility on submission.

All semantic requests use `POST api/v1/semanticSearch`, carry increasing request IDs,
retain the server search ID, and serialize edits. A choice carries the exact proposal ID
and response revision. Obsolete TOKEN matches cannot be selected, and text typed while an
edit is running survives its reply. Requests have a 30-second timeout. Failed edits are
never replayed automatically: Retry obtains the server state with TOKEN. Sessions are
released on unmount. Expired sessions retain the displayed expression and require an
explicit Restart; restarting preserves pending text. Authority search uses canonical codes and the same acknowledged
semantic revision for IDENTITY; providers are never called directly from the browser.

The copy icon immediately before Submit copies the complete confirmed observable expression,
including units and qualifiers. It uses the confirmed declaration when the response has no
observable wrapper. Authority identities use their published qualified terms when available.
Identities without a published term retain their canonical spelling. Copy is disabled for empty, pending, uncertain or erroneous
expressions. Copy uses the Clipboard API with a selection-based fallback for HTTP hosts,
retains focus, reports success/failure, and performs no Reasoner requests.

## Worldview browser

Props: `api`, optional `focus` (concept URN/expression), `catalog`, `disabled`, and
`showTree` (default **true**), plus `fullscreenTarget` (an optional host HTMLElement).
The full-screen button uses the native Fullscreen API when available; otherwise it fills
the application viewport, makes surrounding controls inert, and restores them on exit.
The Reasoner workspace passes its container so the composer and graph expand together.
A standalone browser expands itself. Escape exits the fallback mode; native mode also
supports the browser's standard Escape action. Unmounting cleans up either mode.

Ontologies initially appear collapsed. The pinned search header contains **Collapse tree**
(restore the collapsed initial state) and **Expand tree** controls. Only the declarations
scroll; searching displays matching declarations independently of expansion state.

`showTree: false` hides the tree and its toggle. The source
catalog is still needed for declaration-only graph relationships; an embedding host can
provide it through `catalog` to avoid fetching it. The browser responds to changes in this
configuration. Events: `loaded` (catalog), `select` (resolved focused concept), and `error`.
Exposed methods: `center(urn)`, `refresh()`, and `fit()`.

The source hierarchy is loaded from authenticated `GET api/v1/worldview/explorer`.
The transport includes local authority discovery IDs, but no source text, provider
parameters or configuration IDs. It preserves declaration nesting and qualifies local
concept names with their ontology. The tree represents **authored nesting**, not inferred
subsumption. The graph retains the IDE's 30 relationship families, corrects the causal labels
to the API's semantic roles, and adds **Within: quantitative identities**. Subclass controls parents and children together.
The seven influence layers share a single cached `influences` request per concept.
Identity traits, attributes and realm qualifications have independent switches. The other
layers cover described type, roles, native bearer, declared containment/emergence/identity
and realm requirements, adjacency, causation, compresence, goal, cooccurrence, relativity,
relationship endpoints, application scope, implied roles and logical operands.

On initial load, focus navigation (including Back/Home), and depth changes, the browser
discovers all supported relationship families and checks those with actual connections.
Manual unchecking filters the current view until the next focus/depth navigation. Discovery
uses the same bounded cache and request limiter, including cached empty results; it does not
issue a second request when reflecting the discovered switches. Atomic concepts do not have
self-referential operand edges. Single-click inspection retains its local-only behavior.

Composer quantities retain ordered portion/whole identities in semantic metadata. The
quantitative `within` layer resolves those identities (including authority identities) and
draws quantity → portion and quantity → whole edges with explicit labels. A complete pair
is required. This is separate from observational container → contained contracts and does
not assert physical parthood, a ratio, or a numerical extraction operation.

Every arrow follows the edge label from source to target: child → parent **is**; owner →
trait/role **identity/attribute/realm/role**; dependent → bearer **of**; predicate/configuration →
application target **applies to**; configuration → ingredient **emerges from**; owner →
requirement **requires**; relationship → endpoint **links source/target**; expression → logical
operand **operand**. For causation, **causant** is the cause: effect → cause **caused by**;
**caused** is the effect: cause → effect **causing**. Influence results preserve their explicit
source/target, even when the query is made at the target. Observational declarations always
retain container → contained direction, including authored `contained into` and `within`.

`declaredLinks` in the catalog contains only the four typed source contracts, indexed at
both endpoints. Boolean operands remain grouped; containment is restricted to matching
substantial/occurrent families and emergence requires a configuration source, as in the
IDE. Predicate application through `of` is separate from a quality/process native bearer.
No source-text heuristics or tree nesting are used to invent graph edges. The updated
Reasoner API and Web UI must be deployed together to include these source contracts.

Clicking a graph node highlights it and updates its local inspector without fetching or
moving the graph. Double-clicking a node, selecting a tree item or choosing a keyboard
focus option loads its neighborhood. Back
retraces focus history. Depth is 1–4; traversal is cycle-safe, limited to 150 concepts,
and explicitly reports truncation. At most six HTTP relation requests run concurrently;
independent relation types do not wait for each other. Each browser keeps a bounded cache
of resolved concepts and successful relation results, including absent relations. Back,
Home and changing depth/layers reuse these results. Reload, a new catalog or a different
API instance replaces the cache; failed and cancelled requests are never cached.
The production transport accepts empty HTTP 200/204 bodies from nullable Spring endpoints
as absence, while malformed nonempty JSON still reports the failing endpoint.
Superseded graph/catalog requests and ELK workers are cancelled; graph requests have a
45-second deadline. A relation failure reports an error rather than presenting incomplete
data as an empty neighborhood.

The inspector's **Show details** action expands an `ObservableCard` based on the IDE's
structure: semantic title, fundamental type and qualifiers, full URN, rendered Markdown,
notifications, scalar metadata, and already-loaded incoming/outgoing relationships.
Relationship targets navigate to their concepts. Hovering a graph node displays its
Markdown docstring in a bounded tooltip. Neither inspecting, expanding nor hovering
performs extra reasoning calls. The graph refits when its available canvas changes.

Labels prefer `klab:displayLabel`, `dc:label`, `rdfs:label`, then `im:suggested-name`, with
name/URN fallbacks. For expressions containing authority identities the explorer reads the
accepted binding's published terms using `POST /api/v1/worldview/explorer/identities`.
The request supplies one local `authority` and up to 64 distinct `codes`. Each result
contains the preferred qualified alias and the already materialized provider label, in
request order. Reloading the worldview clears the browser's term cache. The browser emits
the current neighborhood's `terms` map for an accompanying composer or observable card.
Graph navigation uses canonical URNs. **Show details → k.IM expression** displays a selectable,
copyable spelling of the selected concept with its published terms. The **Canonical identifier** disclosure
shows the original spelling when the displayed reference differs. Both plain metadata maps
and `MetadataImpl.delegate` are supported.
Documentation uses `dc:comment`, then `rdfs:comment` or `dc:description`. Documentation
Markdown supports paragraphs, headings, emphasis, lists, quotes, fenced code and links;
raw HTML is escaped and executable link schemes are not rendered.

The graph reuses the existing open-source Eclipse Sprotty renderer and ELK worker layout.
ELK's layered algorithm provides directional, orthogonal routing and edge labels without
adding another graph dependency. See [Sprotty](https://sprotty.org/) and
[ELK Layered](https://eclipse.dev/elk/reference/algorithms/org-eclipse-elk-layered.html).

## Verification

From the Web UI directory: `npm run typecheck`, `npm run build`, and
`npm run test:knowledge`. Tests use isolated transport fixtures, not a running Reasoner.
The suite uses the production `ServiceApi` parser and the Quasar stylesheet. To also run
the opt-in local service check, set `KLAB_LIVE_REASONER=http://127.0.0.1:8091/reasoner`
and select the `live Reasoner` test. The runner reads `~/.klab/services/reasoner/secret.key`
and authenticates its proxy requests; the secret is never passed into the browser.
This test checks actual nullable responses, canonical aliases and cached navigation.
The local preview is `/tests/knowledge.html?preview&standalone`; add `graph-only` or
`theme=dark`. The production Reasoner page requires an authenticated network session.
Rebuild the Reasoner server and the Web UI to deploy the catalog endpoint and components
together.
