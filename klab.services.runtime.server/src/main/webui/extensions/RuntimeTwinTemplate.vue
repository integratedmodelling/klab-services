<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from "vue";
import LoginControl from "@klab-dashboard/components/LoginControl.vue";
import { serviceApi } from "@klab-dashboard/services/api";
import { authState, initializeAuthentication } from "@klab-dashboard/services/auth";
import type { DashboardConfiguration } from "@klab-dashboard/types";

type PromotionPolicy = { users: string[]; groups: string[] };
type Template = { name: string; project: string | null; owner: boolean; withdrawn: boolean;
  hierarchical?: boolean; live?: boolean; parentId?: string | null;
  needsExtent: boolean; idleTimeoutMinutes: number; promotionPolicy?: PromotionPolicy };
type Status = { id: string; state: "INITIALIZING" | "READY" | "FAILED"; url: string | null; error: string | null };
const props = defineProps<{ templateId: string }>();
const endpoint = "api/v1/twin-templates/" + encodeURIComponent(props.templateId);
const templateLink = new URL("dt-templates/" + encodeURIComponent(props.templateId), document.baseURI);
const parentLink = (id: string) => new URL("dt/" + encodeURIComponent(id), document.baseURI).href;
const manage = new URLSearchParams(location.search).get("manage") === "1";
const picker = new URL("deployment-extent", document.baseURI).href;
const controller = new AbortController();
const ready = ref(false);
const busy = ref(false);
const error = ref("");
const template = ref<Template>();
const templateAccount = ref("");
const extent = ref("");
const withdrawn = ref(false);
const allowedUsers = ref("");
const allowedGroups = ref("");
const savingPolicy = ref(false);
const policyStatus = ref("");
let attempt: { key: string; bounds: number[] | null } | undefined;

function activePage() {
  return document.visibilityState === "visible"
    && !(document as Document & { prerendering?: boolean }).prerendering;
}

function remember(bounds: number[] | null) {
  const url = new URL(location.href);
  const savedKey = url.searchParams.get("launch");
  const key = savedKey && /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(savedKey)
    ? savedKey : crypto.randomUUID();
  url.searchParams.set("launch", key);
  attempt = { key, bounds };
  history.replaceState({ ...history.state, templateLaunch: attempt }, "", url);
  return attempt;
}

async function launch(bounds: number[] | null) {
  busy.value = true;
  error.value = "";
  try {
    let status = await serviceApi.request<Status>(endpoint + "/launch", {
      method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify(attempt ?? remember(bounds)), signal: controller.signal, includeProblemDetail: true,
    });
    while (status.state === "INITIALIZING" && !controller.signal.aborted) {
      await new Promise(resolve => setTimeout(resolve, 750));
      if (controller.signal.aborted) return;
      status = await serviceApi.get<Status>("api/v1/twin-deployments/" + encodeURIComponent(status.id), true,
        { signal: controller.signal, cache: "no-store" });
    }
    if (status.state !== "READY" || !status.url) throw new Error(status.error ?? "The twin could not be created.");
    const twinPath = /\/dt\/([^/]+)$/.exec(new URL(status.url).pathname);
    if (!twinPath) throw new Error("The Runtime did not return a twin URL.");
    location.replace(new URL("dt/" + twinPath[1], document.baseURI).href);
  } catch (failure) {
    if (!controller.signal.aborted) error.value = (failure as Error).message;
  } finally { busy.value = false; }
}

async function activate() {
  if (!ready.value || !authState.authenticated || !activePage() || busy.value || withdrawn.value) return;
  busy.value = true;
  error.value = "";
  try {
    const saved = history.state?.templateLaunch;
    if (!manage && saved?.key === new URLSearchParams(location.search).get("launch")) attempt = saved;
    if (attempt && activePage()) {
      await launch(attempt.bounds);
      return;
    }
    const account = authState.username;
    if (!template.value || templateAccount.value !== account) {
      const current = await serviceApi.get<Template>(endpoint + (manage ? "?manage=true" : ""), true,
        { signal: controller.signal, cache: "no-store" });
      if (!authState.authenticated || authState.username !== account) return;
      template.value = current;
      templateAccount.value = account;
      allowedUsers.value = template.value.promotionPolicy?.users.join("\n") ?? "";
      allowedGroups.value = template.value.promotionPolicy?.groups.join("\n") ?? "";
    }
    withdrawn.value = template.value.withdrawn;
    if (!manage && activePage() && !template.value.needsExtent) await launch(null);
  } catch (failure) {
    if (!controller.signal.aborted) error.value = (failure as Error).message;
  } finally { busy.value = false; }
}

function launchWithExtent() {
  const fields = extent.value.split(",").map(value => value.trim());
  if (fields.length !== 4 || fields.some(value => !value || !Number.isFinite(Number(value)))) {
    error.value = "Enter west, south, east and north in WGS84.";
    return;
  }
  void launch(fields.map(Number));
}

async function withdraw() {
  busy.value = true;
  error.value = "";
  try {
    await serviceApi.request(endpoint, { method: "DELETE", signal: controller.signal });
    withdrawn.value = true;
  } catch (failure) {
    if (!controller.signal.aborted) error.value = (failure as Error).message;
  } finally { busy.value = false; }
}

