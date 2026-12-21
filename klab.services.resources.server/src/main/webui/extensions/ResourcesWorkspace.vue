<script setup lang="ts">
import TableEditor from "../TableEditor.vue";
import NewTable from "../NewTable.vue";
import StartWorkflowDialog from "../StartWorkflowDialog.vue";
import SubmittedTextField from "../SubmittedTextField.vue";
import { submittedTextHistory } from "../submitted-text-history";
import { defaultStage, openFlow, type Flow } from "../workflow-model";
import { useWorkflowRefresh } from "../use-workflow-refresh";
import "@klab-dashboard/styles/theme.css";
import { computed, nextTick, onBeforeUnmount, onDeactivated, ref, shallowRef, triggerRef, useId, watch } from "vue";
import type { DashboardContext } from "@klab-dashboard/types";
import ResourceAttributeList from "../ResourceAttributeList.vue";
import ResourceGeometryFields from "../ResourceGeometryFields.vue";
import { catalogApi, customLicense, interfaceFields, label, licensePresets, message, metadataFields, nextVersion, usageOptions,
  type AdapterParameter, type CatalogHit, type CatalogResource, type LicenseCatalog, type LicensePreset,
  type PublicationCoordinates, type PublicationTarget, type ValidationIssue } from "../resource-catalog";

const props = defineProps<{ context: DashboardContext }>();
const api = catalogApi(props.context.api);
const id = useId();
const searchBox = ref<HTMLInputElement>();
const editorHeading = ref<HTMLElement>();
const query = ref("");
const matches = shallowRef<CatalogHit[]>([]);
const resultQuery = ref<string>();
const searchOpen = ref(false);
const searching = ref(false);
const searchError = ref("");
const active = ref(-1);
let timer: ReturnType<typeof setTimeout> | undefined;
let searchRequest: AbortController | undefined;
let detailRequest: AbortController | undefined;
const validatedOnOpen = new Set<string>();
let disposed = false;

const resource = shallowRef<CatalogResource>();
const loadingUrn = ref("");
const pendingHit = shallowRef<CatalogHit>();
const discardDialog = ref(false);
const deleteDialog = ref(false);
const saving = ref(false);
const addLicenseOption = "@add-license";
const licenseCatalog = shallowRef<LicenseCatalog>();
const presets = computed(() => licenseCatalog.value?.presets ?? licensePresets);
const licenseDialog = ref(false);
const licenseDraft = ref<LicensePreset>({ value: "", label: "", url: "", usage: "" });
const addingLicense = ref(false);
const licenseError = ref("");
let licenseRequest: AbortController | undefined;
const validating = ref(false);
const validation = shallowRef<ValidationIssue[]>();
const validatedRevision = ref("");
let draftGeneration = 0;
const issuesOutdated = ref(false);
const publicationDialog = ref(false);
const confirmingPublication = ref(false);
const publicationHeading = ref<HTMLElement>();
const publicationCoordinates = ref<PublicationCoordinates>({ catalog: "", namespace: "", resourceId: "" });
const publicationFields = [
  { key: "catalog", label: "Catalog" },
  { key: "namespace", label: "Namespace" },
  { key: "resourceId", label: "Resource ID" },
] as const;
const loadingTargets = ref(false);
const targets = shallowRef<PublicationTarget[]>([]);
const targetId = ref<string | null>(null);
const intendedEditor = ref("");
const validEditor = computed(() => /^[^\s,*]+$/.test(intendedEditor.value.trim()));
const publicationError = ref("");
const selectedTarget = computed(() => targets.value.find(target => target.id === targetId.value));
const destinationUrn = computed(() => {
  const { catalog, namespace, resourceId } = publicationCoordinates.value;
  return selectedTarget.value && [selectedTarget.value.urnHost, catalog, namespace, resourceId].join(":");
});
const stale = ref(false);
const error = ref("");
const feedback = ref("");
const failedUrn = ref("");
const section = ref("overview");
const geometryOpened = ref(false);
const geometryPending = ref(false);
const geometryGeneration = ref(0);
const geometryEditor = ref<InstanceType<typeof ResourceGeometryFields>>();
watch(section, value => { if (value === "geometry") geometryOpened.value = true; });
async function applyGeometry() {
  if (!geometryPending.value) return true;
  section.value = "geometry";
  await nextTick();
  return await geometryEditor.value?.apply() === true;
}
const draft = ref<Record<string, unknown>>({});
const jsonDraft = ref<Record<string, string>>({});
const version = ref("");
const rules = ref("");
const detachedFiles = ref<number[]>([]);
const newFiles = shallowRef<File[]>([]);
const newTable = ref(false);
const tableAdapter = computed(() => {
  const name = String(resource.value?.fields.adapterType ?? "");
  return /^table\.(csv|excel|sql|sdmx|sparql)(?:@.*)?$/.test(name) ? name : "";
});
const fileTable = computed(() => /^table\.(csv|excel)(?:@.*)?$/.test(tableAdapter.value));
function createdTable(urn:string) {
  newTable.value = false;
  resultQuery.value = undefined;
  void load(urn);
}
const sections = [
  { id: "overview", label: "Overview" }, { id: "metadata", label: "Metadata & license" },
  { id: "geometry", label: "Geometry" }, { id: "parameters", label: "Adapter parameters" },
  { id: "interface", label: "Data interface" }, { id: "access", label: "Access" },
  { id: "history", label: "Files & history" },
];
const ports = interfaceFields.slice(0, 3);
const otherInterfaceFields = interfaceFields.slice(3);
const canEdit = computed(() => resource.value?.permissions.includes("UPDATE") === true);
const workflowAsset = ref("");
const workflowEndpoint = computed(() => "api/v1/resource-catalog/resource/workflows?" + new URLSearchParams({ urn: workflowAsset.value }));
const canStartWorkflow = computed(() => props.context.capabilities?.resourceReviewEnabled === true
  && (canEdit.value || canManageAccess.value));
function workflowCreated(flow: Flow) {
  // The catalog editor is retained while the workbench is open.
  if (flow.status === "ACTIVE" && resource.value?.urn === workflowAsset.value) {
    resource.value = { ...resource.value, stage: "REVIEWING" };
    resultQuery.value = undefined;
  }
  workflowAsset.value = "";
  openFlow(props.context, flow.id, defaultStage(flow));
}
const canEditMetadata = computed(() => resource.value?.permissions.includes("UPDATE_METADATA") === true);
const canManageAccess = computed(() => resource.value?.permissions.includes("ADMINISTER") === true);
const canDelete = computed(() => resource.value?.permissions.includes("DELETE") === true);
const title = computed(() => text(resource.value?.fields.metadata["dc:label"])
  || text(resource.value?.fields.localName) || resource.value?.urn);
const accessDirty = computed(() => !!resource.value && canManageAccess.value
  && rules.value !== (resource.value.rights ?? ""));
const descriptorDirty = computed(() => {
  const fields = resource.value?.fields;
  return !!fields && (geometryPending.value || detachedFiles.value.length > 0 || newFiles.value.length > 0
    || Object.entries(draft.value).some(([key, value]) => !same(value, fields[key]))
    || Object.entries(jsonDraft.value).some(([key, value]) => value !== json(key === "extraMetadata"
      ? extraMetadata(fields.metadata) : fields[key] ?? (key === "parameters" ? {} : []))));
});
const dirty = computed(() => accessDirty.value || descriptorDirty.value);
const locked = computed(() => saving.value || addingLicense.value || validating.value || !!loadingUrn.value || stale.value);
useWorkflowRefresh(props.context.api, () => canStartWorkflow.value && resource.value
  ? "api/v1/resource-catalog/resource/workflow-events?" + new URLSearchParams({ urn: resource.value.urn })
  : undefined, async signal => {
  const current = resource.value;
  if (!current) return;
  const { stage, reviewTier } = await api.review(current.urn, signal);
  if (signal.aborted || current !== resource.value) return;
  if (stage !== current.stage || reviewTier !== current.reviewTier) {
    // Keep the descriptor identity used by in-flight validation and save operations.
    Object.assign(current, { stage, reviewTier });
    triggerRef(resource);
    matches.value = matches.value.map(hit => hit.urn === current.urn ? { ...hit, stage } : hit);
  }
});
const validationSections: Record<string, string> = {
  OVERVIEW: "overview", METADATA: "metadata", LICENSE: "metadata", GEOMETRY: "geometry",
  PARAMETERS: "parameters", INTERFACE: "interface", FILES: "history",
};

