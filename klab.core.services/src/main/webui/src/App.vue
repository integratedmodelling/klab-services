<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, shallowRef, watch } from "vue";
import ServiceAdministration from "./components/ServiceAdministration.vue";
import type { ComponentOption } from "./services/administration";
import CapabilitiesPanel from "./components/CapabilitiesPanel.vue";
import ExtensionPanel from "./components/ExtensionPanel.vue";
import FullPageExtension from "./components/FullPageExtension.vue";
import LoginControl from "./components/LoginControl.vue";
import StatusGrid from "./components/StatusGrid.vue";
import ActorApplication from "./components/ActorApplication.vue";
import { authState, initializeAuthentication } from "./services/auth";
import { serviceApi } from "./services/api";
import { theme, toggleTheme } from "./services/theme";
import type { DashboardConfiguration, DashboardContext, FullPageComponent, PageLocation, UnsavedWorkGuard } from "./types";

const config = ref<DashboardConfiguration | null>(null);
const status = ref<Record<string, unknown> | null>(null);
const capabilities = ref<Record<string, unknown> | null>(null);
const loading = ref(true);
const refreshing = ref(false);
const error = ref("");
let refreshTimer: number | undefined;
let refreshGeneration = 0;
let manifestRevision: string | undefined;
let pendingManifestRevision: string | undefined;
const pageName = ref(pageNameFromLocation());
const query = new URLSearchParams(window.location.search);
const twinEmbed = pageName.value === "session-monitor" && query.has("twin") && query.get("embed") === "1";
const applicationUrn = ref(applicationFromLocation());
const headerRef = ref<{ $el: HTMLElement }>();
const headerHeight = ref(0);
let headerObserver: ResizeObserver | undefined;
let headerMeasureFrame: number | undefined;
let routeScrollFrame: number | undefined;
const navigationGuards = new Map<UnsavedWorkGuard, string | null>();
const leaveGuards = shallowRef<UnsavedWorkGuard[]>([]);
const dirtyGuards = computed(() => leaveGuards.value.filter(guard => guard.isDirty()));
const leaveDialog = ref(false), savingBeforeLeave = ref(false), leaveError = ref("");
const cannotDiscard = computed(() => dirtyGuards.value.some(guard => guard.isBusy()));
const canSaveBeforeLeave = computed(() => dirtyGuards.value.length > 0 && dirtyGuards.value.every(guard => guard.canSave()));
let pendingNavigation: (() => void) | undefined;
const historyKey = "klabNavigationIndex";
let routeIndex = Number(window.history.state?.[historyKey] ?? 0);
let restoringHistory = false, acceptingHistory = false;
window.history.replaceState({ ...window.history.state, [historyKey]: routeIndex }, "");

function guardsForPage() {
  if (retainedPage.value) return [];
  return [...navigationGuards].filter(([guard, page]) => page === pageName.value && guard.isDirty()).map(([guard]) => guard);
}
function requestNavigation(action: () => void, guards = [...navigationGuards.keys()].filter(guard => guard.isDirty())) {
  if (leaveDialog.value || savingBeforeLeave.value) return;
  if (!guards.length) { action(); return; }
  leaveGuards.value = guards;
  pendingNavigation = action; leaveError.value = ""; leaveDialog.value = true;
}
function stayOnPage() {
  pendingNavigation = undefined; leaveGuards.value = []; leaveDialog.value = false; leaveError.value = "";
}
function beforeUnload(event: BeforeUnloadEvent) {
  if ([...navigationGuards.keys()].some(guard => guard.isDirty())) {
    event.preventDefault();
    event.returnValue = "";
  }
}
async function leavePage(save: boolean) {
  if (savingBeforeLeave.value || cannotDiscard.value || (save && !canSaveBeforeLeave.value)) return;
  savingBeforeLeave.value = true; leaveError.value = "";
  try {
    for (const guard of dirtyGuards.value) {
      if (save) {
        if (!await guard.save()) { leaveError.value = "Your work could not be saved. Stay here to review the message and try again."; return; }
      } else guard.discard();
    }
    const next = pendingNavigation;
    stayOnPage();
    next?.();
  } catch { leaveError.value = "Your work could not be saved. Stay here to keep your edits."; }
  finally { savingBeforeLeave.value = false; }
}

