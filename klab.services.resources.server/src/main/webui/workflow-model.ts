export interface Attachment {
  id: string;
  type: string;
  fileName: string;
  mediaType: string;
  createdBy?: string;
}

export interface Stage {
  id: string;
  title?: string;
  description?: string;
  schemaId: string;
  status: string;
  attachments: Attachment[];
  proposalReview?: { candidate: Candidate; rationale?: string; status?: string };
}

export interface Candidate {
  proposalId: string;
  revisionId: string;
  actionIds: string[];
  proposal: { attachmentId: string; checksum: string };
  ontology?: { attachmentId: string; checksum: string };
}

export interface Flow {
  id: string;
  owner?: string;
  assetUrn: string;
  workflowVersion: string;
  revision: number;
  status: string;
  states: Record<string, Stage>;
  currentStateIds: string[];
  history: {
    sourceStateId?: string;
    targetStateId: string;
    transitionId?: string;
    actor?: string;
    metadata?: Record<string, unknown>;
  }[];
}

export interface AttachmentRule {
  type: string;
  mediaType?: string;
  assetType?: string;
  arity: number;
  required: boolean;
}

export interface StageSchema {
  id: string;
  description?: string;
  instructions?: string;
  completionCriteria?: string;
  attachments: AttachmentRule[];
}

export interface CatalogEntry {
  id: string;
  name?: string;
  assetUrn: string;
  assetType?: string;
  assetLabel?: string;
  title?: string;
  stage?: string;
  editing: boolean;
  updatedAt?: string | number;
}

export interface StartOption {
  urn: string;
  name?: string;
  description?: string;
  stages: { id: string; description?: string }[];
  recommended?: boolean;
}

export interface Transition {
  id: string;
  target: string;
  label?: string;
  blocked?: string;
  proposalOperation?: string;
  commentRequired?: boolean;
}

export interface Workbench {
  flow: Flow;
  preferredStageId?: string;
  workflow: {
    id: string;
    name?: string;
    description?: string;
    states: Record<string, StageSchema>;
    transitions: Record<string, { sourceStates: string[]; targetState: string; description?: string }>;
  };
  reviewCycles: boolean;
  canDelete: boolean;
  controls: Record<string, { canEdit: boolean; canDelete: boolean; transitions: Transition[] }>;
}

export function label(id: string) {
  const words = id.replace(/[-_]+/g, " ");
  return words.charAt(0).toUpperCase() + words.slice(1);
}

export function workflowAssetName(entry: CatalogEntry) {
  const localName = entry.assetUrn.split(/[:/]/).filter(Boolean).at(-1) || entry.assetUrn;
  return entry.assetLabel || (entry.assetType === "RESOURCE" ? localName : entry.title || localName);
}

export function defaultStage(flow: Flow) {
  return flow.currentStateIds.find(id => flow.states[id]) ?? Object.keys(flow.states).at(-1) ?? "";
}

export function openFlow(context: DashboardContext, id: string, stage?: string) {
  const query: Record<string, string> = stage ? { flow: id, stage } : { flow: id };
  if (context.openPage) context.openPage("workflows", query);
  else window.location.assign(new URL("ui/workflows?" + new URLSearchParams(query), document.baseURI));
}

export function downloadAttachment(encoded: string, file: Attachment) {
  const bytes = Uint8Array.from(atob(encoded), character => character.charCodeAt(0));
  const url = URL.createObjectURL(new Blob([bytes], { type: file.mediaType }));
  const link = document.createElement("a");
  link.href = url;
  link.download = file.fileName;
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
import type { DashboardContext } from "@klab-dashboard/types";