function updateLink(project: string) {
  const url = new URL("./", document.baseURI);
  url.searchParams.set("deployProject", project);
  url.searchParams.set("updateTemplate", props.templateId);
  return url.href;
}

async function savePromotionPolicy() {
  const entries = (value: string) => value.split(/[,\n]/).map(entry => entry.trim()).filter(Boolean);
  savingPolicy.value = true;
  policyStatus.value = "";
  try {
    const updated = await serviceApi.request<PromotionPolicy>(endpoint + "/promotion-policy", {
      method: "PUT", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ users: entries(allowedUsers.value), groups: entries(allowedGroups.value) }),
      signal: controller.signal, includeProblemDetail: true,
    });
    allowedUsers.value = updated.users.join("\n");
    allowedGroups.value = updated.groups.join("\n");
    policyStatus.value = "Keeping policy saved.";
  } catch (failure) {
    if (!controller.signal.aborted) policyStatus.value = (failure as Error).message;
  } finally {
    savingPolicy.value = false;
  }
}

watch(() => [ready.value, authState.authenticated, authState.username], () => {
  if (!authState.authenticated || templateAccount.value !== authState.username) {
    template.value = undefined;
    withdrawn.value = false;
    policyStatus.value = "";
  }
  void activate();
});
onMounted(async () => {
  document.addEventListener("visibilitychange", activate);
  document.addEventListener("prerenderingchange", activate);
  try {
    const config = await serviceApi.get<DashboardConfiguration>("public/ui/config", false, { cache: "no-store" });
    await initializeAuthentication(config.authentication);
    ready.value = true;
  } catch {
    error.value = "Sign-in is unavailable. Reload the page to try again.";
  }
});
onBeforeUnmount(() => {
  controller.abort();
  document.removeEventListener("visibilitychange", activate);
  document.removeEventListener("prerenderingchange", activate);
});
</script>

<template>
  <main class="twin-template">
    <header>
      <h1>{{ template?.name ?? "Digital twin template" }}</h1>
      <LoginControl v-if="ready" :auth="authState" />
    </header>
    <p v-if="error || authState.error" role="alert">{{ error || authState.error }}</p>
    <p v-if="ready && !authState.authenticated">Sign in to create your digital twin.</p>
    <p v-if="busy" role="status">{{ manage ? "Loading template…" : "Preparing your digital twin…" }}</p>
    <p v-if="withdrawn" role="status">The template link has been withdrawn.</p>
    <template v-if="authState.authenticated && template && templateAccount === authState.username">
      <p v-if="template.live">Each sandbox follows the parent’s observations and events. Sandbox changes stay private.</p>
      <p v-else-if="template.hierarchical">This older template shares a fixed starting state. Republish to create a live parent.</p>
      <p>Each new twin expires after {{ template.idleTimeoutMinutes }} minutes of inactivity.</p>
      <template v-if="manage && template.owner && template.project">
        <q-btn v-if="template.parentId" :href="parentLink(template.parentId)" label="Open live parent" no-caps flat />
        <q-btn v-if="!withdrawn" :href="templateLink.href" label="Open template" no-caps flat />
        <q-btn :href="updateLink(template.project)" label="Update template" no-caps flat />
        <q-btn v-if="!withdrawn" label="Withdraw template" :disable="busy" no-caps flat @click="withdraw" />
        <q-form @submit="savePromotionPolicy">
          <h2>Who can keep a twin</h2>
          <p>Twin owners can keep their twin if their username or one of their groups is listed. Use one name per line.</p>
          <q-input v-model="allowedUsers" type="textarea" label="Usernames" outlined dense :disable="savingPolicy" />
          <q-input v-model="allowedGroups" type="textarea" label="Groups" outlined dense :disable="savingPolicy" />
          <q-btn type="submit" label="Save keeping policy" no-caps unelevated color="primary" :loading="savingPolicy" />
          <p v-if="policyStatus" role="status">{{ policyStatus }}</p>
        </q-form>
      </template>
      <q-form v-else-if="!manage && template.needsExtent && !attempt" @submit="launchWithExtent">
        <a :href="picker" target="_blank" rel="noopener">Choose extent on the map</a>
        <q-input v-model="extent" label="West, south, east, north (WGS84)" outlined dense :disable="busy" />
        <q-btn type="submit" label="Create twin" no-caps unelevated color="primary" :loading="busy" />
      </q-form>
    </template>
    <q-btn v-if="error && authState.authenticated && !busy" label="Retry" no-caps flat @click="activate" />
    <q-btn v-if="error && attempt && !manage && !busy" :href="templateLink.href" label="Open template again" no-caps flat />
  </main>
</template>

<style scoped>
.twin-template { width: min(34rem, 100% - 2rem); margin: 2rem auto; }
.twin-template header { display: flex; justify-content: space-between; align-items: center; gap: .75rem; }
.twin-template h1 { margin: 0; font-size: 1.4rem; }
.twin-template form { display: grid; gap: .75rem; }
.twin-template [role="alert"] { color: var(--q-negative); }
</style>