function applicationFromLocation(): string | null {
  const base = new URL(document.baseURI).pathname;
  const match = /^apps\/([^/]+)\/?$/.exec(window.location.pathname.slice(base.length));
  return match ? decodeURIComponent(match[1]) : null;
}

function dashboardContext(page?: string, pageLocation?: PageLocation): DashboardContext {
  return reactive({
    api: serviceApi,
    auth: authState,
    get config() { return config.value!; },
    get status() { return status.value; },
    get capabilities() { return capabilities.value; },
    refresh,
    pageLocation,
    openPage(name: string, query = {}) {
      if (!config.value?.pages.some(page => page.name === name)) return;
      const path = "ui/" + encodeURIComponent(name);
      navigate(query && Object.keys(query).length ? path + "?" + new URLSearchParams(query) : path, name);
    },
    registerNavigationGuard(guard: UnsavedWorkGuard) {
      navigationGuards.set(guard, page ?? pageName.value);
      return () => navigationGuards.delete(guard);
    },
  });
}
const context = dashboardContext();

const advisories = computed(() =>
  Array.isArray(status.value?.advisories) ? status.value.advisories : [],
);
const selectedPage = computed<FullPageComponent | undefined>(() =>
  config.value?.pages.find((page) => page.name === pageName.value),
);
const topLevelPages = computed(() => config.value?.pages.filter(page => !page.administration) ?? []);
const administrationPages = computed(() => config.value?.pages.filter(page => page.administration) ?? []);
const retainedComponents = new Set([
  "resources-workspace", "resources-workspaces", "resources-review", "authorities", "reasoner-workspace",
]);
const retainedPage = computed(() => {
  const page = selectedPage.value;
  if (page && !page.administration && retainedComponents.has(page.component)
      && (!page.requiresAuthentication || (authState.ready && authState.authenticated))) return page;
});
const retentionScope = computed(() => JSON.stringify([authState.authenticated, authState.username,
  config.value?.pages.filter(page => retainedComponents.has(page.component))
    .map(page => [page.name, page.component, page.requiresAuthentication, config.value?.modules?.[page.component]])
    .sort(([left], [right]) => String(left).localeCompare(String(right))),
]));
interface RetainedPageState { url: URL; scroll: number; context: DashboardContext }
const retainedPages = new Map<string, RetainedPageState>();
watch(retentionScope, () => { retainedPages.clear(); }, { flush: "sync" });

function retainedContext(name: string) {
  const existing = retainedPages.get(name);
  if (existing) return existing.context;
  let state: RetainedPageState;
  const location: PageLocation = {
    read: () => new URL(state.url.href),
    replace(url) {
      if (retainedPages.get(name) !== state) return;
      state.url = new URL(url.href);
      if (pageName.value === name && pageNameFromLocation() === name) {
        window.history.replaceState(window.history.state, "", state.url);
      }
    },
  };
  state = { url: new URL(window.location.href), scroll: 0, context: dashboardContext(name, location) };
  retainedPages.set(name, state);
  return state.context;
}
const canAdminister = computed(() => authState.authenticated && Array.isArray(capabilities.value?.permissions)
  && capabilities.value.permissions.includes("ADMINISTER"));
const isAdministrationRoute = computed(() => selectedPage.value?.administration === true
  || ["administration", "settings", "credentials", "import"].some(name => name === pageName.value));
const administrationSection = computed(() => {
  if (selectedPage.value?.administration) return selectedPage.value.name;
  if (pageName.value === "credentials") return "credentials";
  if (pageName.value === "import") return "import";
  return "general";
});
const installedComponents = computed(() => Array.isArray(capabilities.value?.components)
  ? capabilities.value.components as ComponentOption[] : []);
const isFullPageRoute = computed(() => pageName.value !== null);
const serviceLabel = computed(() => {
  const type = config.value?.serviceType?.toLowerCase() || "service";
  return type.charAt(0).toUpperCase() + type.slice(1);
});