const historyMetadata = new Set([
  "dc:label", "dc:description", "dc:originator", "dc:creator", "dc:publisher",
  "im:keywords", "dc:rights", "im:license-text",
]);
const metadataIssueFields: Record<string, string> = {
  "dc:label": "label", "dc:description": "description", "dc:originator": "originator",
  "dc:contact": "contact", "dc:license": "license", "im:usage": "usage", "im:license-text": "licenseText",
};
const issuesByField = computed(() => {
  const fields = new Map<string, string[]>();
  for (const issue of validation.value ?? []) {
    const key = issueTarget(issue);
    const messages = fields.get(key) ?? [];
    if (!messages.includes(issue.message)) messages.push(issue.message);
    fields.set(key, messages);
  }
  return fields;
});
const invalidSections = computed(() => new Set(validation.value?.map(issue => validationSections[issue.section])));
const publicationReady = computed(() => !!resource.value?.canPublish && !!resource.value.revision.version
  && !locked.value && !descriptorDirty.value && validatedRevision.value === revisionKey(resource.value));

watch([draft, jsonDraft, version, detachedFiles, newFiles, geometryPending], () => {
  draftGeneration++;
  validatedRevision.value = "";
  if (validation.value?.length) issuesOutdated.value = true;
  else validation.value = undefined;
}, { deep: true, flush: "sync" });

function revisionKey(current: CatalogResource) {
  return JSON.stringify([current.urn, current.revision.version, current.revision.timestamp]);
}
function issueTarget(issue: ValidationIssue) {
  return (validationSections[issue.section] ?? "overview") + "." + issue.field;
}
function fieldError(target: string) {
  return issuesByField.value.get(target)?.join(" · ");
}
function issueSectionLabel(issue: ValidationIssue) {
  return sections.find(tab => tab.id === validationSections[issue.section])?.label ?? "Overview";
}
async function goToIssue(issue: ValidationIssue) {
  const tab = validationSections[issue.section] ?? "overview";
  section.value = tab;
  await nextTick();
  const field = document.getElementById(id + "-validation-" + issueTarget(issue));
  const focus = field?.querySelector<HTMLElement>("input, textarea, [role='combobox'], [tabindex]:not([tabindex='-1'])")
    ?? field ?? document.getElementById(id + "-tab-" + tab);
  focus?.focus();
}

function text(value: unknown): string {
  return value == null ? "" : typeof value === "object" ? JSON.stringify(value) : String(value);
}
function json(value: unknown) { return JSON.stringify(value, null, 2); }
function same(first: unknown, second: unknown) { return JSON.stringify(first) === JSON.stringify(second); }
function extraMetadata(metadata: Record<string, unknown>) {
  return Object.fromEntries(Object.entries(metadata).filter(([key]) => !metadataFields.some(field => field.key === key)));
}
function metadata() { return draft.value.metadata as Record<string, unknown>; }
const licenseId = computed(() => {
  const values = metadata();
  return text(values["dc:license"]).trim()
    || (text(values["im:license-url"]).trim() || text(values["im:license-text"]).trim() ? customLicense : null);
});
const licenseOptions = computed(() => {
  const options = [...presets.value, { value: customLicense, label: "Custom license" }];
  const current = licenseId.value;
  if (current && !options.some(option => option.value === current)) {
    options.push({ value: current, label: current });
  }
  if (licenseCatalog.value?.canAdd && canEditMetadata.value) {
    options.push({ value: addLicenseOption, label: "Add…" });
  }
  return options;
});

const usage = computed(() => {
  const saved = text(metadata()["im:usage"]).trim();
  return usageOptions.find(option => option.value === saved.toLowerCase())?.value ?? (saved || null);
});

function changeLicense(value: string) {
  if (value === addLicenseOption) {
    if (licenseCatalog.value?.canAdd && canEditMetadata.value && !locked.value) {
      licenseDraft.value = { value: "", label: "", url: "", usage: "" };
      licenseError.value = "";
      licenseDialog.value = true;
    }
    return;
  }
  const updated: Record<string, unknown> = { ...metadata(), "dc:license": value };
  const preset = presets.value.find(license => license.value === value);
  if (preset) {
    updated["im:license-url"] = preset.url;
    updated["im:usage"] = preset.usage;
  } else {
    const previous = presets.value.find(license => license.value === licenseId.value);
    if (previous && updated["im:license-url"] === previous.url) delete updated["im:license-url"];
    if (previous && updated["im:usage"] === previous.usage) delete updated["im:usage"];
  }
  draft.value.metadata = updated;
}

watch(section, tab => { if (tab === "metadata") void loadLicenses(); });

async function loadLicenses() {
  if (licenseCatalog.value || licenseRequest) return;
  const controller = new AbortController();
  licenseRequest = controller;
  try {
    const catalog = await api.licenses(controller.signal);
    if (!controller.signal.aborted) licenseCatalog.value = catalog;
  } catch {
    // The bundled presets remain available if the service catalog cannot be loaded.
  } finally {
    licenseRequest = undefined;
  }
}

const licenseDraftComplete = computed(() => Object.values(licenseDraft.value).every(value => value.trim()));

async function addLicense() {
  const catalog = licenseCatalog.value;
  if (!catalog?.canAdd || !canEditMetadata.value || !licenseDraftComplete.value || locked.value) return;
  addingLicense.value = true;
  licenseError.value = "";
  try {
    const added = await api.addLicense(licenseDraft.value);
    if (disposed) return;
    licenseCatalog.value = { ...catalog, presets: [...catalog.presets.filter(preset => preset.value !== added.value), added] };
    changeLicense(added.value);
    licenseDialog.value = false;
  } catch (cause) {
    if (!disposed) licenseError.value = message(cause);
  } finally {
    addingLicense.value = false;
  }
}

function metadataHint(field: typeof metadataFields[number]) {
  if (field.required) return "Required";
  if (licenseId.value === customLicense) {
    if (field.key === "im:license-url" && !text(metadata()["im:license-text"]).trim()) {
      return "Required if license text is blank";
    }
    if (field.key === "im:license-text" && !text(metadata()["im:license-url"]).trim()) {
      return "Required if license URL is blank";
    }
  }
}

function changeMetadata(key: string, value: unknown) {
  const updated = { ...metadata() };
  if (value === "" || value == null) delete updated[key]; else updated[key] = value;
  draft.value.metadata = updated;
}
function parseJson(value: string, description: string, array: boolean): Record<string, unknown> | unknown[] {
  let parsed: unknown;
  try { parsed = JSON.parse(value); } catch { throw new Error(description + " must contain valid JSON."); }
  if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed) !== array) {
    throw new Error(description + (array ? " must be a JSON array." : " must be a JSON object."));
  }
  return parsed as Record<string, unknown> | unknown[];
}
function parameterMap() {
  try { return parseJson(jsonDraft.value.parameters, "Adapter parameters", false) as Record<string, unknown>; }
  catch { return undefined; }
}
const adapterValues = computed(parameterMap);
function changeParameter(parameter: AdapterParameter, value: string | null) {
  const values = parameterMap();
  if (!values) return;
  if (value == null || value === "") delete values[parameter.name];
  else if (parameter.type === "NUMBER" && Number.isFinite(Number(value))) values[parameter.name] = Number(value);
  else if (parameter.type === "BOOLEAN") values[parameter.name] = value === "true";
  else values[parameter.name] = value;
  jsonDraft.value.parameters = json(values);
}
class DraftFieldError extends Error {
  constructor(readonly issue: ValidationIssue) { super(issue.message); }
}

function parseDraftField(key: string, label: string, array: boolean, section: string) {
  try {
    return parseJson(jsonDraft.value[key], label, array);
  } catch (cause) {
    throw new DraftFieldError({ section, field: key, message: message(cause) });
  }
}

