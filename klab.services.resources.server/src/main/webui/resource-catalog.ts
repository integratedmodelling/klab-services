import type { ServiceApi } from "@klab-dashboard/services/api";
import licensePresets from "../../../../klab.services.resources/src/main/resources/resource-license-presets.json";

export { licensePresets };

export interface CatalogHit {
  urn: string;
  label?: string;
  description?: string;
  stage?: string;
  valid?: boolean;
}

export interface ResourceRevision { version: string | null; timestamp: number }
export interface AdapterParameter {
  name: string;
  type: string;
  description?: string;
  optional: boolean;
  enumValues?: string[];
}
export interface CatalogResource {
  urn: string;
  revision: ResourceRevision;
  fields: Record<string, unknown> & { metadata: Record<string, unknown>; parameters: Record<string, unknown> };
  owner?: string;
  serviceId: string;
  status?: string;
  stage?: string;
  reviewTier: number;
  permissions: Array<"READ" | "UPDATE" | "UPDATE_METADATA" | "DELETE" | "ADMINISTER">;
  temporaryUpdate: boolean;
  canPublish?: boolean;
  published: boolean;
  authoritativeResourceUrn?: string;
  permissionsOwnerUrn?: string;
  rights: string | null;
  files: string[];
  history: Array<ResourceRevision & { label?: string }>;
  adapterParameters: AdapterParameter[];
  temporalAvailability?: boolean;
  notifications: Array<{ level: string; message: string }>;
}

export interface ValidationIssue { section: string; field: string; message: string }
export interface PublicationTarget { id: string; name: string; urnHost: string; defaultEditor?: string | null }
export interface PublicationCoordinates { catalog: string; namespace: string; resourceId: string }
export interface PublicationAccepted { service: string; urn: string }
export interface LicensePreset { value: string; label: string; url: string; usage: string }
export interface LicenseCatalog { presets: LicensePreset[]; canAdd: boolean }

export const customLicense = "custom";
export const usageOptions = [
  { value: "open", label: "Open" },
  { value: "restricted", label: "Restricted" },
] as const;

export const metadataFields = [
  { key: "dc:label", label: "Display label", required: true },
  { key: "dc:description", label: "Description", required: true, multiline: true },
  { key: "dc:originator", label: "Originator", required: true },
  { key: "dc:contact", label: "Contact", required: true },
  { key: "dc:creator", label: "Creator" },
  { key: "dc:publisher", label: "Publisher" },
  { key: "dc:source", label: "Source" },
  { key: "im:keywords", label: "Keywords" },
  { key: "dc:rights", label: "Rights statement", multiline: true },
  { key: "dc:license", label: "License", required: true },
  { key: "im:usage", label: "Usage", required: true },
  { key: "im:license-url", label: "License URL" },
  { key: "im:license-text", label: "License text", multiline: true },
];

export const interfaceFields = [
  { key: "attributes", label: "Attributes" },
  { key: "inputs", label: "Inputs" },
  { key: "outputs", label: "Outputs" },
  { key: "categorizables", label: "Categorizable fields" },
  { key: "codelists", label: "Codelists" },
  { key: "annotations", label: "Annotations" },
];

const root = "api/v1/resource-catalog";
const urnQuery = (urn: string) => new URLSearchParams({ urn }).toString();

function tableBody(draft: unknown, file?: File) {
  const body = new FormData();
  body.append("draft",JSON.stringify(draft));
  if (file) body.append("file",file);
  return body;
}