onMounted(async () => {
  if (headerRef.value?.$el) {
    headerObserver = new ResizeObserver(([entry]) => {
      if (headerMeasureFrame !== undefined) cancelAnimationFrame(headerMeasureFrame);
      headerMeasureFrame = requestAnimationFrame(() => {
        headerHeight.value = entry.target.getBoundingClientRect().height;
      });
    });
    headerObserver.observe(headerRef.value.$el);
  }
  window.addEventListener("popstate", updateRoute);
  window.addEventListener("beforeunload", beforeUnload);
  try {
    config.value = await serviceApi.get<DashboardConfiguration>("public/ui/config", false, { cache: "no-store" });
    document.title = config.value.title;
    if (twinEmbed) return;
    await initializeAuthentication(config.value.authentication);
    await refresh();
    refreshTimer = window.setInterval(refresh, 10_000);
  } catch (reason) {
    error.value = reason instanceof Error ? reason.message : "The dashboard could not be loaded";
  } finally {
    loading.value = false;
  }
});

onBeforeUnmount(() => {
  headerObserver?.disconnect();
  if (headerMeasureFrame !== undefined) cancelAnimationFrame(headerMeasureFrame);
  if (routeScrollFrame !== undefined) cancelAnimationFrame(routeScrollFrame);
  window.clearInterval(refreshTimer);
  refreshGeneration++;
  pendingManifestRevision = undefined;
  window.removeEventListener("popstate", updateRoute);
  window.removeEventListener("beforeunload", beforeUnload);
});

function pageNameFromLocation(pathname = window.location.pathname): string | null {
  const basePath = new URL(document.baseURI).pathname;
  const relativePath = pathname.startsWith(basePath)
    ? pathname.slice(basePath.length)
    : "";
  const match = /^ui\/([^/]+)\/?$/.exec(relativePath);
  return match ? decodeURIComponent(match[1]) : null;
}

function savePageScroll() {
  const current = pageName.value && retainedPages.get(pageName.value);
  if (current) current.scroll = window.scrollY;
}

function showRoute(name: string | null, fromHistory = false) {
  pageName.value = name;
  applicationUrn.value = applicationFromLocation();
  const retained = name && retainedPages.get(name);
  if (retained && window.location.href !== retained.url.href) {
    window.history.replaceState(window.history.state, "", retained.url);
  }
  const index = routeIndex;
  if (routeScrollFrame !== undefined) cancelAnimationFrame(routeScrollFrame);
  if (retained || !fromHistory) {
    const top = retained ? retained.scroll : 0;
    // Apply this after the browser's history and fragment scrolling.
    routeScrollFrame = requestAnimationFrame(() => {
      if (index === routeIndex) window.scrollTo({ top, behavior: "instant" });
    });
  }
}

function updateRoute(event: PopStateEvent): void {
  if (restoringHistory) { restoringHistory = false; return; }
  const nextIndex = Number(event.state?.[historyKey] ?? routeIndex);
  const nextPage = pageNameFromLocation();
  const guards = guardsForPage();
  if (!acceptingHistory && nextIndex !== routeIndex && (guards.length || leaveDialog.value || savingBeforeLeave.value)) {
    const delta = routeIndex - nextIndex;
    restoringHistory = true;
    window.history.go(delta);
    requestNavigation(() => { acceptingHistory = true; window.history.go(-delta); }, guards);
    return;
  }
  acceptingHistory = false;
  if (nextPage !== pageName.value) savePageScroll();
  routeIndex = nextIndex;
  if (nextPage === pageName.value && applicationFromLocation() === applicationUrn.value) return;
  showRoute(nextPage, true);
}