function changedFields(current: CatalogResource) {
  const fields: Record<string, unknown> = {};
  const extra = jsonDraft.value.extraMetadata === json(extraMetadata(current.fields.metadata))
    ? extraMetadata(current.fields.metadata) : parseDraftField("extraMetadata", "Additional metadata", false, "METADATA");
  const common = Object.fromEntries(metadataFields.filter(field => Object.hasOwn(metadata(), field.key))
    .map(field => [field.key, metadata()[field.key]]));
  const updatedMetadata = { ...extra, ...common };
  if (Object.keys(updatedMetadata).length !== Object.keys(current.fields.metadata).length
      || Object.entries(updatedMetadata).some(([key, value]) => !same(value, current.fields.metadata[key]))) {
    fields.metadata = updatedMetadata;
  }
  for (const [key, value] of Object.entries(draft.value)) {
    if (key !== "metadata" && !same(value, current.fields[key])) fields[key] = value;
  }
  for (const field of [{ key: "parameters", label: "Adapter parameters" }, ...interfaceFields]) {
    const array = field.key !== "parameters";
    const original = current.fields[field.key] ?? (array ? [] : {});
    if (jsonDraft.value[field.key] === json(original)) continue;
    const value = parseDraftField(field.key, field.label, array, array ? "INTERFACE" : "PARAMETERS");
    if (!same(value, original)) fields[field.key] = value;
  }
  return fields;
}
function initialize(current: CatalogResource) {
  geometryGeneration.value++;
  geometryOpened.value = section.value === "geometry";
  geometryPending.value = false;
  validation.value = undefined;
  validatedRevision.value = "";
  issuesOutdated.value = false;
  resource.value = current;
  draft.value = {
    localName: current.fields.localName, type: current.fields.type,
    geometry: current.fields.geometry, metadata: { ...current.fields.metadata },
  };
  jsonDraft.value = {
    extraMetadata: json(extraMetadata(current.fields.metadata)), parameters: json(current.fields.parameters ?? {}),
    ...Object.fromEntries(interfaceFields.map(field => [field.key, json(current.fields[field.key] ?? [])])),
  };
  rules.value = current.rights ?? "";
  version.value = nextVersion(current.revision.version);
  detachedFiles.value = [];
  newFiles.value = [];
  stale.value = false;
}
function chooseFiles(event: Event) {
  const input = event.target as HTMLInputElement;
  if (fileTable.value && input.files?.length) {
    newFiles.value = [input.files[0]];
    detachedFiles.value = resource.value!.files.map((_,i)=>i);
    const values = parameterMap();
    if (values?.source) {
      try {
        const source = JSON.parse(String(values.source));
        if (source.file && source.file !== input.files[0].name) {
          delete source.file;
          jsonDraft.value.parameters = json({...values,source:JSON.stringify(source)});
        }
      } catch { /* Leave invalid text for explicit repair in Advanced. */ }
    }
  } else newFiles.value = [...newFiles.value, ...Array.from(input.files || [])];
  input.value = "";
}
function openSearch() {
  searchOpen.value = true;
  if (!searching.value && resultQuery.value !== query.value.trim()) scheduleSearch();
}
function closeSearchOutside(event: FocusEvent) {
  if (!(event.currentTarget as HTMLElement).contains(event.relatedTarget as Node)) searchOpen.value = false;
}
function scheduleSearch(delay = 300) {
  clearTimeout(timer);
  searchRequest?.abort();
  searchOpen.value = true;
  searching.value = true;
  searchError.value = "";
  matches.value = [];
  active.value = -1;
  resultQuery.value = undefined;
  timer = setTimeout(() => { void search(); }, delay);
}
async function search() {
  const controller = new AbortController();
  searchRequest = controller;
  const term = query.value.trim();
  try {
    const result = await api.search(term, controller.signal);
    if (controller.signal.aborted) return;
    matches.value = result;
    resultQuery.value = term;
    active.value = result.length ? 0 : -1;
  } catch (cause) {
    if (!controller.signal.aborted) searchError.value = message(cause);
  } finally {
    if (!controller.signal.aborted) searching.value = false;
  }
}
function keydown(event: KeyboardEvent) {
  if (event.isComposing) return;
  if (event.key === "Escape" && searchOpen.value) {
    event.preventDefault(); searchOpen.value = false;
  } else if (event.key === "ArrowDown" || event.key === "ArrowUp") {
    event.preventDefault();
    if (!searchOpen.value) { openSearch(); return; }
    if (!matches.value.length) return;
    const delta = event.key === "ArrowDown" ? 1 : -1;
    active.value = Math.max(0, Math.min(matches.value.length - 1, active.value + delta));
    void nextTick(() => document.getElementById(`${id}-option-${active.value}`)?.scrollIntoView({ block: "nearest" }));
  } else if (event.key === "Enter") {
    event.preventDefault();
    if (searchOpen.value && matches.value[active.value]) choose(matches.value[active.value]);
    else scheduleSearch(0);
  }
}
function choose(hit: CatalogHit) {
  searchOpen.value = false;
  if (saving.value || addingLicense.value || validating.value) return;
  if (hit.urn === resource.value?.urn && !stale.value) {
    if (hit.stage && hit.stage !== resource.value.stage) resource.value = { ...resource.value, stage: hit.stage };
    return;
  }
  if (dirty.value) { pendingHit.value = hit; discardDialog.value = true; }
  else void load(hit.urn);
}
async function load(urn: string) {
  detailRequest?.abort();
  const controller = new AbortController();
  detailRequest = controller;
  loadingUrn.value = urn; failedUrn.value = ""; error.value = ""; feedback.value = "";
  try {
    const current = await api.open(urn, controller.signal);
    if (controller.signal.aborted) return;
    initialize(current);
    section.value = "overview";
  } catch (cause) {
    if (!controller.signal.aborted) { error.value = message(cause); failedUrn.value = urn; }
  } finally {
    if (!controller.signal.aborted) {
      loadingUrn.value = "";
      if (!failedUrn.value) void nextTick(() => editorHeading.value?.focus());
    }
  }
  if (!controller.signal.aborted && !failedUrn.value && !validatedOnOpen.has(urn)
      && await validateDraft(controller.signal)) {
    validatedOnOpen.add(urn);
  }
}
function discardAndOpen() {
  discardDialog.value = false;
  if (resource.value) initialize(resource.value);
  if (pendingHit.value) void load(pendingHit.value.urn);
}
function retainedFileIndices(current: CatalogResource) {
  return detachedFiles.value.length
    ? current.files.map((_, index) => index).filter(index => !detachedFiles.value.includes(index))
    : undefined;
}

async function validateDraft(signal?: AbortSignal) {
  const current = resource.value;
  if (!current || locked.value || !canEditMetadata.value) return;
  if (!await applyGeometry() || current !== resource.value || signal?.aborted) return;
  error.value = ""; feedback.value = ""; validation.value = undefined;
  validatedRevision.value = "";
  issuesOutdated.value = false;
  validating.value = true;
  try {
    const generation = draftGeneration;
    const saved = !descriptorDirty.value;
    const proposedVersion = !saved && canEdit.value ? version.value : null;
    const fields = saved ? {} : changedFields(current);
    const issues = await api.validate(
      current.urn, current.revision, proposedVersion, fields, retainedFileIndices(current), signal);
    if (signal?.aborted || disposed || generation !== draftGeneration) return;
    // Only an explicit check of an edited source should run a live operation.
    if (!saved && tableAdapter.value && canEdit.value && adapterValues.value
        && ("parameters" in fields || newFiles.value.length > 0)) {
      const result = await api.previewTable({
        adapter: tableAdapter.value, existingUrn: current.urn,
        parameters: adapterValues.value, invocation: {}
      }, newFiles.value[0]);
      if (signal?.aborted || disposed || generation !== draftGeneration) return;
      if (result.problem) issues.push({ section: "PARAMETERS", field: "parameters", message: result.problem });
    }
    validation.value = issues;
    if (saved) {
      const valid = issues.length === 0;
      if (valid) validatedRevision.value = revisionKey(current);
      matches.value = matches.value.map(hit => hit.urn === current.urn ? { ...hit, valid } : hit);
    }
    return true;
  } catch (cause) {
    if (!signal?.aborted && !disposed) {
      if (cause instanceof DraftFieldError) validation.value = [cause.issue];
      else error.value = message(cause);
    }
  } finally { validating.value = false; }
}