export const catalogApi = (api: ServiceApi) => ({
  tables: () => api.get<{service:string; adapters:string[]}>(root + "/tables",true),
  previewTable: (draft: unknown, file?: File) =>
    api.request<import("../../../../klab.core.common/src/main/resources/klab/table-editor.js").TablePreview>(
      root + "/tables/preview", {method:"POST",body:tableBody(draft,file),includeProblemDetail:[400,403,409]}),
  async createTable(draft: unknown,file?: File) {
    const result = await mutation(api, root + "/tables","POST",tableBody(draft,file));
    const urn = result?.resources?.[0]?.resourceUrn;
    if (!urn) throw new Error("Table creation failed. Check the resource ID and table setup.");
    return urn;
  },
  search: (q: string, signal: AbortSignal) =>
    api.get<CatalogHit[]>(`${root}?${new URLSearchParams({ q })}`, true, { signal }),
  open: (urn: string, signal?: AbortSignal) =>
    api.get<CatalogResource>(`${root}/resource?${urnQuery(urn)}`, true, { signal }),
  review: (urn: string, signal: AbortSignal) =>
    api.get<Pick<CatalogResource, "stage" | "reviewTier">>(`${root}/resource/review?${urnQuery(urn)}`,
      true, { signal, cache: "no-store" }),
  licenses: (signal: AbortSignal) =>
    api.get<LicenseCatalog>(`${root}/licenses`, true, { signal }),
  addLicense: (preset: LicensePreset) =>
    api.request<LicensePreset>(`${root}/licenses`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(preset),
      includeProblemDetail: [400, 403, 409],
    }),
  save: (urn: string, revision: ResourceRevision, version: string, temporary: boolean,
    fields: Record<string, unknown>, retainedFiles?: number[], files: File[] = []) => {
    const path = `${root}/resource?${urnQuery(urn)}`;
    const edit = { revision, version, temporary, fields, retainedFiles };
    if (!files.length) return mutation(api, path, "PUT", edit);
    const body = new FormData();
    body.append("edit", new Blob([JSON.stringify(edit)], { type: "application/json" }));
    for (const file of files) body.append("files", file);
    return mutation(api, path, "POST", body);
  },
  validate: (urn: string, revision: ResourceRevision, version: string | null,
    fields: Record<string, unknown>, retainedFiles?: number[], signal?: AbortSignal) =>
    post<ValidationIssue[]>(api, 'validation', urn, { revision, version, fields, retainedFiles }, signal),
  publicationTargets: (urn: string) =>
    api.request<PublicationTarget[]>(publicationPath('publication', urn), { includeProblemDetail: [403, 409] }),
  publish: (urn: string, revision: ResourceRevision, target: string, intendedEditor: string,
    coordinates: PublicationCoordinates) =>
    post<PublicationAccepted>(api, 'publication', urn, { revision, target, intendedEditor, coordinates }),
  access: (urn: string, previous: string | null, rules: string) =>
    mutation(api, `${root}/access?${urnQuery(urn)}`, "PUT", { previous, rules }),
  delete: (urn: string, revision: ResourceRevision) => {
    const query = new URLSearchParams({ urn, timestamp: String(revision.timestamp) });
    if (revision.version !== null) query.set("version", revision.version);
    return mutation(api, `${root}/resource?${query}`, "DELETE");
  },
});

function publicationPath(action: string, urn: string) {
  return root + "/resource/" + action + "?" + urnQuery(urn);
}

function post<T>(api: ServiceApi, action: string, urn: string, body: unknown, signal?: AbortSignal) {
  return api.request<T>(publicationPath(action, urn), {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
    signal,
    includeProblemDetail: [400, 403, 409],
  });
}

async function mutation(api: ServiceApi, path: string, method: "PUT" | "POST" | "DELETE", body?: unknown) {
  const multipart = body instanceof FormData;
  const result = await api.request<{ resources?: {resourceUrn:string}[]; notifications?: CatalogResource["notifications"] } | undefined>(path, {
    method,
    headers: body === undefined || multipart ? undefined : { "Content-Type": "application/json" },
    body: body === undefined || multipart ? body as FormData | undefined : JSON.stringify(body),
    includeProblemDetail: [400, 403, 409],
  });
  const errors = result?.notifications?.filter(n => n.level === "Error" || n.level === "SystemError");
  if (errors?.length) throw new Error(errors.map(n => n.message).join(" · "));
  return result;
}

export function nextVersion(version: string | null): string {
  if (!version) return "1.0.0";
  const [major, minor, build] = version.split("-")[0].split(".").map(Number);
  return `${major}.${minor ?? 0}.${(build ?? 0) + 1}`;
}

export function label(value?: string | null) {
  return value ? value.toLowerCase().replaceAll("_", " ").replace(/^./, c => c.toUpperCase()) : "Unspecified";
}

export function message(cause: unknown): string {
  return cause instanceof Error ? cause.message : String(cause);
}