function navigate(relativePath: string, nextPageName: string | null): void {
  const retained = nextPageName && retainedPages.get(nextPageName);
  const explicit = new URL(relativePath, document.baseURI);
  const destination = retained && !explicit.search && !explicit.hash ? retained.url : explicit;
  if (destination.href === window.location.href) return;
  requestNavigation(() => {
    savePageScroll();
    window.history.pushState({ [historyKey]: ++routeIndex }, "", destination);
    showRoute(nextPageName);
  }, guardsForPage());
}
function followDashboardLink(event: MouseEvent) {
  if (event.defaultPrevented || event.button || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
  const anchor = event.target instanceof Element && event.target.closest<HTMLAnchorElement>("a[href]");
  if (!anchor || anchor.target || anchor.hasAttribute("download")) return;
  const destination = new URL(anchor.href);
  const base = new URL(document.baseURI);
  if (destination.origin !== base.origin || destination.search || destination.hash) return;
  const name = pageNameFromLocation(destination.pathname);
  if (destination.pathname !== base.pathname && !name) return;
  event.preventDefault();
  navigate(destination.href, name);
}

async function refresh(): Promise<void> {
  const generation = ++refreshGeneration;
  refreshing.value = true;
  try {
    const [newStatus, newCapabilities] = await Promise.all([
      serviceApi.get("public/status"),
      serviceApi.get("public/capabilities", authState.authenticated, { cache: "no-store" }),
    ]);
    if (generation !== refreshGeneration) return;
    status.value = newStatus;
    capabilities.value = newCapabilities;
    error.value = "";
    if (config.value?.serviceType === "REASONER") void refreshReasonerManifest(manifestKey(newCapabilities));
  } catch (reason) {
    if (generation !== refreshGeneration) return;
    error.value = reason instanceof Error ? reason.message : "Service data is unavailable";
  } finally {
    if (generation === refreshGeneration) refreshing.value = false;
  }
}

function manifestKey(data: Record<string, unknown>) {
  return JSON.stringify([data.semanticSessionId, data.knowledgeRevision]);
}

async function refreshReasonerManifest(revision: string) {
  // Authority pages follow the accepted worldview. Administration can already use its inventory
  // while the dashboard manifest is being built.
  if (revision === manifestRevision || revision === pendingManifestRevision) return;
  pendingManifestRevision = revision;
  try {
    const manifest = await serviceApi.get<DashboardConfiguration>("public/ui/config", false, { cache: "no-store" });
    if (pendingManifestRevision !== revision || !capabilities.value
        || manifestKey(capabilities.value) !== revision) return;
    config.value = manifest;
    manifestRevision = revision;
  } catch (reason) {
    if (pendingManifestRevision === revision) {
      error.value = reason instanceof Error ? reason.message : "The dashboard configuration is unavailable";
    }
  } finally {
    if (pendingManifestRevision === revision) pendingManifestRevision = undefined;
  }
}

watch([() => authState.authenticated, () => authState.username], () => {
  // Drop the previous user's grants immediately and reject any late capabilities response.
  capabilities.value = null;
  refreshGeneration++;
  if (config.value && authState.ready) void refresh();
});
</script>

<template>
  <FullPageExtension v-if="twinEmbed && selectedPage && !isAdministrationRoute" :page="selectedPage" :context="context" embedded />
  <p v-else-if="twinEmbed" role="status">{{ loading ? "Loading digital twin…" : "Digital twin unavailable." }}</p>
  <q-layout v-else view="hHh lpR fFf" class="dashboard-shell" :style="{ '--klab-header-height': `${headerHeight}px` }"
    @click="followDashboardLink">
    <a class="skip-link" href="#main-content">Skip to content</a>
    <q-header ref="headerRef" class="dashboard-header">
      <q-toolbar class="header-inner">
        <a href="./" class="brand-link" aria-label="Service dashboard" @click.prevent="navigate('./', null)">
          <img v-if="config" :src="config.logoUrl" alt="k.LAB logo" class="brand-logo" width="44" height="44" />
        </a>
        <div class="brand-copy">
          <div class="brand-kicker">Integrated modelling</div>
          <q-toolbar-title>{{ config?.title || "k.LAB service" }}</q-toolbar-title>
        </div>
        <q-space />
        <nav v-if="config && (topLevelPages.length || config.links.length || canAdminister)" class="header-links" aria-label="Service links">
          <a
            v-for="page in topLevelPages"
            :key="page.name"
            :href="`ui/${encodeURIComponent(page.name)}`"
            :class="{ 'header-link--active': page.name === pageName }"
            :aria-current="page.name === pageName ? 'page' : undefined"
            @click.prevent="navigate(`ui/${encodeURIComponent(page.name)}`, page.name)"
          >{{ page.title }}</a>
          <a
            v-for="link in config.links"
            :key="link.href"
            :href="link.href"
            :target="link.external ? '_blank' : undefined"
            :rel="link.external ? 'noreferrer' : undefined"
          >{{ link.label }}</a>
          <a v-if="canAdminister" href="ui/administration"
            :class="{ 'header-link--active': isAdministrationRoute }" :aria-current="isAdministrationRoute ? 'page' : undefined"
            @click.prevent="navigate('ui/administration', 'administration')">Administration</a>
        </nav>
        <q-btn-dropdown
          v-if="config && (topLevelPages.length || config.links.length || canAdminister)"
          class="header-menu"
          flat
          round
          icon="apps"
          aria-label="Service interfaces"
        >
          <q-list class="account-menu">
            <q-item
              v-for="page in topLevelPages"
              :key="page.name"
              clickable
              v-close-popup
              :href="`ui/${encodeURIComponent(page.name)}`"
              @click.prevent="navigate(`ui/${encodeURIComponent(page.name)}`, page.name)"
            >
              <q-item-section avatar><q-icon name="web_asset" /></q-item-section>
              <q-item-section>{{ page.title }}</q-item-section>
            </q-item>
            <q-separator v-if="topLevelPages.length && config.links.length" />
            <q-item
              v-for="link in config.links"
              :key="link.href"
              clickable
              v-close-popup
              :href="link.href"
              :target="link.external ? '_blank' : undefined"
            >
              <q-item-section avatar><q-icon :name="link.external ? 'open_in_new' : 'link'" /></q-item-section>
              <q-item-section>{{ link.label }}</q-item-section>
            </q-item>
            <q-item v-if="canAdminister" clickable v-close-popup href="ui/administration"
              :aria-current="isAdministrationRoute ? 'page' : undefined" @click.prevent="navigate('ui/administration', 'administration')">
              <q-item-section avatar><q-icon name="settings" /></q-item-section>
              <q-item-section>Administration</q-item-section>
            </q-item>
          </q-list>
        </q-btn-dropdown>
        <q-btn flat round class="theme-toggle" :icon="theme === 'light' ? 'dark_mode' : 'light_mode'" :aria-pressed="theme === 'dark'"
          :aria-label="theme === 'light' ? 'Switch to dark theme' : 'Switch to light theme'" @click="toggleTheme">
          <q-tooltip>{{ theme === 'light' ? 'Dark theme' : 'Light theme' }}</q-tooltip>
        </q-btn>
        <LoginControl :auth="authState" :request-navigation="requestNavigation" />
      </q-toolbar>
    </q-header>

    <q-dialog v-model="leaveDialog" persistent aria-labelledby="unsaved-work-title">
      <q-card class="unsaved-work-dialog">
        <q-card-section>
          <h2 id="unsaved-work-title">Keep your unsaved work?</h2>
          <p>Your changes have not been saved. Save them before leaving, or explicitly discard them.</p>
          <p v-if="cannotDiscard" role="status">An operation is still running. Stay here until its outcome is known.</p>
          <p v-else-if="!canSaveBeforeLeave">Some work needs attention before it can be saved. Return to the draft to save files, complete required fields, or check an uncertain operation.</p>
          <p v-if="leaveError" role="alert">{{ leaveError }}</p>
        </q-card-section>
        <q-card-actions align="right" class="unsaved-work-actions">
          <q-btn flat no-caps label="Stay here" :disable="savingBeforeLeave" @click="stayOnPage" />
          <q-btn outline no-caps label="Discard and leave" :disable="savingBeforeLeave || cannotDiscard" @click="leavePage(false)" />
          <q-btn unelevated no-caps color="primary" label="Save and leave" :disable="!canSaveBeforeLeave || cannotDiscard" :loading="savingBeforeLeave" @click="leavePage(true)" />
        </q-card-actions>
      </q-card>
    </q-dialog>
    <q-page-container>
      <div id="main-content" class="dashboard-page" tabindex="-1">
        <KeepAlive :key="retentionScope">
          <FullPageExtension v-if="retainedPage" :key="retainedPage.name" :page="retainedPage"
            :context="retainedContext(retainedPage.name)" />
        </KeepAlive>
        <ServiceAdministration v-if="isAdministrationRoute && canAdminister" :key="`${authState.username}:${pageName}`"
          :initial-section="administrationSection" :service-title="config?.title || 'k.LAB service'"
          :components="installedComponents" :import-schemata="capabilities?.importSchemata"
          :pages="administrationPages" :context="context" @components-changed="refresh" />
        <main v-else-if="isAdministrationRoute" class="full-page-main">
          <header class="full-page-heading"><h1>Administration</h1></header>
          <p v-if="loading || (refreshing && authState.authenticated && !capabilities)" class="empty-state" role="status">
            Checking administrator access…
          </p>
          <q-banner v-else class="advisory-banner">
            {{ authState.authenticated ? "Administrator permission is required to manage this service." : "Sign in with an administrator account to manage this service." }}
          </q-banner>
        </main>
        <ActorApplication v-else-if="applicationUrn && config" :urn="applicationUrn" :context="context" />
        <FullPageExtension
          v-else-if="selectedPage && !retainedPage"
          :page="selectedPage"
          :context="context"
        />
        <main v-else-if="isFullPageRoute && !retainedPage" class="full-page-main">
          <q-banner rounded class="error-banner" inline-actions>
            The requested service interface <code>{{ pageName }}</code> is not registered.
            <template #action><q-btn flat label="Dashboard" href="./" /></template>
          </q-banner>
        </main>
        <main v-else-if="!retainedPage" class="dashboard-main">
          <section class="intro-row">
            <div>
              <div class="service-type">{{ config?.serviceType || "SERVICE" }}</div>
              <h1>{{ serviceLabel }} overview</h1>
              <p>{{ config?.subtitle || "Service status and capabilities" }}</p>
            </div>
            <q-btn
              flat
              round
              color="primary"
              icon="refresh"
              aria-label="Refresh dashboard"
              :loading="refreshing"
              @click="refresh"
            />
          </section>

          <q-banner v-if="error" rounded class="error-banner" inline-actions>
            <template #avatar><q-icon name="cloud_off" /></template>
            {{ error }}
            <template #action><q-btn flat label="Retry" @click="refresh" /></template>
          </q-banner>

          <StatusGrid :status="status" :loading="loading" />

          <q-banner v-for="(advisory, index) in advisories" :key="index" rounded class="advisory-banner">
            <template #avatar><q-icon name="info" /></template>
            {{ (advisory as Record<string, unknown>).message || advisory }}
          </q-banner>

          <section class="dashboard-content">
            <CapabilitiesPanel :capabilities="capabilities" :loading="loading" />
            <ExtensionPanel
              v-for="panel in config?.panels || []"
              :key="panel.id"
              :panel="panel"
              :context="context"
            />
          </section>
        </main>
        <footer v-if="selectedPage?.component !== 'resources-workspaces'" class="dashboard-footer">
          <span>k.LAB service interface</span>
          <span>Public telemetry · authenticated operations</span>
        </footer>
      </div>
    </q-page-container>
  </q-layout>
</template>

<style scoped>
.header-menu { display: none; }
@media (max-width: 1100px) { .header-menu { display: inline-flex; } }
.unsaved-work-dialog { width: min(560px, calc(100vw - 32px)); padding: 8px; color: var(--klab-ink); }
.unsaved-work-dialog h2 { font-size: 1.5rem; line-height: 1.3; font-weight: 600; text-wrap: balance; margin: 0 0 16px; }
.unsaved-work-dialog p { font-size: 16px; line-height: 1.5; }
.unsaved-work-actions { gap: 8px; flex-wrap: wrap; }
</style>