async function openPublication() {
  const current = resource.value;
  if (!current || !publicationReady.value || loadingTargets.value) return;
  error.value = ""; feedback.value = ""; publicationError.value = "";
  targets.value = []; targetId.value = null; intendedEditor.value = "";
  const [, catalog = "", namespace = "", resourceId = ""] =
    current.urn.replace(/^urn:klab:/, "").split(/[@#]/, 1)[0].split(":");
  publicationCoordinates.value = { catalog: catalog.toLowerCase() === "staging" ? "" : catalog, namespace, resourceId };
  confirmingPublication.value = false;
  publicationDialog.value = true;
  loadingTargets.value = true;
  try {
    targets.value = await api.publicationTargets(current.urn);
    if (targets.value.length === 1) selectPublicationTarget(targets.value[0].id);
  } catch (cause) {
    publicationError.value = message(cause);
  } finally { loadingTargets.value = false; }
}

function selectPublicationTarget(next: string) {
  const previousDefault = selectedTarget.value?.defaultEditor;
  targetId.value = next;
  if (!intendedEditor.value.trim() || intendedEditor.value === previousDefault) {
    intendedEditor.value = selectedTarget.value?.defaultEditor ?? "";
  }
}

function publicationFieldError(field: keyof PublicationCoordinates) {
  const value = publicationCoordinates.value[field];
  if (!value) return "";
  if (field === "catalog" && value === "staging") return "Choose a catalog other than staging.";
  if (value.match(/^[a-z][a-z0-9_-]*(\.[a-z][a-z0-9_-]*)*$/)?.[0] !== value) {
    return "Use lowercase letters, digits, hyphens, and underscores. Start each dot-separated part with a letter.";
  }
  return "";
}

const canSubmitPublication = computed(() => publicationReady.value && !!selectedTarget.value && validEditor.value
  && publicationFields.every(({ key }) => !!publicationCoordinates.value[key] && !publicationFieldError(key)));

async function showPublicationConfirmation(show: boolean) {
  if (show && !canSubmitPublication.value) return;
  publicationError.value = "";
  confirmingPublication.value = show;
  await nextTick();
  publicationHeading.value?.focus();
}

async function publish() {
  const current = resource.value;
  const target = selectedTarget.value;
  if (!current || !target || !confirmingPublication.value || !canSubmitPublication.value || saving.value) return;
  publicationError.value = "";
  saving.value = true;
  try {
    const receipt = await api.publish(current.urn, current.revision, target.id, intendedEditor.value.trim(),
      publicationCoordinates.value);
    publicationDialog.value = false;
    validatedRevision.value = "";
    validation.value = undefined;
    feedback.value = "Submitted to " + receipt.service + " for review. Resource URN " + receipt.urn + ".";
    try {
      const refreshed = await api.open(current.urn);
      resource.value = refreshed;
    } catch (cause) {
      stale.value = true;
      failedUrn.value = current.urn;
      error.value = "The submission was accepted. Reload the resource to continue. " + message(cause);
    }
  } catch (cause) {
    publicationError.value = message(cause);
  } finally { saving.value = false; }
}

async function save(temporary = false) {
  const current = resource.value;
  if (!current || locked.value || !descriptorDirty.value || !canEditMetadata.value) return false;
  if (!await applyGeometry() || current !== resource.value || locked.value) return false;
  error.value = ""; feedback.value = "";
  let fields: Record<string, unknown>;
  try { fields = changedFields(current); } catch (cause) { error.value = message(cause); return false; }
  if (!Object.keys(fields).length && !newFiles.value.length && !detachedFiles.value.length) {
    const pendingRules = rules.value;
    initialize(current);
    rules.value = pendingRules;
    return true;
  }
  const history = submittedTextHistory(props.context.auth);
  saving.value = true;
  try {
    const retainedFiles = retainedFileIndices(current);
    await api.save(current.urn, current.revision, version.value, temporary, fields, retainedFiles, newFiles.value);
    const changedMetadata = (fields.metadata ?? {}) as Record<string, unknown>;
    await history.remember({
      "resource.localName": fields.localName,
      ...Object.fromEntries(Object.entries(changedMetadata)
        .filter(([key, value]) => historyMetadata.has(key) && value !== current.fields.metadata[key])
        .map(([key, value]) => ["resource." + key, value])),
    });
    stale.value = true;
    resultQuery.value = undefined;
    feedback.value = canEdit.value && !temporary ? "Resource version saved." : "Resource changes saved.";
    if (!disposed) {
      const pendingRules = accessDirty.value ? rules.value : undefined;
      try {
        initialize(await api.open(current.urn));
        if (pendingRules !== undefined) rules.value = pendingRules;
      } catch (cause) {
        failedUrn.value = current.urn;
        error.value = "The changes were saved. Reload the resource to continue. " + message(cause);
      }
    }
    return !stale.value;
  } catch (cause) { error.value = message(cause); return false; }
  finally { saving.value = false; }
}
async function saveAccess() {
  const current = resource.value;
  if (!current || locked.value || !accessDirty.value) return false;
  error.value = ""; feedback.value = ""; saving.value = true;
  try {
    await api.access(current.urn, current.rights, rules.value);
    try {
      const refreshed = await api.open(current.urn);
      resource.value = { ...current, rights: refreshed.rights, permissions: refreshed.permissions };
      rules.value = refreshed.rights ?? "";
      feedback.value = "Access rules saved.";
      return true;
    } catch (cause) {
      stale.value = true;
      failedUrn.value = current.urn;
      error.value = "Access rules were saved. Reload the resource to continue. " + message(cause);
      return false;
    }
  } catch (cause) { error.value = message(cause); return false; }
  finally { saving.value = false; }
}
async function remove() {
  const current = resource.value;
  if (!current || locked.value || !canDelete.value) return;
  deleteDialog.value = false; saving.value = true; error.value = ""; feedback.value = "";
  try {
    await api.delete(current.urn, current.revision);
    resource.value = undefined;
    matches.value = [];
    resultQuery.value = undefined;
    feedback.value = "Resource removed from the catalog.";
    void nextTick(() => searchBox.value?.focus());
  } catch (cause) { error.value = message(cause); }
  finally { saving.value = false; }
}
const unregister = props.context.registerNavigationGuard?.({
  isDirty: () => dirty.value || saving.value,
  isBusy: () => saving.value || addingLicense.value,
  canSave: () => dirty.value && !locked.value,
  save: async () => (!descriptorDirty.value || await save()) && (!accessDirty.value || await saveAccess()),
  discard: () => { if (resource.value) initialize(resource.value); },
});
onDeactivated(() => {
  if (!addingLicense.value) licenseDialog.value = false;
  discardDialog.value = false;
  deleteDialog.value = false;
  publicationDialog.value = false;
  pendingHit.value = undefined;
});
onBeforeUnmount(() => {
  licenseRequest?.abort();
  disposed = true; unregister?.(); clearTimeout(timer); searchRequest?.abort(); detailRequest?.abort();
});
</script>

<template>
  <div class="catalog">
    <div class="catalog-search" @focusout="closeSearchOutside">
      <div class="catalog-label"><label :for="id">Find a resource</label>
        <q-btn flat dense no-caps icon="add" label="New table" :disable="locked || dirty" @click="newTable = true" />
      </div>
      <div class="search-field">
        <q-icon name="search" size="21px" aria-hidden="true" />
        <input :id="id" ref="searchBox" v-model="query" type="text" role="combobox" autocomplete="off"
          maxlength="200" placeholder="Search labels, URNs, or metadata" :aria-expanded="searchOpen"
          :aria-controls="searchOpen ? id + '-results' : undefined" aria-autocomplete="list"
          :aria-activedescendant="searchOpen && active >= 0 ? id + '-option-' + active : undefined"
          @focus="openSearch" @input="scheduleSearch()" @keydown="keydown" />
        <q-btn v-if="query" flat round dense icon="close" aria-label="Clear search"
          @mousedown.prevent @click="query = ''; scheduleSearch(0); searchBox?.focus()" />
        <q-btn v-else flat no-caps label="Browse" :aria-expanded="searchOpen" @mousedown.prevent
          @click="searchBox?.focus(); openSearch()" />
      </div>
      <div v-if="searchOpen" class="search-results">
        <div class="search-status" role="status" aria-live="polite">
          <template v-if="searching">Searching the catalog…</template>
          <template v-else-if="searchError">Search failed. {{ searchError }}
            <q-btn flat no-caps label="Retry search" @mousedown.prevent @click="scheduleSearch(0); searchBox?.focus()" />
          </template>
          <template v-else-if="!matches.length">{{ query.trim() ? 'No resources match this search.' : 'No resources are available to you.' }}</template>
          <template v-else>{{ matches.length === 25 ? 'Top 25 matches. Refine your search to narrow the results.' : matches.length === 1 ? '1 resource' : matches.length + ' resources' }}</template>
        </div>
        <ul :id="id + '-results'" role="listbox" aria-label="Catalog results" :aria-busy="searching">
          <li v-for="(hit, index) in matches" :id="id + '-option-' + index" :key="hit.urn" role="option"
            :aria-selected="active === index" @mousemove="active = index" @mousedown.prevent @click="choose(hit)">
            <div>
              <strong :class="{ 'valid-resource-urn': !hit.label && hit.valid }">{{ hit.label || hit.urn }}</strong>
              <small v-if="hit.label" :class="{ 'valid-resource-urn': hit.valid }">{{ hit.urn }}</small>
            </div>
            <span v-if="hit.stage" class="state-tag">{{ label(hit.stage) }}</span>
          </li>
        </ul>
        <p v-if="matches[active]?.description" class="search-preview">{{ matches[active].description }}</p>
      </div>
    </div>

    <q-dialog v-model="newTable" persistent aria-label="New table">
      <NewTable :api="context.api" :presets="presets" @close="newTable=false" @created="createdTable" />
    </q-dialog>
    <q-banner v-if="error" class="catalog-error" role="alert">
      {{ error }}
      <template v-if="failedUrn" #action><q-btn flat no-caps label="Reload resource" @click="load(failedUrn)" /></template>
    </q-banner>
    <q-banner v-if="feedback" class="catalog-feedback" role="status">{{ feedback }}</q-banner>
    <div v-if="loadingUrn" class="catalog-empty" role="status">
      <q-skeleton type="text" width="40%" /><p>Opening {{ loadingUrn }}…</p>
    </div>
    <div v-else-if="resource" class="resource-editor">
      <header class="editor-header">
        <div class="identity">
          <h2 ref="editorHeading" tabindex="-1">{{ title }}</h2>
          <p :id="id + '-validation-overview.urn'" :class="{ 'text-negative': fieldError('overview.urn') }"
            :tabindex="fieldError('overview.urn') ? -1 : undefined">{{ resource.urn }}</p>
        </div>
        <div class="editor-state">
          <span v-if="resource.stage" class="state-tag">{{ label(resource.stage) }}</span>
          <span class="state-tag">{{ canEdit ? 'Editor' : canEditMetadata ? 'Metadata editor' : 'Read only' }}</span>
          <q-btn v-if="canStartWorkflow" outline no-caps label="Start workflow"
            :disable="locked || resource.stage === 'REVIEWING'"
            @click="workflowAsset = resource.urn" />
          <q-btn v-if="resource.canPublish" unelevated no-caps color="primary" label="Publish"
            :disable="!publicationReady"
            @click="openPublication" />
        </div>
      </header>
      <q-tabs v-model="section" no-caps align="left" outside-arrows mobile-arrows class="editor-tabs" aria-label="Resource sections">
        <q-tab v-for="tab in sections" :id="id + '-tab-' + tab.id" :key="tab.id" :name="tab.id"
          :class="{ 'text-negative': invalidSections.has(tab.id) }"
          :aria-label="tab.label + (invalidSections.has(tab.id) ? ', validation issues' : '')"
          :aria-controls="section === tab.id ? id + '-panel' : undefined">
          <span class="tab-label">{{ tab.label }}
            <q-icon v-if="invalidSections.has(tab.id)" name="error_outline" aria-hidden="true" />
          </span>
        </q-tab>
      </q-tabs>
      <div :id="id + '-panel'" role="tabpanel" :aria-labelledby="id + '-tab-' + section">
        <section v-if="section === 'overview'" class="editor-body" aria-label="Overview">
          <dl class="resource-facts">
            <div><dt>Version</dt><dd>{{ resource.revision.version || 'Unversioned' }}</dd></div>
            <div><dt>Owner</dt><dd>{{ resource.owner || 'Unassigned' }}</dd></div>
            <div><dt>Status</dt><dd>{{ label(resource.status) }}</dd></div>
            <div v-if="resource.reviewTier >= 0"><dt>Review tier</dt><dd>{{ resource.reviewTier }}</dd></div>
            <div><dt>Service</dt><dd>{{ resource.serviceId }}</dd></div>
            <div v-if="resource.published"><dt>Authoritative resource</dt><dd>{{ resource.authoritativeResourceUrn || 'Published' }}</dd></div>
          </dl>
          <div class="field-grid">
            <SubmittedTextField :auth="context.auth" field="resource.localName" @use="draft.localName = $event">
              <q-input outlined label="Local name" :model-value="text(draft.localName)" :readonly="!canEdit || locked"
                @update:model-value="draft.localName = $event || null" />
            </SubmittedTextField>
            <q-input outlined label="Adapter" :for="id + '-validation-overview.adapter'"
              :error="!!fieldError('overview.adapter')" :error-message="fieldError('overview.adapter')" :model-value="text(resource.fields.adapterType)" readonly />
            <q-input outlined label="Artifact type" :for="id + '-validation-overview.type'"
              :error="!!fieldError('overview.type')" :error-message="fieldError('overview.type')" :model-value="text(draft.type)" :readonly="!!tableAdapter || !canEdit || locked"
              @update:model-value="draft.type = text($event).trim().toUpperCase() || null" />
          </div>
          <div v-if="resource.notifications.length" class="resource-notices">
            <h3>Validation messages</h3>
            <ul><li v-for="(notice, index) in resource.notifications" :key="index">{{ notice.level }} · {{ notice.message }}</li></ul>
          </div>
        </section>
        <section v-else-if="section === 'metadata'" class="editor-body field-grid" aria-label="Metadata and license">
          <template v-for="field in metadataFields" :key="field.key">
            <q-select v-if="field.key === 'dc:license'" outlined :label="field.label" :hint="metadataHint(field)"
              :for="id + '-validation-metadata.license'" :error="!!fieldError('metadata.license')"
              :error-message="fieldError('metadata.license')" :model-value="licenseId" :options="licenseOptions"
              @popup-show="loadLicenses"
              emit-value map-options :readonly="!canEditMetadata || locked" @update:model-value="changeLicense" />
            <q-select v-else-if="field.key === 'im:usage'" outlined :label="field.label" :hint="metadataHint(field)"
              :for="id + '-validation-metadata.usage'" :error="!!fieldError('metadata.usage')"
              :error-message="fieldError('metadata.usage')" :model-value="usage" :options="usageOptions"
              emit-value map-options :readonly="!canEditMetadata || locked" @update:model-value="changeMetadata(field.key, $event)" />
            <SubmittedTextField v-else :auth="context.auth"
              :field="historyMetadata.has(field.key) ? 'resource.' + field.key : undefined"
              :class="{ wide: field.multiline }" @use="changeMetadata(field.key, $event)">
              <q-input outlined :label="field.label" :hint="metadataHint(field)"
                :for="metadataIssueFields[field.key] ? id + '-validation-metadata.' + metadataIssueFields[field.key] : undefined"
                :error="!!fieldError('metadata.' + metadataIssueFields[field.key])"
                :error-message="fieldError('metadata.' + metadataIssueFields[field.key])"
                :type="field.multiline ? 'textarea' : 'text'" :rows="field.multiline ? 3 : undefined"
                :model-value="text(metadata()[field.key])" :readonly="!canEditMetadata || locked" @update:model-value="changeMetadata(field.key, $event)" />
            </SubmittedTextField>
          </template>
          <q-input v-if="!tableAdapter" v-model="jsonDraft.extraMetadata" outlined type="textarea" rows="5" label="Additional metadata (JSON object)"
            :for="id + '-validation-metadata.extraMetadata'"
            :error="!!fieldError('metadata.extraMetadata')" :error-message="fieldError('metadata.extraMetadata')" :readonly="!canEditMetadata || locked" class="wide source-field" />
        </section>
        <section v-if="geometryOpened" v-show="section === 'geometry'" class="editor-body" aria-label="Geometry">
          <ResourceGeometryFields ref="geometryEditor" :key="geometryGeneration" :api="context.api"
            :saved="text(resource.fields.geometry)" :temporal-availability="resource.temporalAvailability"
            @pending="geometryPending = $event"
            :model-value="text(draft.geometry)" :field-id="id + '-validation-geometry.geometry'"
            :validation-error="fieldError('geometry.geometry')" :readonly="!!tableAdapter || !canEdit || locked"
            @update:model-value="draft.geometry = $event || null" />
        </section>
        <section v-if="section === 'parameters'" class="editor-body" aria-label="Adapter parameters">
          <template v-if="tableAdapter && adapterValues">
            <p v-if="fieldError('parameters.parameters')" role="alert">{{fieldError('parameters.parameters')}}</p>
            <TableEditor :key="geometryGeneration + '-' + canEdit" :api="context.api" :adapter="tableAdapter"
              :urn="resource.urn" :file="newFiles[0]" :filename="resource.files[0]" :parameters="adapterValues"
              :schema="text(resource.fields.metadata['table:schema'])" :readonly="!canEdit" :locked="locked"
              @change="jsonDraft.parameters = json($event)" />
          </template>
          <template v-else>
          <div v-if="resource.adapterParameters.length && adapterValues" class="field-grid parameter-fields">
            <template v-for="parameter in resource.adapterParameters" :key="parameter.name">
              <q-select v-if="parameter.enumValues?.length || parameter.type === 'BOOLEAN'" outlined
                :for="id + '-validation-parameters.' + parameter.name"
                :error="!!fieldError('parameters.' + parameter.name)" :error-message="fieldError('parameters.' + parameter.name)"
                :label="parameter.name + (parameter.optional ? '' : ' (required)')" :hint="parameter.description"
                :options="parameter.enumValues?.length ? parameter.enumValues : ['true', 'false']"
                :model-value="text(adapterValues[parameter.name]) || null" :readonly="!canEdit || locked"
                :clearable="parameter.optional && canEdit && !locked" @update:model-value="changeParameter(parameter, $event)" />
              <q-input v-else outlined :for="id + '-validation-parameters.' + parameter.name"
                :error="!!fieldError('parameters.' + parameter.name)" :error-message="fieldError('parameters.' + parameter.name)"
                :label="parameter.name + (parameter.optional ? '' : ' (required)')"
                :hint="parameter.description" :model-value="text(adapterValues[parameter.name])" :readonly="!canEdit || locked"
                @update:model-value="changeParameter(parameter, $event == null ? null : String($event))" />
            </template>
          </div>
          <q-input v-model="jsonDraft.parameters" outlined type="textarea" rows="7" label="Stored parameters (JSON object)"
            :for="id + '-validation-parameters.parameters'"
            :error="!!fieldError('parameters.parameters')" :error-message="fieldError('parameters.parameters')" :readonly="!canEdit || locked" class="source-field" />
          </template>
        </section>
        <section v-else-if="section === 'interface'" class="editor-body field-grid" aria-label="Data interface">
          <ResourceAttributeList v-for="field in ports" :key="field.key" :label="field.label"
            :attributes="JSON.parse(jsonDraft[field.key])" :field-id="id + '-validation-interface.' + field.key"
            :error-for="key => fieldError('interface.' + field.key + key)" :readonly="!!tableAdapter || !canEdit || locked" class="wide"
            @change="jsonDraft[field.key] = json($event)" />
          <q-input v-for="field in otherInterfaceFields" :key="field.key" v-model="jsonDraft[field.key]" outlined type="textarea" rows="4"
            class="source-field" :label="field.label + ' (JSON array)'" :for="id + '-validation-interface.' + field.key"
            :error="!!fieldError('interface.' + field.key)" :error-message="fieldError('interface.' + field.key)" :readonly="!canEdit || locked" />
        </section>
        <section v-else-if="section === 'access'" class="editor-body access-pane" aria-label="Access">
          <p v-if="resource.permissionsOwnerUrn && resource.permissionsOwnerUrn !== resource.urn">
            Inherits access rules from <code>{{ resource.permissionsOwnerUrn }}</code>.
          </p>
          <template v-else-if="canManageAccess">
            <q-input v-model="rules" outlined type="textarea" rows="3" label="Access rules" :readonly="locked"
              hint="Separate users and groups with commas. Use * for public access and ! to exclude a user or group." />
            <q-btn outline no-caps color="primary" label="Save access rules" :disable="!accessDirty || locked" @click="saveAccess" />
          </template>
          <p v-else>You have {{ canEdit ? 'editor access' : canEditMetadata ? 'permission to edit metadata' : 'read access' }} to this resource.</p>
          <div v-if="canDelete" class="delete-area">
            <h3>Remove this resource</h3><p>Remove the descriptor and version history from this service’s catalog.</p>
            <q-btn outline no-caps color="negative" icon="delete_outline" label="Remove resource" :disable="locked" @click="deleteDialog = true" />
          </div>
        </section>
        <section v-else-if="section === 'history'" class="editor-body field-grid" aria-label="Files and history">
          <div><h3>Associated files</h3><ul v-if="resource.files.length || newFiles.length" class="record-list">
            <li v-for="(file, index) in resource.files" :key="'stored-' + index" class="file-row"
              :id="id + '-validation-history.files.' + index" :tabindex="fieldError('history.files.' + index) ? -1 : undefined"
              :class="{ 'text-negative': fieldError('history.files.' + index) }">
              <span>{{ file }} <small v-if="detachedFiles.includes(index)"> · Pending removal</small>
                <small v-else-if="fieldError('history.files.' + index)" class="file-validation-error">{{ fieldError('history.files.' + index) }}</small>
              </span>
              <q-btn v-if="canEdit && !tableAdapter" flat no-caps :disable="locked"
                :aria-label="(detachedFiles.includes(index) ? 'Keep ' : 'Detach ') + file"
                :label="detachedFiles.includes(index) ? 'Keep' : 'Detach'"
                @click="detachedFiles = detachedFiles.includes(index) ? detachedFiles.filter(i => i !== index) : [...detachedFiles, index]" />
            </li>
            <li v-for="(file, index) in newFiles" :key="'new-' + index" class="file-row">
              <span>{{ file.name }} <small> · Pending upload</small></span>
              <q-btn flat no-caps label="Remove" :aria-label="'Remove ' + file.name" :disable="locked"
                @click="if (fileTable) detachedFiles = []; newFiles = newFiles.filter((_, i) => i !== index)" />
            </li>
          </ul><p v-else>No associated files.</p>
          <label v-if="canEdit && (!tableAdapter || fileTable)" class="upload-field">{{fileTable ? 'Replace table file' : 'Attach files'}}
            <input type="file" :multiple="!fileTable" :accept="fileTable ? (tableAdapter.startsWith('table.csv') ? '.csv' : '.xls,.xlsx') : undefined"
              :disabled="locked" @change="chooseFiles" />
          </label>
          </div>
          <div><h3>Previous versions</h3><ul v-if="resource.history.length" class="record-list">
            <li v-for="(entry, index) in [...resource.history].reverse()" :key="index">
              <strong>{{ entry.version || 'Unversioned' }}</strong> <span v-if="entry.label"> · {{ entry.label }}</span>
              <time v-if="entry.timestamp" :datetime="new Date(entry.timestamp).toISOString()">{{ new Date(entry.timestamp).toLocaleString() }}</time>
            </li>
          </ul><p v-else>No previous versions.</p></div>
        </section>
      </div>
      <footer v-if="canEditMetadata" class="editor-footer">
        <div class="footer-status">
          <span role="status">{{ saving ? 'Saving resource…' : dirty ? 'Unsaved changes' : 'All changes saved' }}</span>
          <q-btn v-if="validation?.length" outline no-caps color="negative" icon="error_outline"
            :label="validation.length + (validation.length === 1 ? ' validation issue' : ' validation issues')" aria-haspopup="menu">
            <q-menu no-refocus anchor="top left" self="bottom left">
              <q-list class="validation-menu" role="menu" aria-label="Validation issues">
                <q-item v-for="(issue, index) in validation" :key="index" clickable v-close-popup role="menuitem"
                  @click="goToIssue(issue)">
                  <q-item-section>
                    <q-item-label>{{ issue.message }}</q-item-label>
                    <q-item-label caption>{{ issueSectionLabel(issue) }}</q-item-label>
                  </q-item-section>
                </q-item>
              </q-list>
            </q-menu>
          </q-btn>
          <span v-if="issuesOutdated" role="status" class="footer-detail">Validate again after editing.</span>
          <span v-else-if="validation?.length === 0" role="status" class="footer-detail">Resource validation passed.</span>
          <span v-else-if="resource.canPublish && !descriptorDirty && !validating && !saving" role="status" class="footer-detail">
            Validate the saved version to enable Publish.
          </span>
        </div>
        <div class="editor-actions">
          <q-input v-if="canEdit" v-model="version" outlined dense hide-bottom-space class="footer-version" label="New version" :for="id + '-validation-overview.version'"
            :error="!!fieldError('overview.version')" :error-message="fieldError('overview.version')" :disable="locked" />
          <q-btn outline no-caps label="Validate" :disable="locked" :loading="validating" @click="validateDraft()" />
          <q-btn v-if="resource.temporaryUpdate" outline no-caps label="Update in place" :disable="!descriptorDirty || locked" @click="save(true)" />
          <q-btn unelevated no-caps color="primary" :label="canEdit ? 'Save new version' : 'Save metadata'"
            :disable="!descriptorDirty || locked || (canEdit && !version.trim())" @click="save()" />
        </div>
      </footer>
    </div>
    <div v-else class="catalog-empty">
      <q-icon name="inventory_2" size="26px" aria-hidden="true" />
      <h2>Choose a resource</h2>
      <p>Open a search result to inspect its descriptor, access rules, and version history.</p>
    </div>

    <q-dialog v-model="licenseDialog" :persistent="addingLicense" :aria-labelledby="id + '-license-title'">
      <q-card class="catalog-dialog">
        <q-form @submit.prevent="addLicense">
          <q-card-section>
            <h2 :id="id + '-license-title'">Add license</h2>
          </q-card-section>
          <q-card-section class="field-grid">
            <q-input v-model="licenseDraft.value" outlined label="License tag" maxlength="80"
              :readonly="addingLicense" autofocus />
            <q-input v-model="licenseDraft.label" outlined label="Label" maxlength="160" :readonly="addingLicense" />
            <q-input v-model="licenseDraft.url" outlined label="License URL" type="url" maxlength="2048"
              :readonly="addingLicense" class="wide" />
            <q-select v-model="licenseDraft.usage" outlined label="Usage" :options="usageOptions"
              emit-value map-options :readonly="addingLicense" />
            <p v-if="licenseError" class="text-negative wide" role="alert">{{ licenseError }}</p>
          </q-card-section>
          <q-card-actions align="right">
            <q-btn flat no-caps label="Cancel" :disable="addingLicense" v-close-popup />
            <q-btn unelevated no-caps color="primary" type="submit" label="Add and select"
              :disable="!licenseDraftComplete" :loading="addingLicense" />
          </q-card-actions>
        </q-form>
      </q-card>
    </q-dialog>
    <q-dialog v-model="discardDialog" :aria-labelledby="id + '-discard-title'">
      <q-card class="catalog-dialog"><q-card-section><h2 :id="id + '-discard-title'">Discard your changes?</h2>
        <p>Opening another resource will discard the unsaved changes in this editor.</p></q-card-section>
        <q-card-actions align="right"><q-btn flat no-caps label="Keep editing" v-close-popup />
          <q-btn unelevated no-caps color="primary" label="Discard and open" @click="discardAndOpen" /></q-card-actions>
      </q-card>
    </q-dialog>
    <q-dialog v-model="deleteDialog" :aria-labelledby="id + '-delete-title'">
      <q-card class="catalog-dialog"><q-card-section><h2 :id="id + '-delete-title'">Remove this resource?</h2>
        <p><code>{{ resource?.urn }}</code> and its version history will be removed from this service’s catalog.</p>
        <p>Any open review and its attachments will also be deleted.</p></q-card-section>
        <q-card-actions align="right"><q-btn flat no-caps label="Cancel" v-close-popup />
          <q-btn unelevated no-caps color="negative" label="Remove resource" @click="remove" /></q-card-actions>
      </q-card>
    </q-dialog>
    <q-dialog v-model="publicationDialog" :persistent="loadingTargets || saving" :aria-labelledby="id + '-publication-title'">
      <q-card class="catalog-dialog">
        <q-card-section class="publication-form">
          <h2 :id="id + '-publication-title'" ref="publicationHeading" tabindex="-1">
            {{ confirmingPublication ? "Confirm publication" : "Publish resource" }}
          </h2>
          <p v-if="publicationError" role="alert">{{ publicationError }}</p>
          <template v-if="confirmingPublication">
            <p>Submit {{ title }} ({{ resource?.revision.version }}) to {{ selectedTarget?.name }} for review.</p>
            <p class="publication-urn">{{ destinationUrn }}</p>
            <p><strong>You can’t edit the URN after submission.</strong></p>
          </template>
          <template v-else>
            <p>Submit {{ title }} ({{ resource?.revision.version }}) to a shared Resources service for review.</p>
            <p v-if="loadingTargets" role="status">Finding publication destinations…</p>
            <p v-else-if="!publicationError && !targets.length">No shared Resources service currently accepts submissions from your account.</p>
          </template>
          <template v-if="targets.length && !confirmingPublication">
            <q-select :model-value="targetId" outlined label="Shared Resources service" :options="targets"
              option-value="id" option-label="name" emit-value map-options :disable="saving"
              @update:model-value="selectPublicationTarget" />
            <fieldset v-if="selectedTarget" class="publication-coordinates">
              <legend>Destination URN</legend>
              <q-input :model-value="selectedTarget.urnHost" outlined label="URN service" readonly />
              <q-input v-for="{ key, label: fieldLabel } in publicationFields" :key="key"
                v-model="publicationCoordinates[key]" outlined :label="fieldLabel" :disable="saving"
                required autocapitalize="off" :spellcheck="false"
                :error="!!publicationFieldError(key)" :error-message="publicationFieldError(key)" />
            </fieldset>
            <q-input v-model="intendedEditor" outlined label="Intended editor username" :disable="saving"
              :error="!!intendedEditor.trim() && !validEditor" error-message="Enter a single username." />
          </template>
        </q-card-section>
        <q-card-actions align="right">
          <template v-if="confirmingPublication">
            <q-btn flat no-caps label="Back" :disable="saving" @click="showPublicationConfirmation(false)" />
            <q-btn unelevated no-caps color="primary" label="Publish" :loading="saving"
              :disable="!canSubmitPublication" @click="publish" />
          </template>
          <template v-else>
            <q-btn flat no-caps label="Cancel" v-close-popup />
            <q-btn unelevated no-caps color="primary" label="Submit for review"
              :disable="!canSubmitPublication" @click="showPublicationConfirmation(true)" />
          </template>
        </q-card-actions>
      </q-card>
    </q-dialog>
    <StartWorkflowDialog v-if="workflowAsset" :context="context" :asset="workflowAsset"
      :endpoint="workflowEndpoint" :workflow-active="resource?.stage === 'REVIEWING'"
      @close="workflowAsset = ''" @created="workflowCreated" />
  </div>
</template>

<style scoped>
.catalog { display: grid; align-content: start; gap: 18px; color: var(--klab-ink); min-width: 0; }
.catalog-search { position: relative; z-index: 3; min-width: 0; }
.catalog-label { display:flex; align-items:center; justify-content:space-between; gap:8px; margin-bottom:6px; font-weight:650; }
.search-field { display: flex; align-items: center; gap: 10px; min-height: 48px; padding: 3px 8px 3px 14px; background: var(--klab-surface); border: 1px solid var(--klab-field-border); border-radius: var(--klab-radius); color: var(--klab-muted); }
.search-field:focus-within { outline: 2px solid var(--klab-action); outline-offset: 1px; }
.search-field input { border: 0; outline: 0; flex: 1; width: 0; min-height: 40px; background: transparent; color: var(--klab-ink); font: inherit; }
.search-field input::placeholder { color: var(--klab-muted); }
.search-results { position: absolute; inset: calc(100% + 6px) 0 auto; border: 1px solid var(--klab-border); border-radius: var(--klab-radius); background: var(--klab-surface); box-shadow: var(--klab-shadow); }
.search-results ul { list-style: none; margin: 0; padding: 0; max-height: min(42vh, 300px); overflow: auto; overscroll-behavior: contain; }
.search-results li { display: flex; align-items: center; justify-content: space-between; gap: 12px; min-height: 48px; padding: 8px 14px; cursor: pointer; overflow-wrap: anywhere; }
.search-results li[aria-selected="true"] { background: var(--klab-selection); }
.search-results small { display: block; color: var(--klab-muted); font: .78rem var(--klab-mono); }
.search-results .valid-resource-urn { color: var(--klab-success); font-weight: 700; }
.search-status, .search-preview { margin: 0; padding: 10px 14px; color: var(--klab-muted); }
.search-preview { border-top: 1px solid var(--klab-border); max-height: 100px; overflow: auto; overflow-wrap: anywhere; white-space: pre-wrap; }
.catalog-empty, .resource-editor { border: 1px solid var(--klab-border); border-radius: var(--klab-radius); background: var(--klab-surface); min-width: 0; }
.catalog-empty { padding: clamp(20px, 4vw, 40px); color: var(--klab-muted); overflow-wrap: anywhere; }
.catalog-empty h2 { margin: 8px 0 4px; color: var(--klab-ink); }
.catalog h2, .catalog-dialog h2 { font-size: 1.35rem; font-weight: 650; line-height: 1.25; letter-spacing: -.015em; }
.catalog h3 { font-size: 1rem; font-weight: 650; line-height: 1.4; margin: 0 0 8px; }
.catalog p, .catalog-dialog p { margin-bottom: 0; }
.editor-header { display: flex; align-items: start; justify-content: space-between; flex-wrap: wrap; gap: 12px 20px; padding: 22px 24px 16px; }
.identity { min-width: 0; overflow-wrap: anywhere; }
.identity h2 { margin: 0 0 5px; }
.identity p { color: var(--klab-muted); font: .82rem var(--klab-mono); }
.editor-state { display: flex; flex-wrap: wrap; gap: 6px; }
.state-tag { flex: none; white-space: nowrap; padding: 3px 8px; color: var(--klab-muted); background: var(--klab-surface-alt); border-radius: var(--klab-radius); font-size: .79rem; }
.editor-tabs { border-bottom: 1px solid var(--klab-border); color: var(--klab-ink); }
.editor-tabs :deep(.q-tab--active) { color: var(--klab-action); }
.editor-body { min-width: 0; padding: 22px 24px; }
.field-grid, .resource-facts { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 14px 18px; }
.resource-facts { margin: 0 0 22px; background: var(--klab-surface-alt); border-radius: var(--klab-radius); padding: 14px 16px; overflow-wrap: anywhere; }
.resource-facts dt { color: var(--klab-muted); font-size: .83rem; }
.resource-facts dd { margin: 3px 0 0; font-weight: 600; }
.wide { grid-column: 1 / -1; }
.source-field :deep(textarea) { font-family: var(--klab-mono); }
.parameter-fields, .resource-notices { margin-bottom: 18px; }
.resource-notices { margin-top: 20px; }
.access-pane > .q-btn { margin-top: 16px; }
.delete-area { border-top: 1px solid var(--klab-border); margin-top: 24px; padding-top: 18px; }
.delete-area .q-btn { margin-top: 12px; }
.record-list { margin: 0; padding: 0; list-style: none; overflow-wrap: anywhere; }
.record-list li { padding: 8px 0; border-top: 1px solid var(--klab-border); }
.record-list time { display: block; color: var(--klab-muted); font-size: .82rem; }
.file-row { display: flex; justify-content: space-between; align-items: center; gap: 8px; }
.file-row small { color: var(--klab-muted); }
.upload-field { display: grid; gap: 6px; margin-top: 14px; font-weight: 600; }
.upload-field input { width: 100%; color: var(--klab-muted); font: inherit; font-weight: 400; }
.upload-field input::file-selector-button { min-height: 36px; margin-right: 10px; padding: 3px 10px; border: 1px solid var(--klab-field-border); border-radius: var(--klab-radius); background: var(--klab-surface-alt); color: var(--klab-ink); cursor: pointer; }
.tab-label { display: flex; align-items: center; gap: 8px; }
.validation-menu { max-width: min(440px, 85vw); }
.file-validation-error { display: block; }
.editor-footer {
  --footer-control-height: 44px;
  position: sticky;
  bottom: 0;
  z-index: 2;
  container-type: inline-size;
  display: flex;
  align-items: start;
  flex-wrap: wrap;
  gap: 12px 24px;
  padding: 12px 24px;
  border-top: 1px solid var(--klab-border);
  background: var(--klab-surface);
  color: var(--klab-muted);
}
.footer-status {
  flex: 1 1 12rem;
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  align-items: center;
  align-content: center;
  gap: 4px 12px;
  min-height: var(--footer-control-height);
  min-width: 0;
}
.footer-detail { grid-column: 1 / -1; font-size: .875rem; line-height: 1.3; }
.editor-actions { display: flex; align-items: start; gap: 8px; margin-inline-start: auto; }
.editor-footer .q-btn { min-height: var(--footer-control-height); padding: 4px 12px; line-height: 1.2; }
.footer-version { width: 128px; min-width: 0; }
.footer-version :deep(.q-field__control),
.footer-version :deep(.q-field__marginal) { height: var(--footer-control-height); }
.footer-version :deep(.q-field__bottom) { color: var(--klab-danger); }
@container (max-width: 34rem) {
  .footer-status, .editor-actions { flex-basis: 100%; }
  .editor-actions { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .editor-actions > :last-child:nth-child(odd) { grid-column: 1 / -1; }
  .footer-version { width: 100%; }
}
@media (max-height: 480px) {
  .editor-footer { position: static; }
}
.catalog-error { background: var(--klab-danger-bg); color: var(--klab-danger); }
.catalog-feedback { background: var(--klab-success-bg); color: var(--klab-success); }
.catalog-dialog { background: var(--klab-surface); color: var(--klab-ink); width: min(100%, 440px); overflow-wrap: anywhere; }
.publication-form { display: grid; gap: 12px; }
.publication-coordinates {
  display: grid; grid-template-columns: repeat(auto-fit, minmax(min(150px, 100%), 1fr));
  gap: 8px; padding: 0; border: 0; margin: 0; min-width: 0;
}
.publication-coordinates legend { margin-bottom: 6px; font-weight: 600; }
.publication-urn { overflow-wrap: anywhere; font-family: var(--klab-mono, monospace); }
.catalog-dialog h2 { margin: 0 0 8px; }
:deep(.q-field__native), :deep(.q-field__input) { color: var(--klab-ink); }
:deep(.q-field__label), :deep(.q-field__bottom) { color: var(--klab-muted); }
:deep(.q-field--outlined .q-field__control::before) { border-color: var(--klab-field-border); }
@media (max-width: 640px) {
  .editor-header, .editor-body, .editor-footer { padding-inline: 14px; }
  .field-grid { grid-template-columns: minmax(0, 1fr); }
  .search-results li { align-items: start; }
}
</style>
